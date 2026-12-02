import {recordRecoveryEvent} from "./claimsHandlers.js";
import {FieldValue, FirestoreRestError} from "./firestoreRestClient.js";
import {
  calculateCosineSimilarity,
  createContentHash,
  GEMINI_EMBEDDING_DIMENSIONS,
  generateItemEmbedding,
} from "./geminiEmbeddings.js";
import {sha256Hex} from "./googleServiceAuth.js";
import {WorkflowError} from "./workflowUtils.js";

export const CANDIDATE_QUERY_LIMIT = 30;
export const MAX_CANDIDATES = 10;
export const MIN_SIMILARITY = 0.78;
export const MATCH_STATUS_SUGGESTED = "SUGGESTED";
export const MATCH_STATUS_DISMISSED = "DISMISSED";
export const MATCH_STATUS_INVALIDATED = "INVALIDATED";

const MAX_NOTIFIED_MATCHES_PER_RUN = 3;

/**
 * Computes deterministic match ID matching Cloud Functions (`sha256(sortedIds.join(":"))`).
 * @param {string} firstItemId First report ID.
 * @param {string} secondItemId Second report ID.
 * @return {Promise<string>} Hex match document ID.
 */
export async function createMatchId(firstItemId, secondItemId) {
  const sorted = [String(firstItemId ?? "").trim(), String(secondItemId ?? "").trim()].sort();
  return sha256Hex(sorted.join(":"));
}

/**
 * Checks whether an item record is ACTIVE and eligible for AI matching.
 * @param {string} itemId Firestore document ID.
 * @param {Record<string, unknown> | undefined} item Item document fields.
 * @return {boolean} True when valid ACTIVE LOST/FOUND report.
 */
export function isEligibleActiveItem(itemId, item) {
  if (!item || typeof item !== "object") {
    return false;
  }
  return (
    item.itemId === itemId &&
    Boolean(String(item.ownerId ?? "").trim()) &&
    Boolean(String(item.title ?? "").trim()) &&
    Boolean(String(item.category ?? "").trim()) &&
    (item.type === "LOST" || item.type === "FOUND") &&
    item.status === "ACTIVE"
  );
}

function hasValidCachedEmbedding(cachedData, expectedHash) {
  if (!cachedData || cachedData.contentHash !== expectedHash) {
    return false;
  }
  const values = cachedData.values;
  return (
    Array.isArray(values) &&
    values.length === GEMINI_EMBEDDING_DIMENSIONS &&
    values.every((v) => typeof v === "number" && Number.isFinite(v))
  );
}

async function queryMatchesForItem(firestore, itemId) {
  const [lostDocs, foundDocs] = await Promise.all([
    firestore.runQuery("", {
      collectionId: "matches",
      where: [{field: "lostItemId", op: "EQUAL", value: itemId}],
    }),
    firestore.runQuery("", {
      collectionId: "matches",
      where: [{field: "foundItemId", op: "EQUAL", value: itemId}],
    }),
  ]);
  const deduped = new Map();
  for (const snap of [...lostDocs, ...foundDocs]) {
    deduped.set(snap.path, snap);
  }
  return Array.from(deduped.values());
}

async function lockConversationsForItem(firestore, itemId) {
  const [lostConvs, foundConvs] = await Promise.all([
    firestore.runQuery("", {
      collectionId: "conversations",
      where: [{field: "lostItemId", op: "EQUAL", value: itemId}],
    }),
    firestore.runQuery("", {
      collectionId: "conversations",
      where: [{field: "foundItemId", op: "EQUAL", value: itemId}],
    }),
  ]);
  const seen = new Set();
  const writes = [];
  for (const snap of [...lostConvs, ...foundConvs]) {
    if (!snap.exists || seen.has(snap.path)) continue;
    seen.add(snap.path);
    if (snap.data?.isReadOnly !== true) {
      writes.push({
        type: "update",
        path: snap.path,
        data: {
          isReadOnly: true,
          updatedAt: FieldValue.serverTimestamp(),
        },
      });
    }
  }
  if (writes.length > 0) {
    await firestore.commitWrites(writes);
  }
  return writes.length;
}

async function invalidateSuggestedMatchesByDocs(firestore, matchDocs, reason) {
  const writes = [];
  for (const matchDoc of matchDocs) {
    if (matchDoc.data?.status === MATCH_STATUS_SUGGESTED) {
      writes.push({
        type: "update",
        path: matchDoc.path,
        data: {
          status: MATCH_STATUS_INVALIDATED,
          invalidationReason: reason,
          updatedAt: FieldValue.serverTimestamp(),
        },
      });
    }
  }
  if (writes.length > 0) {
    await firestore.commitWrites(writes);
  }
  return writes.length;
}

/**
 * Splits a list of write ops into <=400-write chunks and commits sequentially.
 * @param {object} firestore Firestore REST client.
 * @param {Array<object>} writes Write descriptors.
 */
async function commitInChunks(firestore, writes) {
  for (let i = 0; i < writes.length; i += 400) {
    await firestore.commitWrites(writes.slice(i, i + 400));
  }
}

/**
 * POST /api/matches/process
 * Replaces Firestore onDocumentCreated / onDocumentUpdated matching and lifecycle triggers.
 * Strictly enforces item ownership (`item.ownerId === callerUid`) and stays within
 * Cloudflare Workers Free 50-subrequest & 10ms CPU limits via `batchGetDocuments` & batched commits.
 * @param {{firestore: object, notifications: object, gemini: {apiKey: string, useMockEmbeddings?: boolean, fetchFn?: typeof fetch}}} deps Service deps.
 * @param {string} callerUid Verified caller Firebase UID.
 * @param {Record<string, unknown>} input Request JSON body (`itemId`, optional `event`).
 * @return {Promise<Record<string, unknown>>} Processing summary.
 */
export async function processItemForMatches(deps, callerUid, input) {
  const uid = String(callerUid ?? "").trim();
  const itemId = String(input?.itemId ?? "").trim();
  const eventType = String(input?.event ?? "UPDATED").trim().toUpperCase();

  if (!uid) {
    throw new WorkflowError(401, "Authentication is required.");
  }
  if (!itemId) {
    throw new WorkflowError(400, "itemId is required.");
  }

  const itemPath = `items/${itemId}`;
  const embPath = `itemEmbeddings/${itemId}`;

  // 1 subrequest: read target item and its cached embedding together
  const initialSnaps = await deps.firestore.batchGetDocuments([itemPath, embPath]);
  const itemSnap = initialSnaps.get(itemPath);
  if (!itemSnap?.exists) {
    throw new WorkflowError(404, "Item report not found.");
  }

  const item = itemSnap.data ?? {};
  if (String(item.ownerId ?? "").trim() !== uid) {
    throw new WorkflowError(
      403,
      "Only the report owner can process AI matches for this item.",
    );
  }

  // 2 subrequests: fetch all existing matches referencing itemId
  const existingMatches = await queryMatchesForItem(deps.firestore, itemId);

  // Non-ACTIVE item lifecycle: invalidate SUGGESTED matches, record resolved event & lock conversations
  if (item.status !== "ACTIVE") {
    const statusStr = String(item.status ?? "UNKNOWN");
    const reason = item.status ? `ITEM_${statusStr}` : "ITEM_INACTIVE";
    const invalidatedCount = await invalidateSuggestedMatchesByDocs(
      deps.firestore,
      existingMatches,
      reason,
    );

    if (statusStr === "RECOVERED" || statusStr === "ARCHIVED") {
      const recoveryType =
        statusStr === "RECOVERED" ? "ITEM_RECOVERED" : "ITEM_ARCHIVED";
      const title =
        statusStr === "RECOVERED" ? "Item Recovered" : "Report Archived";
      const desc =
        statusStr === "RECOVERED"
          ? "Report marked as recovered."
          : "Report archived from active listings.";

      await Promise.all([
        recordRecoveryEvent(
          deps.firestore,
          itemId,
          recoveryType,
          `${itemId}_${statusStr}`,
          title,
          desc,
          "OWNER",
        ),
        lockConversationsForItem(deps.firestore, itemId),
      ]);
    }

    return {
      processed: true,
      itemId,
      status: statusStr,
      matchCount: 0,
      newMatchesCreated: 0,
      invalidatedCount,
    };
  }

  if (!isEligibleActiveItem(itemId, item)) {
    const invalidatedCount = await invalidateSuggestedMatchesByDocs(
      deps.firestore,
      existingMatches,
      "ITEM_INVALID",
    );
    return {
      processed: false,
      itemId,
      status: String(item.status ?? "UNKNOWN"),
      matchCount: 0,
      newMatchesCreated: 0,
      invalidatedCount,
    };
  }

  // Record idempotent REPORT_PUBLISHED event when processing an active item (helps CREATED + offline reconcile)
  const oppositeType = item.type === "LOST" ? "FOUND" : "LOST";
  const [, candidateSnaps] = await Promise.all([
    recordRecoveryEvent(
      deps.firestore,
      itemId,
      "REPORT_PUBLISHED",
      itemId,
      "Report Published",
      `${item.type} report "${String(item.title)}" published on campus feed.`,
      "OWNER",
    ),
    deps.firestore.runQuery("", {
      collectionId: "items",
      where: [
        {field: "type", op: "EQUAL", value: oppositeType},
        {field: "category", op: "EQUAL", value: item.category},
        {field: "status", op: "EQUAL", value: "ACTIVE"},
      ],
      limit: CANDIDATE_QUERY_LIMIT,
    }),
  ]);

  const candidates = candidateSnaps
    .filter(
      (doc) =>
        doc.id !== itemId &&
        isEligibleActiveItem(doc.id, doc.data) &&
        doc.data.ownerId !== item.ownerId,
    )
    .slice(0, MAX_CANDIDATES);

  // Collect all unique partner items, embeddings, and deterministic candidate match docs for 1 batchGet
  const partnerItemIds = new Set();
  for (const mSnap of existingMatches) {
    if (mSnap.data?.status !== MATCH_STATUS_SUGGESTED) continue;
    const isLost = mSnap.data?.lostItemId === itemId;
    const otherId = String(
      isLost ? mSnap.data?.foundItemId ?? "" : mSnap.data?.lostItemId ?? "",
    ).trim();
    if (otherId) partnerItemIds.add(otherId);
  }
  for (const cand of candidates) {
    partnerItemIds.add(cand.id);
  }

  const candidateMatchIds = new Map();
  for (const cand of candidates) {
    const lostItemId = item.type === "LOST" ? itemId : cand.id;
    const foundItemId = item.type === "FOUND" ? itemId : cand.id;
    const mId = await createMatchId(lostItemId, foundItemId);
    candidateMatchIds.set(cand.id, {matchId: mId, lostItemId, foundItemId});
  }

  const batchPaths = [];
  for (const pid of partnerItemIds) {
    batchPaths.push(`items/${pid}`);
    batchPaths.push(`itemEmbeddings/${pid}`);
  }
  for (const {matchId} of candidateMatchIds.values()) {
    batchPaths.push(`matches/${matchId}`);
  }

  const batchMap =
    batchPaths.length > 0
      ? await deps.firestore.batchGetDocuments(batchPaths)
      : new Map();

  // Helper to resolve or generate embedding cleanly and queue cache writes
  const embeddingCache = new Map();
  const pendingEmbeddingWrites = [];

  async function resolveEmbedding(targetId, targetData, cachedEmbSnap) {
    if (embeddingCache.has(targetId)) {
      return embeddingCache.get(targetId);
    }
    const title = String(targetData.title ?? "");
    const description = String(targetData.description ?? "");
    const category = String(targetData.category ?? "OTHER");
    const contentHash = await createContentHash(title, description, category);

    if (cachedEmbSnap?.exists && hasValidCachedEmbedding(cachedEmbSnap.data, contentHash)) {
      embeddingCache.set(targetId, cachedEmbSnap.data.values);
      return cachedEmbSnap.data.values;
    }

    const values = await generateItemEmbedding({
      apiKey: deps.gemini?.apiKey ?? "",
      title,
      description,
      category,
      useMockEmbeddings: deps.gemini?.useMockEmbeddings === true,
      fetchFn: deps.gemini?.fetchFn,
    });

    pendingEmbeddingWrites.push({
      type: "set",
      path: `itemEmbeddings/${targetId}`,
      data: {
        itemId: targetId,
        ownerId: String(targetData.ownerId ?? ""),
        type: String(targetData.type ?? ""),
        category,
        contentHash,
        values,
        updatedAt: FieldValue.serverTimestamp(),
      },
    });
    embeddingCache.set(targetId, values);
    return values;
  }

  const sourceEmbedding = await resolveEmbedding(
    itemId,
    item,
    initialSnaps.get(embPath),
  );

  // Plan match invalidations and upserts in memory before atomic commit
  const invalidationPlans = []; // { path, reason, similarity? }
  const upsertPlans = new Map(); // matchPath -> { matchId, lostItemId, foundItemId, participantIds, category, similarity }

  // 1) Revalidate existing SUGGESTED matches referencing this item
  for (const matchDoc of existingMatches) {
    const match = matchDoc.data ?? {};
    if (match.status !== MATCH_STATUS_SUGGESTED) continue;

    const isItemLost = match.lostItemId === itemId;
    const expectedType = isItemLost ? "LOST" : "FOUND";
    const otherItemId = String(
      isItemLost ? match.foundItemId ?? "" : match.lostItemId ?? "",
    ).trim();

    if (!otherItemId || item.type !== expectedType) {
      invalidationPlans.push({path: matchDoc.path, reason: "ITEM_TYPE_CHANGED"});
      continue;
    }

    const otherSnap = batchMap.get(`items/${otherItemId}`);
    if (!otherSnap?.exists) {
      invalidationPlans.push({path: matchDoc.path, reason: "PARTNER_MISSING"});
      continue;
    }

    const otherItem = otherSnap.data ?? {};
    if (
      !isEligibleActiveItem(otherItemId, otherItem) ||
      otherItem.type !== oppositeType ||
      otherItem.category !== item.category ||
      otherItem.ownerId === item.ownerId
    ) {
      invalidationPlans.push({path: matchDoc.path, reason: "CRITERIA_MISMATCH"});
      continue;
    }

    const otherEmbedding = await resolveEmbedding(
      otherItemId,
      otherItem,
      batchMap.get(`itemEmbeddings/${otherItemId}`),
    );
    const similarity = calculateCosineSimilarity(sourceEmbedding, otherEmbedding);

    if (similarity < MIN_SIMILARITY) {
      invalidationPlans.push({
        path: matchDoc.path,
        reason: "SIMILARITY_BELOW_THRESHOLD",
        similarity,
      });
      continue;
    }

    const lostItemId = item.type === "LOST" ? itemId : otherItemId;
    const foundItemId = item.type === "FOUND" ? itemId : otherItemId;
    const participantIds = [String(item.ownerId), String(otherItem.ownerId)];
    const sameParticipants =
      Array.isArray(match.participantIds) &&
      match.participantIds.length === participantIds.length &&
      participantIds.every((id) => match.participantIds.includes(id));

    if (
      match.similarityScore !== similarity ||
      match.category !== item.category ||
      !sameParticipants
    ) {
      upsertPlans.set(matchDoc.path, {
        matchId: matchDoc.id,
        lostItemId,
        foundItemId,
        participantIds,
        category: String(item.category),
        similarity,
        partnerOwnerId: String(otherItem.ownerId),
        notifyIfCreated: false,
      });
    }
  }

  // 2) Evaluate new opposite-type same-category active candidates
  for (const cand of candidates) {
    const candidateData = cand.data;
    const candInfo = candidateMatchIds.get(cand.id);
    if (!candInfo) continue;

    const matchPath = `matches/${candInfo.matchId}`;
    const existingSnap = batchMap.get(matchPath);
    if (existingSnap?.exists) {
      const st = existingSnap.data?.status;
      if (st !== MATCH_STATUS_SUGGESTED && st !== MATCH_STATUS_INVALIDATED) {
        // Never overwrite DISMISSED or claim-progressed matches
        continue;
      }
    }

    const candEmbedding = await resolveEmbedding(
      cand.id,
      candidateData,
      batchMap.get(`itemEmbeddings/${cand.id}`),
    );
    const similarity = calculateCosineSimilarity(sourceEmbedding, candEmbedding);
    if (similarity < MIN_SIMILARITY) {
      continue;
    }

    const participantIds = [String(item.ownerId), String(candidateData.ownerId)];
    const existingData = existingSnap?.data;
    const sameParticipants =
      existingSnap?.exists &&
      Array.isArray(existingData?.participantIds) &&
      existingData.participantIds.length === participantIds.length &&
      participantIds.every((id) => existingData.participantIds.includes(id));

    if (
      existingSnap?.exists &&
      existingData?.status === MATCH_STATUS_SUGGESTED &&
      existingData?.similarityScore === similarity &&
      existingData?.category === item.category &&
      sameParticipants
    ) {
      continue;
    }

    upsertPlans.set(matchPath, {
      matchId: candInfo.matchId,
      lostItemId: candInfo.lostItemId,
      foundItemId: candInfo.foundItemId,
      participantIds,
      category: String(item.category),
      similarity,
      partnerOwnerId: String(candidateData.ownerId),
      notifyIfCreated:
        !existingSnap?.exists || existingData?.status === MATCH_STATUS_INVALIDATED,
    });
  }

  // Persist all new/updated embeddings in a single batched commit subrequest
  if (pendingEmbeddingWrites.length > 0) {
    await commitInChunks(deps.firestore, pendingEmbeddingWrites);
  }

  const newlyActivatedMatches = [];
  let appliedInvalidations = 0;

  // Apply match invalidations and upserts atomically inside 1 transaction (preserves concurrent DISMISSED states!)
  if (invalidationPlans.length > 0 || upsertPlans.size > 0) {
    await deps.firestore.runInTransaction(async (tx) => {
      const txPaths = Array.from(
        new Set([
          ...invalidationPlans.map((p) => p.path),
          ...upsertPlans.keys(),
        ]),
      );
      const txSnaps = await tx.batchGet(txPaths);

      for (const inv of invalidationPlans) {
        const snap = txSnaps.get(inv.path);
        if (!snap?.exists || snap.data?.status !== MATCH_STATUS_SUGGESTED) {
          continue;
        }
        const updatePayload = {
          status: MATCH_STATUS_INVALIDATED,
          invalidationReason: inv.reason,
          updatedAt: FieldValue.serverTimestamp(),
        };
        if (typeof inv.similarity === "number") {
          updatePayload.similarityScore = inv.similarity;
        }
        tx.update(inv.path, updatePayload);
        appliedInvalidations++;
      }

      for (const [matchPath, plan] of upsertPlans.entries()) {
        const snap = txSnaps.get(matchPath);
        if (!snap?.exists) {
          tx.create(matchPath, {
            lostItemId: plan.lostItemId,
            foundItemId: plan.foundItemId,
            participantIds: plan.participantIds,
            category: plan.category,
            similarityScore: plan.similarity,
            status: MATCH_STATUS_SUGGESTED,
            createdAt: FieldValue.serverTimestamp(),
            updatedAt: FieldValue.serverTimestamp(),
          });
          newlyActivatedMatches.push(plan);
          continue;
        }

        const currentStatus = snap.data?.status;
        if (
          currentStatus !== MATCH_STATUS_SUGGESTED &&
          currentStatus !== MATCH_STATUS_INVALIDATED
        ) {
          // Concurrent dismiss / progression happened -> respect it
          continue;
        }

        tx.update(matchPath, {
          participantIds: plan.participantIds,
          category: plan.category,
          similarityScore: plan.similarity,
          status: MATCH_STATUS_SUGGESTED,
          invalidationReason: FieldValue.delete(),
          updatedAt: FieldValue.serverTimestamp(),
        });
        if (currentStatus === MATCH_STATUS_INVALIDATED || plan.notifyIfCreated) {
          newlyActivatedMatches.push(plan);
        }
      }
    });
  }

  // Record recovery events & dispatch deduplicated notifications for newly created/reactivated matches
  const toNotify = newlyActivatedMatches.slice(0, MAX_NOTIFIED_MATCHES_PER_RUN);
  for (let idx = 0; idx < toNotify.length; idx++) {
    const plan = toNotify[idx];
    if (idx > 0 && (deps.getSubrequestsRemaining?.() ?? 50) < 10) {
      break;
    }
    const pct = Math.round(plan.similarity * 100);
    await Promise.all([
      recordRecoveryEvent(
        deps.firestore,
        plan.lostItemId,
        "AI_MATCH_DETECTED",
        plan.matchId,
        "Potential AI Match Detected",
        "A potential matching FOUND report was identified.",
        "SYSTEM",
      ),
      recordRecoveryEvent(
        deps.firestore,
        plan.foundItemId,
        "AI_MATCH_DETECTED",
        plan.matchId,
        "Potential AI Match Detected",
        "A potential matching LOST report was identified.",
        "SYSTEM",
      ),
      deps.notifications
        .dispatchUserNotification({
          recipientUid: uid,
          type: "MATCH",
          dedupKey: plan.matchId,
          title: "Potential AI Match Found",
          body: `A ${plan.category} report matched at ${pct}% text similarity.`,
          deepLinkRoute: "matches",
          targetId: plan.matchId,
        })
        .catch(() => false),
      deps.notifications
        .dispatchUserNotification({
          recipientUid: plan.partnerOwnerId,
          type: "MATCH",
          dedupKey: plan.matchId,
          title: "Potential AI Match Found",
          body: `A ${plan.category} report matched at ${pct}% text similarity.`,
          deepLinkRoute: "matches",
          targetId: plan.matchId,
        })
        .catch(() => false),
    ]);
  }

  return {
    processed: true,
    itemId,
    event: eventType,
    status: "ACTIVE",
    matchCount: upsertPlans.size,
    newMatchesCreated: newlyActivatedMatches.length,
    invalidatedCount: appliedInvalidations,
  };
}

/**
 * GET /api/matches
 * Lists match suggestions participating the authenticated caller, sorted by similarity DESC.
 * @param {{firestore: object}} deps Worker dependencies.
 * @param {string} callerUid Verified caller Firebase UID.
 * @param {URL} url Request URL for query params (`status`, `limit`).
 * @return {Promise<Array<Record<string, unknown>>>} Match records.
 */
export async function listMatchesForUser(deps, callerUid, url) {
  const uid = String(callerUid ?? "").trim();
  if (!uid) {
    throw new WorkflowError(401, "Authentication is required.");
  }

  const requestedStatus = String(
    url?.searchParams?.get("status") ?? MATCH_STATUS_SUGGESTED,
  )
    .trim()
    .toUpperCase();
  const rawLimit = Number(url?.searchParams?.get("limit") ?? 30);
  const limit = Number.isFinite(rawLimit)
    ? Math.max(1, Math.min(50, Math.trunc(rawLimit)))
    : 30;

  const where = [
    {field: "participantIds", op: "ARRAY_CONTAINS", value: uid},
  ];
  if (requestedStatus && requestedStatus !== "ALL") {
    where.push({field: "status", op: "EQUAL", value: requestedStatus});
  }

  const docs = await deps.firestore.runQuery("", {
    collectionId: "matches",
    where,
    limit,
  });

  return docs
    .map((doc) => ({
      matchId: doc.id,
      ...(doc.data ?? {}),
    }))
    .filter(
      (m) =>
        Array.isArray(m.participantIds) && m.participantIds.includes(uid),
    )
    .sort((a, b) => Number(b.similarityScore ?? 0) - Number(a.similarityScore ?? 0));
}

/**
 * POST /api/matches/dismiss
 * Permanently dismisses a SUGGESTED match for a verified match participant.
 * @param {{firestore: object}} deps Worker dependencies.
 * @param {string} callerUid Verified caller Firebase UID.
 * @param {Record<string, unknown>} input Request body (`matchId`).
 * @return {Promise<"DISMISSED">} Resulting match status.
 */
export async function processDismissMatch(deps, callerUid, input) {
  const uid = String(callerUid ?? "").trim();
  const matchId = String(input?.matchId ?? "").trim();

  if (!uid) {
    throw new WorkflowError(401, "Authentication is required.");
  }
  if (!matchId) {
    throw new WorkflowError(400, "matchId is required.");
  }

  const matchPath = `matches/${matchId}`;
  await deps.firestore.runInTransaction(async (tx) => {
    const snap = await tx.get(matchPath);
    if (!snap.exists) {
      throw new WorkflowError(404, "Match suggestion not found.");
    }

    const participants = Array.isArray(snap.data?.participantIds)
      ? snap.data.participantIds
      : [];
    if (!participants.includes(uid)) {
      throw new WorkflowError(
        403,
        "Only match participants can dismiss this suggestion.",
      );
    }

    const currentStatus = String(snap.data?.status ?? "");
    if (currentStatus === MATCH_STATUS_DISMISSED) {
      return;
    }
    if (currentStatus !== MATCH_STATUS_SUGGESTED) {
      throw new WorkflowError(
        409,
        `Cannot dismiss match in ${currentStatus || "UNKNOWN"} status.`,
      );
    }

    tx.update(matchPath, {
      status: MATCH_STATUS_DISMISSED,
      dismissedBy: uid,
      updatedAt: FieldValue.serverTimestamp(),
    });
  });

  return MATCH_STATUS_DISMISSED;
}

/**
 * POST /api/items/cleanup
 * Replaces `onItemDeleted` trigger: verifies item ownership, removes cached embeddings,
 * matches, recoveryEvents, and dangling claims, locks conversations, and deletes the item doc last.
 * Safe for retries even after `items/{itemId}` has been partially cleaned up.
 * @param {{firestore: object}} deps Worker dependencies.
 * @param {string} callerUid Verified owner Firebase UID.
 * @param {Record<string, unknown>} input Request JSON body (`itemId`).
 * @return {Promise<Record<string, unknown>>} Cleanup counts summary.
 */
export async function processCleanupDeletedItem(deps, callerUid, input) {
  const uid = String(callerUid ?? "").trim();
  const itemId = String(input?.itemId ?? "").trim();

  if (!uid) {
    throw new WorkflowError(401, "Authentication is required.");
  }
  if (!itemId) {
    throw new WorkflowError(400, "itemId is required.");
  }

  const itemPath = `items/${itemId}`;
  const embPath = `itemEmbeddings/${itemId}`;
  const snaps = await deps.firestore.batchGetDocuments([itemPath, embPath]);
  const itemSnap = snaps.get(itemPath);
  const embSnap = snaps.get(embPath);

  if (itemSnap?.exists && String(itemSnap.data?.ownerId ?? "").trim() !== uid) {
    throw new WorkflowError(
      403,
      "Only the report owner can delete or clean up this item.",
    );
  }
  if (!itemSnap?.exists && embSnap?.exists) {
    const embOwner = String(embSnap.data?.ownerId ?? "").trim();
    if (embOwner && embOwner !== uid) {
      throw new WorkflowError(
        403,
        "Only the report owner can clean up this item.",
      );
    }
  }

  const [
    eventDocs,
    lostMatches,
    foundMatches,
    lostConvs,
    foundConvs,
    foundClaims,
    lostClaims,
  ] = await Promise.all([
    deps.firestore.runQuery(itemPath, {collectionId: "recoveryEvents"}),
    deps.firestore.runQuery("", {
      collectionId: "matches",
      where: [{field: "lostItemId", op: "EQUAL", value: itemId}],
    }),
    deps.firestore.runQuery("", {
      collectionId: "matches",
      where: [{field: "foundItemId", op: "EQUAL", value: itemId}],
    }),
    deps.firestore.runQuery("", {
      collectionId: "conversations",
      where: [{field: "lostItemId", op: "EQUAL", value: itemId}],
    }),
    deps.firestore.runQuery("", {
      collectionId: "conversations",
      where: [{field: "foundItemId", op: "EQUAL", value: itemId}],
    }),
    deps.firestore.runQuery("", {
      collectionId: "claims",
      where: [{field: "foundItemId", op: "EQUAL", value: itemId}],
    }),
    deps.firestore.runQuery("", {
      collectionId: "claims",
      where: [{field: "lostItemId", op: "EQUAL", value: itemId}],
    }),
  ]);

  // Extra safeguard if item + embedding docs are both missing: require caller to be a participant in any referencing artifacts
  if (!itemSnap?.exists && !embSnap?.exists) {
    const artifacts = [
      ...lostMatches,
      ...foundMatches,
      ...lostConvs,
      ...foundConvs,
      ...foundClaims,
      ...lostClaims,
    ];
    for (const snap of artifacts) {
      const participants = Array.isArray(snap.data?.participantIds)
        ? snap.data.participantIds
        : [];
      if (participants.length > 0 && !participants.includes(uid)) {
        throw new WorkflowError(
          403,
          "You do not have permission to clean up this report.",
        );
      }
    }
  }

  const writes = [];
  const seenDeletePaths = new Set();
  const addDelete = (path) => {
    if (!seenDeletePaths.has(path)) {
      seenDeletePaths.add(path);
      writes.push({type: "delete", path});
    }
  };

  if (embSnap?.exists) {
    addDelete(embPath);
  }
  for (const ev of eventDocs) {
    addDelete(ev.path);
  }
  let deletedMatches = 0;
  for (const m of [...lostMatches, ...foundMatches]) {
    if (!seenDeletePaths.has(m.path)) deletedMatches++;
    addDelete(m.path);
  }
  let deletedClaims = 0;
  for (const c of [...foundClaims, ...lostClaims]) {
    if (!seenDeletePaths.has(c.path)) deletedClaims++;
    addDelete(c.path);
  }

  const seenConvs = new Set();
  let lockedConversations = 0;
  for (const conv of [...lostConvs, ...foundConvs]) {
    if (seenConvs.has(conv.path)) continue;
    seenConvs.add(conv.path);
    if (conv.data?.isReadOnly !== true) {
      writes.push({
        type: "update",
        path: conv.path,
        data: {
          isReadOnly: true,
          updatedAt: FieldValue.serverTimestamp(),
        },
      });
      lockedConversations++;
    }
  }

  // Delete `items/{itemId}` LAST so retries after partial failure can still verify item.ownerId === uid
  if (itemSnap?.exists) {
    addDelete(itemPath);
  }

  if (writes.length > 0) {
    await commitInChunks(deps.firestore, writes);
  }

  return {
    cleaned: true,
    summary: {
      deletedEmbedding: Boolean(embSnap?.exists),
      deletedMatches,
      deletedClaims,
      deletedRecoveryEvents: eventDocs.length,
      lockedConversations,
      deletedItem: Boolean(itemSnap?.exists),
    },
  };
}
