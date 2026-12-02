import {createHash} from "node:crypto";
import {getApps, initializeApp} from "firebase-admin/app";
import {FieldValue, getFirestore} from "firebase-admin/firestore";
import {
  dispatchUserNotification,
  lockConversationsForResolvedItem,
} from "./chatAndNotificationService";
import {
  WorkflowError,
  handleWorkflowHttpError,
  verifyBearerUser,
} from "./workflowUtils";

if (getApps().length === 0) {
  initializeApp();
}

const db = getFirestore();

export {WorkflowError, handleWorkflowHttpError, verifyBearerUser};

export type ClaimStatus =
  | "PENDING"
  | "UNDER_REVIEW"
  | "APPROVED"
  | "REJECTED"
  | "CANCELLED"
  | "COMPLETED";

export type RecoveryActorRole = "OWNER" | "FINDER" | "CLAIMANT" | "SYSTEM";

export interface ClaimRecord {
  claimId?: string;
  matchId?: string | null;
  lostItemId?: string | null;
  foundItemId?: string;
  claimantId?: string;
  finderId?: string;
  participantIds?: string[];
  verificationPrompt?: string;
  privateAnswer?: string;
  reviewNote?: string | null;
  status?: ClaimStatus;
  responseCount?: number;
}

interface ItemDoc {
  itemId?: string;
  ownerId?: string;
  title?: string;
  type?: string;
  status?: string;
}

export interface SubmitClaimInput {
  foundItemId: string;
  lostItemId?: string | null;
  matchId?: string | null;
  verificationPrompt?: string;
  privateAnswer: string;
}

export interface ReviewClaimInput {
  claimId: string;
  action: "UNDER_REVIEW" | "APPROVED" | "REJECTED";
  verificationPrompt?: string;
  reviewNote?: string | null;
}

export interface ClaimActionInput {
  claimId: string;
}

export interface RespondToClaimReviewInput {
  claimId: string;
  privateAnswer: string;
}

export interface DismissMatchInput {
  matchId: string;
}

/**
 * Computes deterministic claim document ID for a found item and claimant.
 * @param {string} foundItemId Found item ID.
 * @param {string} claimantId Claimant UID.
 * @return {string} Deterministic claim ID.
 */
export function createClaimId(
  foundItemId: string,
  claimantId: string,
): string {
  return createHash("sha256")
    .update(`claim:${foundItemId}:${claimantId}`)
    .digest("hex");
}

/**
 * Records an idempotent recovery timeline milestone under an item.
 * @param {string} itemId Target item document ID.
 * @param {string} eventType Milestone type constant.
 * @param {string} refId Reference ID used to deduplicate retries.
 * @param {string} title Human-readable event title.
 * @param {string} description Non-sensitive event summary.
 * @param {RecoveryActorRole} actorRole Role triggering the milestone.
 */
export async function recordRecoveryEvent(
  itemId: string,
  eventType: string,
  refId: string,
  title: string,
  description: string,
  actorRole: RecoveryActorRole,
): Promise<void> {
  if (!itemId.trim()) {
    return;
  }

  const safeRef = createHash("sha256")
    .update(`${eventType}:${refId}`)
    .digest("hex")
    .slice(0, 16);
  const eventId = `${eventType}_${safeRef}`;
  const eventRef = db
    .collection("items")
    .doc(itemId)
    .collection("recoveryEvents")
    .doc(eventId);

  await db.runTransaction(async (transaction) => {
    const existing = await transaction.get(eventRef);
    if (existing.exists) {
      return;
    }

    transaction.create(eventRef, {
      eventId,
      itemId,
      eventType,
      title,
      description,
      actorRole,
      createdAt: FieldValue.serverTimestamp(),
    });
  });
}

/**
 * Submits a private ownership claim for a FOUND report.
 * Enforces no self-claims, no conflicting active claims, and no
 * reopening of completed claims.
 * @param {string} claimantId Authenticated claimant UID.
 * @param {SubmitClaimInput} input Claim payload.
 * @return {Promise<ClaimRecord>} Created claim record.
 */
export async function processSubmitClaim(
  claimantId: string,
  input: SubmitClaimInput,
): Promise<ClaimRecord> {
  const foundItemId = input.foundItemId?.trim() ?? "";
  const lostItemId = input.lostItemId?.trim() || null;
  const matchId = input.matchId?.trim() || null;
  const privateAnswer = input.privateAnswer?.trim() ?? "";
  const verificationPrompt =
    input.verificationPrompt?.trim() ||
    "Describe unique marks, stickers, or identifying contents.";

  if (!claimantId.trim()) {
    throw new WorkflowError(401, "Authentication is required.");
  }
  if (!foundItemId) {
    throw new WorkflowError(400, "Found item ID is required.");
  }
  if (privateAnswer.length < 5 || privateAnswer.length > 1000) {
    throw new WorkflowError(
      400,
      "Verification details must be between 5 and 1000 characters.",
    );
  }

  const claimId = createClaimId(foundItemId, claimantId);
  const claimRef = db.collection("claims").doc(claimId);
  const foundRef = db.collection("items").doc(foundItemId);
  const lostRef = lostItemId ? db.collection("items").doc(lostItemId) : null;

  let finderId = "";
  let foundTitle = "Found Item";

  await db.runTransaction(async (transaction) => {
    const foundSnap = await transaction.get(foundRef);
    if (!foundSnap.exists) {
      throw new WorkflowError(404, "Found report no longer exists.");
    }

    const foundItem = foundSnap.data() as ItemDoc;
    if (foundItem.type !== "FOUND") {
      throw new WorkflowError(
        400,
        "Claims can only be submitted on FOUND reports.",
      );
    }
    if (!foundItem.ownerId) {
      throw new WorkflowError(400, "Found report has no valid owner.");
    }
    if (foundItem.ownerId === claimantId) {
      throw new WorkflowError(403, "You cannot claim your own report.");
    }
    if (foundItem.status !== "ACTIVE") {
      throw new WorkflowError(
        409,
        "This item already has an active claim or has been resolved.",
      );
    }

    finderId = foundItem.ownerId;
    foundTitle = foundItem.title ?? "Found Item";

    if (lostRef) {
      const lostSnap = await transaction.get(lostRef);
      if (!lostSnap.exists) {
        throw new WorkflowError(404, "Referenced LOST report not found.");
      }
      const lostItem = lostSnap.data() as ItemDoc;
      if (lostItem.ownerId !== claimantId || lostItem.type !== "LOST") {
        throw new WorkflowError(
          403,
          "You can only link your own LOST report to a claim.",
        );
      }
      if (lostItem.status !== "ACTIVE" && lostItem.status !== "CLAIM_PENDING") {
        throw new WorkflowError(
          409,
          "Referenced LOST report is no longer active.",
        );
      }
    }

    if (matchId) {
      const matchSnap = await transaction.get(
        db.collection("matches").doc(matchId),
      );
      if (!matchSnap.exists) {
        throw new WorkflowError(404, "Referenced AI match does not exist.");
      }
      const participants = (matchSnap.get("participantIds") as string[]) ?? [];
      const matchFoundId = String(matchSnap.get("foundItemId") ?? "");
      const matchLostId = String(matchSnap.get("lostItemId") ?? "");
      if (
        !participants.includes(claimantId) ||
        matchFoundId !== foundItemId ||
        (lostItemId && matchLostId !== lostItemId)
      ) {
        throw new WorkflowError(
          403,
          "Invalid or unauthorized AI match reference for this claim.",
        );
      }
    }

    const activeClaimsQuery = db
      .collection("claims")
      .where("foundItemId", "==", foundItemId)
      .where("status", "in", ["PENDING", "UNDER_REVIEW", "APPROVED"])
      .limit(1);
    const activeClaimsSnap = await transaction.get(activeClaimsQuery);

    if (!activeClaimsSnap.empty) {
      throw new WorkflowError(
        409,
        "Another verification claim is already active for this item.",
      );
    }

    const existingClaimSnap = await transaction.get(claimRef);
    if (existingClaimSnap.exists) {
      const existing = existingClaimSnap.data() as ClaimRecord;
      if (existing.status === "COMPLETED") {
        throw new WorkflowError(
          409,
          "Completed claims cannot be reopened.",
        );
      }
      if (
        existing.status === "PENDING" ||
        existing.status === "UNDER_REVIEW" ||
        existing.status === "APPROVED"
      ) {
        throw new WorkflowError(409, "You already have an active claim.");
      }
    }

    transaction.set(claimRef, {
      claimId,
      matchId,
      lostItemId,
      foundItemId,
      claimantId,
      finderId,
      participantIds: [claimantId, finderId],
      verificationPrompt,
      privateAnswer,
      reviewNote: null,
      status: "PENDING",
      createdAt: existingClaimSnap.exists ?
        existingClaimSnap.get("createdAt") ?? FieldValue.serverTimestamp() :
        FieldValue.serverTimestamp(),
      updatedAt: FieldValue.serverTimestamp(),
    });

    transaction.update(foundRef, {
      status: "CLAIM_PENDING",
      updatedAt: FieldValue.serverTimestamp(),
    });

    if (lostRef) {
      transaction.update(lostRef, {
        status: "CLAIM_PENDING",
        updatedAt: FieldValue.serverTimestamp(),
      });
    }
  });

  await recordRecoveryEvent(
    foundItemId,
    "CLAIM_SUBMITTED",
    claimId,
    "Claim Request Submitted",
    `A claimant submitted private ownership verification for ${foundTitle}.`,
    "CLAIMANT",
  );

  await dispatchUserNotification({
    recipientUid: finderId,
    type: "CLAIM",
    dedupKey: `submit_${claimId}`,
    title: "New Ownership Claim Received",
    body: `Someone submitted ownership verification for ${foundTitle}.`,
    deepLinkRoute: `claim_detail/${claimId}`,
    targetId: claimId,
  });

  if (lostItemId) {
    await recordRecoveryEvent(
      lostItemId,
      "CLAIM_SUBMITTED",
      claimId,
      "Claim Request Submitted",
      "You submitted an ownership claim for review.",
      "CLAIMANT",
    );
  }

  return {
    claimId,
    matchId,
    lostItemId,
    foundItemId,
    claimantId,
    finderId,
    participantIds: [claimantId, finderId],
    verificationPrompt,
    privateAnswer,
    reviewNote: null,
    status: "PENDING",
  };
}

/**
 * Allows the finder to move a claim to UNDER_REVIEW, APPROVED, or REJECTED.
 * @param {string} reviewerId Authenticated finder UID.
 * @param {ReviewClaimInput} input Review payload.
 * @return {Promise<ClaimStatus>} Resulting claim status.
 */
export async function processReviewClaim(
  reviewerId: string,
  input: ReviewClaimInput,
): Promise<ClaimStatus> {
  const claimId = input.claimId?.trim() ?? "";
  const action = input.action;
  const reviewNote = input.reviewNote?.trim() || null;
  const promptUpdate = input.verificationPrompt?.trim();

  if (!reviewerId.trim()) {
    throw new WorkflowError(401, "Authentication is required.");
  }
  if (!claimId) {
    throw new WorkflowError(400, "Claim ID is required.");
  }
  if (!["UNDER_REVIEW", "APPROVED", "REJECTED"].includes(action)) {
    throw new WorkflowError(400, "Unsupported claim review action.");
  }

  const claimRef = db.collection("claims").doc(claimId);
  let foundItemId = "";
  let lostItemId: string | null = null;
  let claimantId = "";

  await db.runTransaction(async (transaction) => {
    const claimSnap = await transaction.get(claimRef);
    if (!claimSnap.exists) {
      throw new WorkflowError(404, "Claim not found.");
    }

    const claim = claimSnap.data() as ClaimRecord;
    if (claim.finderId !== reviewerId) {
      throw new WorkflowError(
        403,
        "Only the person who found this item can review this claim.",
      );
    }

    const currentStatus = claim.status;
    const valid =
      (currentStatus === "PENDING" &&
        ["UNDER_REVIEW", "APPROVED", "REJECTED"].includes(action)) ||
      (currentStatus === "UNDER_REVIEW" &&
        ["APPROVED", "REJECTED"].includes(action));

    if (!valid) {
      throw new WorkflowError(
        409,
        `Cannot transition claim from ${currentStatus ?? "UNKNOWN"}` +
          ` to ${action}.`,
      );
    }

    foundItemId = claim.foundItemId ?? "";
    lostItemId = claim.lostItemId ?? null;
    claimantId = claim.claimantId ?? "";

    const foundRef = db.collection("items").doc(foundItemId);
    const foundSnap = await transaction.get(foundRef);
    const lostRef = lostItemId ? db.collection("items").doc(lostItemId) : null;
    const lostSnap = lostRef ? await transaction.get(lostRef) : null;

    const claimUpdate: Record<string, unknown> = {
      status: action,
      reviewNote,
      updatedAt: FieldValue.serverTimestamp(),
    };
    if (promptUpdate) {
      claimUpdate.verificationPrompt = promptUpdate;
    }

    transaction.update(claimRef, claimUpdate);

    if (action === "REJECTED") {
      if (foundSnap.exists && foundSnap.get("status") === "CLAIM_PENDING") {
        transaction.update(foundRef, {
          status: "ACTIVE",
          updatedAt: FieldValue.serverTimestamp(),
        });
      }
      if (
        lostRef &&
        lostSnap?.exists &&
        lostSnap.get("status") === "CLAIM_PENDING"
      ) {
        transaction.update(lostRef, {
          status: "ACTIVE",
          updatedAt: FieldValue.serverTimestamp(),
        });
      }
    }
  });

  const eventMeta: Record<
    ReviewClaimInput["action"],
    {type: string; title: string; desc: string}
  > = {
    UNDER_REVIEW: {
      type: "CLAIM_UNDER_REVIEW",
      title: "Claim Under Review",
      desc: "The finder is reviewing verification details.",
    },
    APPROVED: {
      type: "CLAIM_APPROVED",
      title: "Claim Approved",
      desc: "Ownership verification was approved. Ready for handover.",
    },
    REJECTED: {
      type: "CLAIM_REJECTED",
      title: "Claim Rejected",
      desc: "Verification did not match; report returned to active status.",
    },
  };

  const meta = eventMeta[action];
  await recordRecoveryEvent(
    foundItemId,
    meta.type,
    `${claimId}_${action}`,
    meta.title,
    meta.desc,
    "FINDER",
  );
  if (lostItemId) {
    await recordRecoveryEvent(
      lostItemId,
      meta.type,
      `${claimId}_${action}`,
      meta.title,
      meta.desc,
      "FINDER",
    );
  }

  if (claimantId) {
    await dispatchUserNotification({
      recipientUid: claimantId,
      type: "CLAIM",
      dedupKey: `review_${claimId}_${action}`,
      title: meta.title,
      body: meta.desc,
      deepLinkRoute: `claim_detail/${claimId}`,
      targetId: claimId,
    });
  }

  return action;
}

/**
 * Allows the claimant to submit an updated verification answer when
 * a claim is UNDER_REVIEW, returning it to PENDING for the finder.
 * @param {string} claimantId Authenticated claimant UID.
 * @param {RespondToClaimReviewInput} input Claim ID and follow-up details.
 * @return {Promise<ClaimStatus>} Resulting claim status ("PENDING").
 */
export async function processRespondToClaimReview(
  claimantId: string,
  input: RespondToClaimReviewInput,
): Promise<ClaimStatus> {
  const claimId = input.claimId?.trim() ?? "";
  const privateAnswer = input.privateAnswer?.trim() ?? "";

  if (!claimantId.trim()) {
    throw new WorkflowError(401, "Authentication is required.");
  }
  if (!claimId) {
    throw new WorkflowError(400, "Claim ID is required.");
  }
  if (privateAnswer.length < 5 || privateAnswer.length > 1000) {
    throw new WorkflowError(
      400,
      "Updated verification details must be between 5 and 1000 characters.",
    );
  }

  const claimRef = db.collection("claims").doc(claimId);
  let foundItemId = "";
  let lostItemId: string | null = null;
  let finderId = "";
  let nextResponseCount = 1;

  await db.runTransaction(async (transaction) => {
    const claimSnap = await transaction.get(claimRef);
    if (!claimSnap.exists) {
      throw new WorkflowError(404, "Claim not found.");
    }

    const claim = claimSnap.data() as ClaimRecord;
    if (claim.claimantId !== claimantId) {
      throw new WorkflowError(
        403,
        "Only the claimant can respond to a claim review request.",
      );
    }
    if (claim.status !== "UNDER_REVIEW") {
      const currentStatus = claim.status ?? "UNKNOWN";
      throw new WorkflowError(
        409,
        `Cannot submit a follow-up response when claim is ${currentStatus}.`,
      );
    }

    foundItemId = claim.foundItemId ?? "";
    lostItemId = claim.lostItemId ?? null;
    finderId = claim.finderId ?? "";
    nextResponseCount = Number(claim.responseCount ?? 0) + 1;

    transaction.update(claimRef, {
      privateAnswer,
      status: "PENDING",
      responseCount: nextResponseCount,
      updatedAt: FieldValue.serverTimestamp(),
    });
  });

  const dedupRef = `${claimId}_R${nextResponseCount}`;
  await recordRecoveryEvent(
    foundItemId,
    "CLAIM_RESPONSE_SUBMITTED",
    dedupRef,
    "Claimant Updated Verification",
    "The claimant submitted follow-up ownership proof for review.",
    "CLAIMANT",
  );
  if (lostItemId) {
    await recordRecoveryEvent(
      lostItemId,
      "CLAIM_RESPONSE_SUBMITTED",
      dedupRef,
      "Claimant Updated Verification",
      "You submitted updated ownership verification details.",
      "CLAIMANT",
    );
  }

  if (finderId) {
    await dispatchUserNotification({
      recipientUid: finderId,
      type: "CLAIM",
      dedupKey: `claim_response_${dedupRef}`,
      title: "Claim Verification Updated",
      body: "The claimant responded with updated verification proof.",
      deepLinkRoute: `claim_detail/${claimId}`,
      targetId: claimId,
    });
  }

  return "PENDING";
}

/**
 * Allows the claimant to cancel a PENDING or UNDER_REVIEW claim.
 * @param {string} claimantId Authenticated claimant UID.
 * @param {ClaimActionInput} input Claim ID payload.
 */
export async function processCancelClaim(
  claimantId: string,
  input: ClaimActionInput,
): Promise<void> {
  const claimId = input.claimId?.trim() ?? "";
  if (!claimantId.trim()) {
    throw new WorkflowError(401, "Authentication is required.");
  }
  if (!claimId) {
    throw new WorkflowError(400, "Claim ID is required.");
  }

  const claimRef = db.collection("claims").doc(claimId);
  let foundItemId = "";
  let lostItemId: string | null = null;

  await db.runTransaction(async (transaction) => {
    const claimSnap = await transaction.get(claimRef);
    if (!claimSnap.exists) {
      throw new WorkflowError(404, "Claim not found.");
    }

    const claim = claimSnap.data() as ClaimRecord;
    if (claim.claimantId !== claimantId) {
      throw new WorkflowError(403, "Only the claimant can cancel this claim.");
    }
    if (claim.status !== "PENDING" && claim.status !== "UNDER_REVIEW") {
      throw new WorkflowError(
        409,
        `Cannot cancel a claim in ${claim.status ?? "UNKNOWN"} status.`,
      );
    }

    foundItemId = claim.foundItemId ?? "";
    lostItemId = claim.lostItemId ?? null;

    const foundRef = db.collection("items").doc(foundItemId);
    const foundSnap = await transaction.get(foundRef);
    const lostRef = lostItemId ? db.collection("items").doc(lostItemId) : null;
    const lostSnap = lostRef ? await transaction.get(lostRef) : null;

    transaction.update(claimRef, {
      status: "CANCELLED",
      updatedAt: FieldValue.serverTimestamp(),
    });

    if (foundSnap.exists && foundSnap.get("status") === "CLAIM_PENDING") {
      transaction.update(foundRef, {
        status: "ACTIVE",
        updatedAt: FieldValue.serverTimestamp(),
      });
    }
    if (
      lostRef &&
      lostSnap?.exists &&
      lostSnap.get("status") === "CLAIM_PENDING"
    ) {
      transaction.update(lostRef, {
        status: "ACTIVE",
        updatedAt: FieldValue.serverTimestamp(),
      });
    }
  });

  await recordRecoveryEvent(
    foundItemId,
    "CLAIM_CANCELLED",
    claimId,
    "Claim Cancelled",
    "The claimant withdrew the ownership claim.",
    "CLAIMANT",
  );
  if (lostItemId) {
    await recordRecoveryEvent(
      lostItemId,
      "CLAIM_CANCELLED",
      claimId,
      "Claim Cancelled",
      "You cancelled the ownership claim.",
      "CLAIMANT",
    );
  }
}

/**
 * Completes physical handover for an APPROVED claim and marks items RECOVERED.
 * @param {string} actorId Authenticated finder UID.
 * @param {ClaimActionInput} input Claim ID payload.
 */
export async function processCompleteHandover(
  actorId: string,
  input: ClaimActionInput,
): Promise<void> {
  const claimId = input.claimId?.trim() ?? "";
  if (!actorId.trim()) {
    throw new WorkflowError(401, "Authentication is required.");
  }
  if (!claimId) {
    throw new WorkflowError(400, "Claim ID is required.");
  }

  const claimRef = db.collection("claims").doc(claimId);
  let foundItemId = "";
  let lostItemId: string | null = null;
  let claimantId = "";

  await db.runTransaction(async (transaction) => {
    const claimSnap = await transaction.get(claimRef);
    if (!claimSnap.exists) {
      throw new WorkflowError(404, "Claim not found.");
    }

    const claim = claimSnap.data() as ClaimRecord;
    if (claim.finderId !== actorId) {
      throw new WorkflowError(
        403,
        "Only the finder can confirm physical handover completion.",
      );
    }
    if (claim.status !== "APPROVED") {
      throw new WorkflowError(
        409,
        "Claim must be APPROVED before completing handover.",
      );
    }

    foundItemId = claim.foundItemId ?? "";
    lostItemId = claim.lostItemId ?? null;
    claimantId = claim.claimantId ?? "";

    const foundRef = db.collection("items").doc(foundItemId);
    const foundSnap = await transaction.get(foundRef);
    const lostRef = lostItemId ? db.collection("items").doc(lostItemId) : null;
    const lostSnap = lostRef ? await transaction.get(lostRef) : null;

    transaction.update(claimRef, {
      status: "COMPLETED",
      updatedAt: FieldValue.serverTimestamp(),
    });

    if (foundSnap.exists) {
      transaction.update(foundRef, {
        status: "RECOVERED",
        updatedAt: FieldValue.serverTimestamp(),
      });
    }
    if (lostRef && lostSnap?.exists) {
      transaction.update(lostRef, {
        status: "RECOVERED",
        updatedAt: FieldValue.serverTimestamp(),
      });
    }
  });

  await recordRecoveryEvent(
    foundItemId,
    "HANDOVER_COMPLETED",
    claimId,
    "Handover Completed",
    "Item returned to verified owner and marked recovered.",
    "FINDER",
  );
  if (lostItemId) {
    await recordRecoveryEvent(
      lostItemId,
      "HANDOVER_COMPLETED",
      claimId,
      "Handover Completed",
      "Item returned and marked recovered.",
      "FINDER",
    );
  }

  await lockConversationsForResolvedItem(foundItemId);
  if (lostItemId) {
    await lockConversationsForResolvedItem(lostItemId);
  }

  const itemIdsToInvalidate = lostItemId ?
    [foundItemId, lostItemId] :
    [foundItemId];
  const matchQueries = itemIdsToInvalidate.flatMap((id) => [
    db.collection("matches").where("foundItemId", "==", id).get(),
    db.collection("matches").where("lostItemId", "==", id).get(),
  ]);
  const matchSnaps = await Promise.all(matchQueries);
  const seenMatches = new Set<string>();
  for (const snap of matchSnaps) {
    for (const matchDoc of snap.docs) {
      if (seenMatches.has(matchDoc.id)) {
        continue;
      }
      seenMatches.add(matchDoc.id);
      if (matchDoc.get("status") === "SUGGESTED") {
        await matchDoc.ref.update({
          status: "INVALIDATED",
          invalidationReason: "HANDOVER_COMPLETED",
          updatedAt: FieldValue.serverTimestamp(),
        });
      }
    }
  }

  if (claimantId) {
    await dispatchUserNotification({
      recipientUid: claimantId,
      type: "RECOVERY_STATUS",
      dedupKey: `handover_${claimId}`,
      title: "Item Handover Completed",
      body: "Your claimed item handover is marked recovered.",
      deepLinkRoute: `claim_detail/${claimId}`,
      targetId: claimId,
    });
  }
}

/**
 * Removes recoveryEvents subcollection docs and dangling claims
 * when an item is deleted.
 * @param {string} itemId Deleted item ID.
 */
export async function cleanupRecoveryAndClaimsForDeletedItem(
  itemId: string,
): Promise<void> {
  const eventsSnap = await db
    .collection("items")
    .doc(itemId)
    .collection("recoveryEvents")
    .get();

  for (const doc of eventsSnap.docs) {
    await doc.ref.delete();
  }

  const [foundClaims, lostClaims] = await Promise.all([
    db.collection("claims").where("foundItemId", "==", itemId).get(),
    db.collection("claims").where("lostItemId", "==", itemId).get(),
  ]);

  const seen = new Set<string>();
  for (const doc of [...foundClaims.docs, ...lostClaims.docs]) {
    if (seen.has(doc.id)) {
      continue;
    }
    seen.add(doc.id);
    await doc.ref.delete();
  }
}

/**
 * Allows a participant of a match suggestion to dismiss it permanently.
 * @param {string} callerUid Authenticated user UID.
 * @param {DismissMatchInput} input Match ID payload.
 * @return {Promise<string>} Resulting match status ("DISMISSED").
 */
export async function processDismissMatch(
  callerUid: string,
  input: DismissMatchInput,
): Promise<string> {
  const uid = callerUid.trim();
  const matchId = input.matchId?.trim() ?? "";

  if (!uid) {
    throw new WorkflowError(401, "Authentication is required.");
  }
  if (!matchId) {
    throw new WorkflowError(400, "matchId is required.");
  }

  const matchRef = db.collection("matches").doc(matchId);
  await db.runTransaction(async (transaction) => {
    const snap = await transaction.get(matchRef);
    if (!snap.exists) {
      throw new WorkflowError(404, "Match suggestion not found.");
    }

    const participants = Array.isArray(snap.get("participantIds")) ?
      (snap.get("participantIds") as string[]) :
      [];
    if (!participants.includes(uid)) {
      throw new WorkflowError(
        403,
        "Only match participants can dismiss this suggestion.",
      );
    }

    const currentStatus = String(snap.get("status") ?? "");
    if (currentStatus === "DISMISSED") {
      return;
    }
    if (currentStatus !== "SUGGESTED") {
      throw new WorkflowError(
        409,
        `Cannot dismiss match in ${currentStatus || "UNKNOWN"} status.`,
      );
    }

    transaction.update(matchRef, {
      status: "DISMISSED",
      dismissedBy: uid,
      updatedAt: FieldValue.serverTimestamp(),
    });
  });

  return "DISMISSED";
}
