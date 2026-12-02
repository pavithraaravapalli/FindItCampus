import {createHash} from "node:crypto";
import {getApps, initializeApp} from "firebase-admin/app";
import {FieldValue, getFirestore} from "firebase-admin/firestore";
import {setGlobalOptions} from "firebase-functions";
import * as logger from "firebase-functions/logger";
import {
  onDocumentCreated,
  onDocumentDeleted,
  onDocumentUpdated,
} from "firebase-functions/v2/firestore";
import {onRequest} from "firebase-functions/v2/https";
import {defineSecret} from "firebase-functions/params";

import {
  calculateCosineSimilarity,
  generateItemEmbedding,
} from "./services/geminiService";
import {
  createConversationId,
  createNotificationId,
  dispatchUserNotification,
  lockConversationsForResolvedItem,
  processChatMessageCreated,
  processEnsureConversation,
  processToggleConversationBlock,
} from "./services/chatAndNotificationService";
import {
  cleanupRecoveryAndClaimsForDeletedItem,
  createClaimId,
  handleWorkflowHttpError,
  processCancelClaim,
  processCompleteHandover,
  processDismissMatch,
  processRespondToClaimReview,
  processReviewClaim,
  processSubmitClaim,
  recordRecoveryEvent,
  verifyBearerUser,
} from "./services/recoveryService";
import {
  createAbuseReportId,
  processModerateAbuseReport,
} from "./services/moderationService";
import {
  processUpdateHelpDeskConfig,
  validateHelpDeskConfig,
} from "./services/adminToolsService";
import {processDeleteUserAccount} from "./services/accountDeletionService";
import {
  enforceRateLimit,
  verifyAppCheckIfEnforced,
  verifyBearerTokenClaims,
} from "./services/workflowUtils";

if (getApps().length === 0) {
  initializeApp();
}

const db = getFirestore();
const geminiApiKey = defineSecret("GEMINI_API_KEY");

setGlobalOptions({
  region: "asia-south1",
  maxInstances: 2,
});

const CANDIDATE_QUERY_LIMIT = 30;
const MAX_CANDIDATES = 10;
const MIN_SIMILARITY = 0.78;

const MATCH_STATUS_SUGGESTED = "SUGGESTED";
const MATCH_STATUS_INVALIDATED = "INVALIDATED";

export interface ItemRecord {
  itemId?: string;
  ownerId?: string;
  title?: string;
  description?: string;
  category?: string;
  type?: string;
  status?: string;
}

interface EmbeddingRecord {
  values?: number[];
  contentHash?: string;
}

interface MatchRecord {
  lostItemId?: string;
  foundItemId?: string;
  participantIds?: string[];
  category?: string;
  similarityScore?: number;
  status?: string;
}

/**
 * Resolves the Gemini API key when mock embeddings are disabled.
 * @return {string} API key or empty string in mock mode.
 */
function resolveApiKey(): string {
  const useMockEmbeddings =
    process.env.FINDIT_USE_MOCK_EMBEDDINGS === "true";

  return useMockEmbeddings ? "" : geminiApiKey.value();
}

/**
 * Creates a SHA-256 fingerprint for matching-relevant item content.
 * @param {string} title Item title.
 * @param {string} description Item description.
 * @param {string} category Item category.
 * @return {string} SHA-256 hex content hash.
 */
export function createContentHash(
  title: string,
  description: string,
  category: string,
): string {
  const normalized = [
    title.trim(),
    description.trim(),
    category.trim(),
  ].join("\n");

  return createHash("sha256")
    .update(normalized)
    .digest("hex");
}

/**
 * Validates whether an item is eligible for active AI matching.
 * @param {string} itemId Firestore document ID.
 * @param {ItemRecord | undefined} item Item document data.
 * @return {boolean} True if item is active and valid for matching.
 */
function isEligibleActiveItem(
  itemId: string,
  item: ItemRecord | undefined,
): item is ItemRecord & {
  itemId: string;
  ownerId: string;
  title: string;
  category: string;
  type: "LOST" | "FOUND";
  status: "ACTIVE";
} {
  if (!item) {
    return false;
  }

  return (
    item.itemId === itemId &&
    Boolean(item.ownerId) &&
    Boolean(item.title?.trim()) &&
    Boolean(item.category) &&
    (item.type === "LOST" || item.type === "FOUND") &&
    item.status === "ACTIVE"
  );
}

/**
 * Checks whether an update modified fields relevant to AI matching.
 * @param {ItemRecord} before Previous item data.
 * @param {ItemRecord} after Updated item data.
 * @return {boolean} True if matching-relevant content or status changed.
 */
function hasRelevantMatchingChange(
  before: ItemRecord,
  after: ItemRecord,
): boolean {
  return (
    (before.title ?? "").trim() !== (after.title ?? "").trim() ||
    (before.description ?? "").trim() !== (after.description ?? "").trim() ||
    (before.category ?? "") !== (after.category ?? "") ||
    (before.type ?? "") !== (after.type ?? "") ||
    (before.status ?? "") !== (after.status ?? "") ||
    (before.ownerId ?? "") !== (after.ownerId ?? "")
  );
}

/**
 * Gets an existing embedding matching the current content hash,
 * or generates and caches a new one.
 * @param {string} apiKey Gemini API key.
 * @param {string} itemId Firestore item document ID.
 * @param {ItemRecord} item Item information.
 * @return {Promise<number[]>} Cached or newly generated embedding.
 */
async function getOrCreateEmbedding(
  apiKey: string,
  itemId: string,
  item: ItemRecord,
): Promise<number[]> {
  const title = item.title ?? "";
  const description = item.description ?? "";
  const category = item.category ?? "OTHER";
  const contentHash = createContentHash(title, description, category);

  const embeddingRef = db.collection("itemEmbeddings").doc(itemId);
  const cachedSnapshot = await embeddingRef.get();

  if (cachedSnapshot.exists) {
    const cached = cachedSnapshot.data() as EmbeddingRecord;
    const values = cached.values;

    if (
      cached.contentHash === contentHash &&
      Array.isArray(values) &&
      values.length === 768 &&
      values.every((value) => typeof value === "number")
    ) {
      return values;
    }
  }

  const embedding = await generateItemEmbedding(
    apiKey,
    title,
    description,
    category,
  );

  await embeddingRef.set({
    itemId,
    ownerId: item.ownerId ?? "",
    type: item.type ?? "",
    category,
    contentHash,
    values: embedding,
    updatedAt: FieldValue.serverTimestamp(),
  });

  return embedding;
}

/**
 * Creates a deterministic ID for a pair of item reports.
 * @param {string} firstItemId First report ID.
 * @param {string} secondItemId Second report ID.
 * @return {string} Unique deterministic match ID.
 */
export function createMatchId(
  firstItemId: string,
  secondItemId: string,
): string {
  const sortedIds = [firstItemId, secondItemId].sort();

  return createHash("sha256")
    .update(sortedIds.join(":"))
    .digest("hex");
}

/**
 * Queries active opposite-type candidates in the same category
 * owned by different users.
 * @param {string} itemId Current item ID.
 * @param {ItemRecord} item Current active item record.
 * @return {Promise<Array<{id: string, data: ItemRecord}>>} Candidate list.
 */
async function findCandidateItems(
  itemId: string,
  item: ItemRecord & {
    ownerId: string;
    category: string;
    type: "LOST" | "FOUND";
  },
): Promise<Array<{id: string; data: ItemRecord}>> {
  const oppositeType = item.type === "LOST" ? "FOUND" : "LOST";

  const candidateSnapshot = await db.collection("items")
    .where("type", "==", oppositeType)
    .where("category", "==", item.category)
    .where("status", "==", "ACTIVE")
    .limit(CANDIDATE_QUERY_LIMIT)
    .get();

  return candidateSnapshot.docs
    .filter((document) => {
      const candidate = document.data() as ItemRecord;

      return (
        document.id !== itemId &&
        isEligibleActiveItem(document.id, candidate) &&
        candidate.ownerId !== item.ownerId
      );
    })
    .slice(0, MAX_CANDIDATES)
    .map((document) => ({
      id: document.id,
      data: document.data() as ItemRecord,
    }));
}

/**
 * Creates or updates a deterministic match suggestion safely in a transaction.
 * Preserves non-SUGGESTED/non-INVALIDATED match history.
 * @param {string} lostItemId LOST report ID.
 * @param {string} foundItemId FOUND report ID.
 * @param {string[]} participantIds Participant owner IDs.
 * @param {string} category Shared item category.
 * @param {number} similarity Cosine similarity score.
 * @return {Promise<string>} Deterministic match ID.
 */
async function upsertSuggestedMatch(
  lostItemId: string,
  foundItemId: string,
  participantIds: string[],
  category: string,
  similarity: number,
): Promise<{matchId: string; isSuggested: boolean}> {
  const matchId = createMatchId(lostItemId, foundItemId);
  const matchRef = db.collection("matches").doc(matchId);
  let isSuggested = true;

  await db.runTransaction(async (transaction) => {
    const existingMatch = await transaction.get(matchRef);

    if (!existingMatch.exists) {
      transaction.create(matchRef, {
        lostItemId,
        foundItemId,
        participantIds,
        category,
        similarityScore: similarity,
        status: MATCH_STATUS_SUGGESTED,
        createdAt: FieldValue.serverTimestamp(),
        updatedAt: FieldValue.serverTimestamp(),
      });
      return;
    }

    const existing = existingMatch.data() as MatchRecord;

    if (
      existing.status !== MATCH_STATUS_SUGGESTED &&
      existing.status !== MATCH_STATUS_INVALIDATED
    ) {
      isSuggested = false;
      return;
    }

    const sameParticipants =
      Array.isArray(existing.participantIds) &&
      existing.participantIds.length === participantIds.length &&
      participantIds.every((id) => existing.participantIds?.includes(id));

    if (
      existing.status === MATCH_STATUS_SUGGESTED &&
      existing.similarityScore === similarity &&
      existing.category === category &&
      sameParticipants
    ) {
      return;
    }

    transaction.update(matchRef, {
      participantIds,
      category,
      similarityScore: similarity,
      status: MATCH_STATUS_SUGGESTED,
      invalidationReason: FieldValue.delete(),
      updatedAt: FieldValue.serverTimestamp(),
    });
  });

  return {matchId, isSuggested};
}

/**
 * Fetches all match documents referencing an item as LOST or FOUND.
 * @param {string} itemId Item document ID.
 * @return {Promise<FirebaseFirestore.QueryDocumentSnapshot[]>} Match docs.
 */
async function getMatchesForItem(
  itemId: string,
): Promise<FirebaseFirestore.QueryDocumentSnapshot[]> {
  const [lostMatches, foundMatches] = await Promise.all([
    db.collection("matches").where("lostItemId", "==", itemId).get(),
    db.collection("matches").where("foundItemId", "==", itemId).get(),
  ]);

  const uniqueDocs = new Map<
    string,
    FirebaseFirestore.QueryDocumentSnapshot
  >();

  for (const doc of [...lostMatches.docs, ...foundMatches.docs]) {
    uniqueDocs.set(doc.id, doc);
  }

  return Array.from(uniqueDocs.values());
}

/**
 * Marks a single match as invalidated if it is currently SUGGESTED.
 * @param {FirebaseFirestore.DocumentReference} matchRef Match doc reference.
 * @param {string} reason Invalidation reason code.
 * @param {number=} similarity Optional updated similarity score.
 */
async function invalidateMatchIfSuggested(
  matchRef: FirebaseFirestore.DocumentReference,
  reason: string,
  similarity?: number,
): Promise<void> {
  await db.runTransaction(async (transaction) => {
    const snapshot = await transaction.get(matchRef);
    if (!snapshot.exists) {
      return;
    }

    const data = snapshot.data() as MatchRecord;
    if (data.status !== MATCH_STATUS_SUGGESTED) {
      return;
    }

    const updatePayload: Record<string, unknown> = {
      status: MATCH_STATUS_INVALIDATED,
      invalidationReason: reason,
      updatedAt: FieldValue.serverTimestamp(),
    };

    if (typeof similarity === "number") {
      updatePayload.similarityScore = similarity;
    }

    transaction.update(matchRef, updatePayload);
  });
}

/**
 * Invalidates all SUGGESTED matches referencing the given item.
 * @param {string} itemId Item document ID.
 * @param {string} reason Invalidation reason code.
 */
async function invalidateSuggestedMatchesForItem(
  itemId: string,
  reason: string,
): Promise<void> {
  const matchDocs = await getMatchesForItem(itemId);

  for (const matchDoc of matchDocs) {
    const match = matchDoc.data() as MatchRecord;
    if (match.status !== MATCH_STATUS_SUGGESTED) {
      continue;
    }
    await invalidateMatchIfSuggested(matchDoc.ref, reason);
  }
}

/**
 * Re-evaluates existing SUGGESTED matches for an updated active item
 * so obsolete suggestions are invalidated or updated.
 * @param {string} apiKey Gemini API key.
 * @param {string} itemId Updated item ID.
 * @param {ItemRecord} item Updated active item record.
 * @param {number[]} itemEmbedding Updated item embedding vector.
 */
async function revalidateExistingMatchesForItem(
  apiKey: string,
  itemId: string,
  item: ItemRecord & {
    ownerId: string;
    category: string;
    type: "LOST" | "FOUND";
  },
  itemEmbedding: number[],
): Promise<void> {
  const matchDocs = await getMatchesForItem(itemId);

  for (const matchDoc of matchDocs) {
    const match = matchDoc.data() as MatchRecord;
    if (match.status !== MATCH_STATUS_SUGGESTED) {
      continue;
    }

    const isItemLost = match.lostItemId === itemId;
    const expectedType = isItemLost ? "LOST" : "FOUND";
    const otherItemId = isItemLost ? match.foundItemId : match.lostItemId;

    if (!otherItemId || item.type !== expectedType) {
      await invalidateMatchIfSuggested(matchDoc.ref, "ITEM_TYPE_CHANGED");
      continue;
    }

    const otherSnapshot = await db.collection("items").doc(otherItemId).get();
    if (!otherSnapshot.exists) {
      await invalidateMatchIfSuggested(matchDoc.ref, "PARTNER_MISSING");
      continue;
    }

    const otherItem = otherSnapshot.data() as ItemRecord;
    const expectedOppositeType = item.type === "LOST" ? "FOUND" : "LOST";

    if (
      !isEligibleActiveItem(otherItemId, otherItem) ||
      otherItem.type !== expectedOppositeType ||
      otherItem.category !== item.category ||
      otherItem.ownerId === item.ownerId
    ) {
      await invalidateMatchIfSuggested(matchDoc.ref, "CRITERIA_MISMATCH");
      continue;
    }

    const otherEmbedding = await getOrCreateEmbedding(
      apiKey,
      otherItemId,
      otherItem,
    );

    const similarity = calculateCosineSimilarity(
      itemEmbedding,
      otherEmbedding,
    );

    if (similarity < MIN_SIMILARITY) {
      await invalidateMatchIfSuggested(
        matchDoc.ref,
        "SIMILARITY_BELOW_THRESHOLD",
        similarity,
      );
      continue;
    }

    const lostItemId = item.type === "LOST" ? itemId : otherItemId;
    const foundItemId = item.type === "FOUND" ? itemId : otherItemId;

    await upsertSuggestedMatch(
      lostItemId,
      foundItemId,
      [item.ownerId, otherItem.ownerId],
      item.category,
      similarity,
    );
  }
}

/**
 * Generates or refreshes match suggestions for an active item.
 * @param {string} itemId Item document ID.
 * @param {ItemRecord} item Active item data.
 */
async function matchActiveItem(
  itemId: string,
  item: ItemRecord & {
    itemId: string;
    ownerId: string;
    title: string;
    category: string;
    type: "LOST" | "FOUND";
    status: "ACTIVE";
  },
): Promise<void> {
  const apiKey = resolveApiKey();

  logger.info("Generating or reusing embedding for item.", {
    itemId,
    type: item.type,
  });

  const itemEmbedding = await getOrCreateEmbedding(
    apiKey,
    itemId,
    item,
  );

  await revalidateExistingMatchesForItem(
    apiKey,
    itemId,
    item,
    itemEmbedding,
  );

  const candidates = await findCandidateItems(itemId, item);

  logger.info("Eligible matching candidates found.", {
    itemId,
    candidateCount: candidates.length,
  });

  for (const candidateEntry of candidates) {
    const candidate = candidateEntry.data;
    const candidateId = candidateEntry.id;

    if (!candidate.ownerId) {
      continue;
    }

    const candidateEmbedding = await getOrCreateEmbedding(
      apiKey,
      candidateId,
      candidate,
    );

    const similarity = calculateCosineSimilarity(
      itemEmbedding,
      candidateEmbedding,
    );

    if (similarity < MIN_SIMILARITY) {
      continue;
    }

    const lostItemId = item.type === "LOST" ? itemId : candidateId;
    const foundItemId = item.type === "FOUND" ? itemId : candidateId;

    const {matchId, isSuggested} = await upsertSuggestedMatch(
      lostItemId,
      foundItemId,
      [item.ownerId, candidate.ownerId],
      item.category,
      similarity,
    );

    if (!isSuggested) {
      continue;
    }

    logger.info("Potential item match processed.", {
      matchId,
      lostItemId,
      foundItemId,
      similarityScore: similarity,
    });

    await Promise.all([
      recordRecoveryEvent(
        lostItemId,
        "AI_MATCH_DETECTED",
        matchId,
        "Potential AI Match Detected",
        "A potential matching FOUND report was identified.",
        "SYSTEM",
      ),
      recordRecoveryEvent(
        foundItemId,
        "AI_MATCH_DETECTED",
        matchId,
        "Potential AI Match Detected",
        "A potential matching LOST report was identified.",
        "SYSTEM",
      ),
      dispatchUserNotification({
        recipientUid: item.ownerId,
        type: "MATCH",
        dedupKey: matchId,
        title: "Potential AI Match Found",
        body: `A ${item.category} report matched at ` +
          `${Math.round(similarity * 100)}% text similarity.`,
        deepLinkRoute: "matches",
        targetId: matchId,
      }),
      dispatchUserNotification({
        recipientUid: candidate.ownerId,
        type: "MATCH",
        dedupKey: matchId,
        title: "Potential AI Match Found",
        body: `A ${item.category} report matched at ` +
          `${Math.round(similarity * 100)}% text similarity.`,
        deepLinkRoute: "matches",
        targetId: matchId,
      }),
    ]);
  }
}

/**
 * Handles item creation matching logic.
 * @param {string} newItemId Created item ID.
 * @param {ItemRecord | undefined} newItem Created item data.
 */
export async function processItemCreated(
  newItemId: string,
  newItem: ItemRecord | undefined,
): Promise<void> {
  if (!isEligibleActiveItem(newItemId, newItem)) {
    logger.info("Skipping invalid or inactive item.", {
      itemId: newItemId,
    });
    return;
  }

  await recordRecoveryEvent(
    newItemId,
    "REPORT_PUBLISHED",
    newItemId,
    "Report Published",
    `${newItem.type} report "${newItem.title}" published on campus feed.`,
    "OWNER",
  );

  await matchActiveItem(newItemId, newItem);
}

/**
 * Handles item update embedding refresh, match revalidation,
 * and recovered/archived invalidation.
 * @param {string} itemId Updated item ID.
 * @param {ItemRecord | undefined} beforeItem Data before update.
 * @param {ItemRecord | undefined} afterItem Data after update.
 */
export async function processItemUpdated(
  itemId: string,
  beforeItem: ItemRecord | undefined,
  afterItem: ItemRecord | undefined,
): Promise<void> {
  if (!beforeItem || !afterItem) {
    logger.warn("Item update event missing before or after data.", {
      itemId,
    });
    return;
  }

  if (!hasRelevantMatchingChange(beforeItem, afterItem)) {
    logger.info("Skipping update with no matching-relevant changes.", {
      itemId,
    });
    return;
  }

  if (afterItem.status !== "ACTIVE") {
    const reason = afterItem.status ?
      `ITEM_${afterItem.status}` :
      "ITEM_INACTIVE";

    logger.info("Invalidating suggested matches for non-active item.", {
      itemId,
      status: afterItem.status ?? "UNKNOWN",
    });

    await invalidateSuggestedMatchesForItem(itemId, reason);

    if (
      beforeItem.status !== afterItem.status &&
      (afterItem.status === "RECOVERED" || afterItem.status === "ARCHIVED")
    ) {
      const eventType =
        afterItem.status === "RECOVERED" ? "ITEM_RECOVERED" : "ITEM_ARCHIVED";
      const title =
        afterItem.status === "RECOVERED" ? "Item Recovered" : "Report Archived";
      const desc =
        afterItem.status === "RECOVERED" ?
          "Report marked as recovered." :
          "Report archived from active listings.";

      await recordRecoveryEvent(
        itemId,
        eventType,
        `${itemId}_${afterItem.status}`,
        title,
        desc,
        "OWNER",
      );
      await lockConversationsForResolvedItem(itemId);
    }
    return;
  }

  if (!isEligibleActiveItem(itemId, afterItem)) {
    logger.info("Skipping updated item that is not eligible for matching.", {
      itemId,
    });
    await invalidateSuggestedMatchesForItem(itemId, "ITEM_INVALID");
    return;
  }

  await matchActiveItem(itemId, afterItem);
}

/**
 * Cleans up cached embeddings and suggested matches when an item is deleted.
 * @param {string} itemId Deleted item ID.
 */
export async function processItemDeleted(itemId: string): Promise<void> {
  await db.collection("itemEmbeddings").doc(itemId).delete();

  const matchDocs = await getMatchesForItem(itemId);
  for (const matchDoc of matchDocs) {
    await matchDoc.ref.delete();
  }

  await lockConversationsForResolvedItem(itemId);
  await cleanupRecoveryAndClaimsForDeletedItem(itemId);

  logger.info(
    "Cleaned up embedding, matches, conversations, and deleted item claims.",
    {itemId},
  );
}

/**
 * Generates AI match suggestions when a new report is created.
 */
export const findPotentialMatches = onDocumentCreated(
  {
    document: "items/{itemId}",
    secrets: [geminiApiKey],
  },
  async (event) => {
    const snapshot = event.data;

    if (!snapshot) {
      logger.warn("Item creation event has no document data.");
      return;
    }

    const newItem = snapshot.data() as ItemRecord;
    const newItemId = event.params.itemId;

    try {
      await processItemCreated(newItemId, newItem);
    } catch (error) {
      logger.error("AI matching failed.", {
        itemId: newItemId,
        error,
      });

      throw error;
    }
  },
);

/**
 * Refreshes embeddings and match suggestions when a report is updated,
 * or invalidates suggestions when a report is recovered or archived.
 */
export const onItemUpdated = onDocumentUpdated(
  {
    document: "items/{itemId}",
    secrets: [geminiApiKey],
  },
  async (event) => {
    const beforeSnapshot = event.data?.before;
    const afterSnapshot = event.data?.after;
    const itemId = event.params.itemId;

    if (!beforeSnapshot || !afterSnapshot) {
      logger.warn("Item update event has missing snapshot data.", {itemId});
      return;
    }

    const beforeItem = beforeSnapshot.data() as ItemRecord;
    const afterItem = afterSnapshot.data() as ItemRecord;

    try {
      await processItemUpdated(itemId, beforeItem, afterItem);
    } catch (error) {
      logger.error("AI match update failed.", {
        itemId,
        error,
      });

      throw error;
    }
  },
);

/**
 * Removes stale embeddings and suggested matches when a report is deleted.
 */
export const onItemDeleted = onDocumentDeleted(
  {
    document: "items/{itemId}",
  },
  async (event) => {
    const itemId = event.params.itemId;

    try {
      await processItemDeleted(itemId);
    } catch (error) {
      logger.error("AI match cleanup on delete failed.", {
        itemId,
        error,
      });

      throw error;
    }
  },
);

export {
  createAbuseReportId,
  createClaimId,
  createConversationId,
  createNotificationId,
  dispatchUserNotification,
  enforceRateLimit,
  lockConversationsForResolvedItem,
  processCancelClaim,
  processChatMessageCreated,
  processCompleteHandover,
  processDeleteUserAccount,
  processDismissMatch,
  processEnsureConversation,
  processModerateAbuseReport,
  processRespondToClaimReview,
  processReviewClaim,
  processSubmitClaim,
  processToggleConversationBlock,
  processUpdateHelpDeskConfig,
  recordRecoveryEvent,
  validateHelpDeskConfig,
};

/**
 * HTTPS endpoint allowing an authenticated student to submit a claim.
 */
export const submitClaim = onRequest(async (req, res) => {
  if (req.method !== "POST") {
    res.status(405).json({error: "Method not allowed."});
    return;
  }

  try {
    await verifyAppCheckIfEnforced(req);
    const uid = await verifyBearerUser(req);
    await enforceRateLimit(uid, "submitClaim", 10);
    const claim = await processSubmitClaim(uid, req.body ?? {});
    res.status(200).json({claim});
  } catch (error) {
    handleWorkflowHttpError(res, error);
  }
});

/**
 * HTTPS endpoint allowing the finder to review, approve, or reject a claim.
 */
export const reviewClaim = onRequest(async (req, res) => {
  if (req.method !== "POST") {
    res.status(405).json({error: "Method not allowed."});
    return;
  }

  try {
    await verifyAppCheckIfEnforced(req);
    const uid = await verifyBearerUser(req);
    await enforceRateLimit(uid, "reviewClaim", 20);
    const status = await processReviewClaim(uid, req.body ?? {});
    res.status(200).json({status});
  } catch (error) {
    handleWorkflowHttpError(res, error);
  }
});

/**
 * HTTPS endpoint allowing the claimant to respond to an UNDER_REVIEW claim
 * with updated private verification details.
 */
export const respondToClaimReview = onRequest(async (req, res) => {
  if (req.method !== "POST") {
    res.status(405).json({error: "Method not allowed."});
    return;
  }

  try {
    await verifyAppCheckIfEnforced(req);
    const uid = await verifyBearerUser(req);
    await enforceRateLimit(uid, "respondToClaimReview", 15);
    const status = await processRespondToClaimReview(uid, req.body ?? {});
    res.status(200).json({status});
  } catch (error) {
    handleWorkflowHttpError(res, error);
  }
});

/**
 * HTTPS endpoint allowing the claimant to cancel an active claim.
 */
export const cancelClaim = onRequest(async (req, res) => {
  if (req.method !== "POST") {
    res.status(405).json({error: "Method not allowed."});
    return;
  }

  try {
    await verifyAppCheckIfEnforced(req);
    const uid = await verifyBearerUser(req);
    await enforceRateLimit(uid, "cancelClaim", 15);
    await processCancelClaim(uid, req.body ?? {});
    res.status(200).json({status: "CANCELLED"});
  } catch (error) {
    handleWorkflowHttpError(res, error);
  }
});

/**
 * HTTPS endpoint allowing the finder to complete handover and mark recovered.
 */
export const completeHandover = onRequest(async (req, res) => {
  if (req.method !== "POST") {
    res.status(405).json({error: "Method not allowed."});
    return;
  }

  try {
    await verifyAppCheckIfEnforced(req);
    const uid = await verifyBearerUser(req);
    await enforceRateLimit(uid, "completeHandover", 15);
    await processCompleteHandover(uid, req.body ?? {});
    res.status(200).json({status: "COMPLETED"});
  } catch (error) {
    handleWorkflowHttpError(res, error);
  }
});

/**
 * Ensures an in-app chat conversation exists for a matched or claimed item.
 */
export const ensureConversation = onRequest(async (req, res) => {
  if (req.method !== "POST") {
    res.status(405).json({error: "Method not allowed."});
    return;
  }

  try {
    await verifyAppCheckIfEnforced(req);
    const uid = await verifyBearerUser(req);
    await enforceRateLimit(uid, "ensureConversation", 20);
    const conversation = await processEnsureConversation(uid, req.body ?? {});
    res.status(200).json({conversation});
  } catch (error) {
    handleWorkflowHttpError(res, error);
  }
});

/**
 * Toggles user-level block state on a chat conversation.
 */
export const toggleConversationBlock = onRequest(async (req, res) => {
  if (req.method !== "POST") {
    res.status(405).json({error: "Method not allowed."});
    return;
  }

  try {
    await verifyAppCheckIfEnforced(req);
    const uid = await verifyBearerUser(req);
    await enforceRateLimit(uid, "toggleConversationBlock", 20);
    const conversationId = String(req.body?.conversationId ?? "");
    const block = Boolean(req.body?.block);
    const blocked = await processToggleConversationBlock(
      uid,
      conversationId,
      block,
    );
    res.status(200).json({blocked});
  } catch (error) {
    handleWorkflowHttpError(res, error);
  }
});

/**
 * Updates conversation preview metadata and notifies recipients on new chat.
 */
export const onChatMessageCreated = onDocumentCreated(
  "conversations/{conversationId}/messages/{messageId}",
  async (event) => {
    const snap = event.data;
    if (!snap) {
      return;
    }
    const {conversationId, messageId} = event.params;
    await processChatMessageCreated(conversationId, messageId, snap.data());
  },
);

/**
 * HTTPS endpoint allowing verified admins to resolve or dismiss abuse reports.
 */
export const moderateAbuseReport = onRequest(async (req, res) => {
  if (req.method !== "POST") {
    res.status(405).json({error: "Method not allowed."});
    return;
  }

  try {
    await verifyAppCheckIfEnforced(req);
    const decoded = await verifyBearerTokenClaims(req);
    await enforceRateLimit(decoded.uid, "moderateAbuseReport", 30);
    const isAdmin = decoded.admin === true;
    const status = await processModerateAbuseReport(
      decoded.uid,
      isAdmin,
      req.body ?? {},
    );
    res.status(200).json({status});
  } catch (error) {
    handleWorkflowHttpError(res, error);
  }
});

/**
 * HTTPS endpoint deleting all user-owned Firestore data, subcollections,
 * and orphaned references after recent reauthentication.
 */
export const deleteUserAccount = onRequest(async (req, res) => {
  if (req.method !== "POST") {
    res.status(405).json({error: "Method not allowed."});
    return;
  }

  try {
    await verifyAppCheckIfEnforced(req);
    const decoded = await verifyBearerTokenClaims(req);
    await enforceRateLimit(decoded.uid, "deleteUserAccount", 5);
    const authTime = Number(decoded.auth_time ?? 0);
    const nowSeconds = Math.floor(Date.now() / 1000);
    if (authTime > 0 && nowSeconds - authTime > 900) {
      res.status(403).json({
        error: "Recent reauthentication is required before account deletion.",
      });
      return;
    }
    const summary = await processDeleteUserAccount(decoded.uid);
    res.status(200).json({deleted: true, summary});
  } catch (error) {
    handleWorkflowHttpError(res, error);
  }
});

/**
 * HTTPS endpoint allowing verified admins to update campusHelpDesk/config.
 */
export const updateHelpDeskConfig = onRequest(async (req, res) => {
  if (req.method !== "POST") {
    res.status(405).json({error: "Method not allowed."});
    return;
  }

  try {
    await verifyAppCheckIfEnforced(req);
    const decoded = await verifyBearerTokenClaims(req);
    await enforceRateLimit(decoded.uid, "updateHelpDeskConfig", 10);
    const config = await processUpdateHelpDeskConfig(
      decoded.uid,
      decoded.admin === true,
      req.body ?? {},
    );
    res.status(200).json({config});
  } catch (error) {
    handleWorkflowHttpError(res, error);
  }
});

/**
 * HTTPS endpoint allowing a match participant to dismiss a match suggestion.
 */
export const dismissMatch = onRequest(async (req, res) => {
  if (req.method !== "POST") {
    res.status(405).json({error: "Method not allowed."});
    return;
  }

  try {
    await verifyAppCheckIfEnforced(req);
    const uid = await verifyBearerUser(req);
    await enforceRateLimit(uid, "dismissMatch", 30);
    const status = await processDismissMatch(uid, req.body ?? {});
    res.status(200).json({status});
  } catch (error) {
    handleWorkflowHttpError(res, error);
  }
});
