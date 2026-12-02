import {FieldValue, FirestoreRestError} from "./firestoreRestClient.js";
import {sha256Hex} from "./googleServiceAuth.js";
import {WorkflowError} from "./workflowUtils.js";

/**
 * Computes deterministic claim document ID matching Cloud Functions (`sha256("claim:foundItemId:claimantId")`).
 * @param {string} foundItemId Found item ID.
 * @param {string} claimantId Claimant UID.
 * @return {Promise<string>} Deterministic hex claim ID.
 */
export async function createClaimId(foundItemId, claimantId) {
  return sha256Hex(`claim:${foundItemId}:${claimantId}`);
}

/**
 * Records an idempotent recovery timeline milestone under `items/{itemId}/recoveryEvents/{eventId}`
 * in a single Firestore REST subrequest using an `exists: false` precondition.
 * @param {object} firestore Firestore REST client.
 * @param {string} itemId Target item document ID.
 * @param {string} eventType Milestone constant.
 * @param {string} refId Reference ID used to deduplicate retries.
 * @param {string} title Human-readable event title.
 * @param {string} description Non-sensitive event summary.
 * @param {"OWNER" | "FINDER" | "CLAIMANT" | "SYSTEM"} actorRole Role triggering the milestone.
 */
export async function recordRecoveryEvent(
  firestore,
  itemId,
  eventType,
  refId,
  title,
  description,
  actorRole,
) {
  const cleanItemId = String(itemId ?? "").trim();
  if (!cleanItemId) {
    return;
  }

  const safeRef = (await sha256Hex(`${eventType}:${refId}`)).slice(0, 16);
  const eventId = `${eventType}_${safeRef}`;
  const eventPath = `items/${cleanItemId}/recoveryEvents/${eventId}`;

  try {
    await firestore.createDocument(eventPath, {
      eventId,
      itemId: cleanItemId,
      eventType,
      title,
      description,
      actorRole,
      createdAt: FieldValue.serverTimestamp(),
    });
  } catch (error) {
    if (error instanceof FirestoreRestError && error.code === "ALREADY_EXISTS") {
      return;
    }
    throw error;
  }
}

/**
 * Locks conversations referencing any of the given resolved item IDs and invalidates
 * SUGGESTED matches referencing them in one batched Firestore commit subrequest.
 * @param {object} firestore Firestore REST client.
 * @param {string[]} itemIds Resolved item document IDs.
 * @param {string} invalidationReason Match invalidation code.
 */
async function lockConversationsAndInvalidateMatches(
  firestore,
  itemIds,
  invalidationReason,
) {
  const cleanIds = Array.from(
    new Set((itemIds ?? []).map((id) => String(id ?? "").trim()).filter(Boolean)),
  );
  if (cleanIds.length === 0) {
    return;
  }

  const queries = cleanIds.flatMap((id) => [
    firestore.runQuery("", {
      collectionId: "conversations",
      where: [{field: "lostItemId", op: "EQUAL", value: id}],
    }),
    firestore.runQuery("", {
      collectionId: "conversations",
      where: [{field: "foundItemId", op: "EQUAL", value: id}],
    }),
    firestore.runQuery("", {
      collectionId: "matches",
      where: [{field: "lostItemId", op: "EQUAL", value: id}],
    }),
    firestore.runQuery("", {
      collectionId: "matches",
      where: [{field: "foundItemId", op: "EQUAL", value: id}],
    }),
  ]);

  const results = await Promise.all(queries);
  const seenPaths = new Set();
  const writes = [];

  for (const docs of results) {
    for (const snap of docs) {
      if (!snap.exists || seenPaths.has(snap.path)) {
        continue;
      }
      seenPaths.add(snap.path);

      if (snap.path.startsWith("conversations/")) {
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
      } else if (snap.path.startsWith("matches/")) {
        if (snap.data?.status === "SUGGESTED") {
          writes.push({
            type: "update",
            path: snap.path,
            data: {
              status: "INVALIDATED",
              invalidationReason,
              updatedAt: FieldValue.serverTimestamp(),
            },
          });
        }
      }
    }
  }

  if (writes.length > 0) {
    await firestore.commitWrites(writes);
  }
}

/**
 * Normalizes stored Firestore timestamp values (ISO string or Date) so preserving `createdAt` writes cleanly.
 * @param {unknown} rawValue Decoded timestamp value.
 * @return {Date | symbol} Date instance or serverTimestamp transform sentinel.
 */
function preserveTimestampOrServerNow(rawValue) {
  if (rawValue instanceof Date && Number.isFinite(rawValue.getTime())) {
    return rawValue;
  }
  if (typeof rawValue === "string" && rawValue.trim()) {
    const parsed = new Date(rawValue);
    if (Number.isFinite(parsed.getTime())) {
      return parsed;
    }
  }
  return FieldValue.serverTimestamp();
}

/**
 * POST /api/claims/submit handler logic.
 * Submits a private ownership claim for a FOUND report atomically.
 * @param {{firestore: object, notifications: object}} deps Worker service clients.
 * @param {string} claimantId Verified caller UID.
 * @param {Record<string, unknown>} input Request body.
 * @return {Promise<Record<string, unknown>>} Created claim record.
 */
export async function processSubmitClaim(deps, claimantId, input) {
  const uid = String(claimantId ?? "").trim();
  const foundItemId = String(input?.foundItemId ?? "").trim();
  const lostItemId = String(input?.lostItemId ?? "").trim() || null;
  const matchId = String(input?.matchId ?? "").trim() || null;
  const privateAnswer = String(input?.privateAnswer ?? "").trim();
  const verificationPrompt =
    String(input?.verificationPrompt ?? "").trim() ||
    "Describe unique marks, stickers, or identifying contents.";

  if (!uid) {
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

  const claimId = await createClaimId(foundItemId, uid);
  const foundPath = `items/${foundItemId}`;
  const claimPath = `claims/${claimId}`;
  const lostPath = lostItemId ? `items/${lostItemId}` : null;
  const matchPath = matchId ? `matches/${matchId}` : null;

  const pathsToRead = [foundPath, claimPath];
  if (lostPath) pathsToRead.push(lostPath);
  if (matchPath) pathsToRead.push(matchPath);

  let finderId = "";
  let foundTitle = "Found Item";

  await deps.firestore.runInTransaction(async (tx) => {
    const [snaps, activeClaims] = await Promise.all([
      tx.batchGet(pathsToRead),
      tx.query("", {
        collectionId: "claims",
        where: [
          {field: "foundItemId", op: "EQUAL", value: foundItemId},
          {field: "status", op: "IN", value: ["PENDING", "UNDER_REVIEW", "APPROVED"]},
        ],
        limit: 1,
      }),
    ]);

    const foundSnap = snaps.get(foundPath);
    if (!foundSnap?.exists) {
      throw new WorkflowError(404, "Found report no longer exists.");
    }

    const foundItem = foundSnap.data ?? {};
    if (foundItem.type !== "FOUND") {
      throw new WorkflowError(400, "Claims can only be submitted on FOUND reports.");
    }
    if (!foundItem.ownerId) {
      throw new WorkflowError(400, "Found report has no valid owner.");
    }
    if (foundItem.ownerId === uid) {
      throw new WorkflowError(403, "You cannot claim your own report.");
    }
    if (foundItem.status !== "ACTIVE") {
      throw new WorkflowError(
        409,
        "This item already has an active claim or has been resolved.",
      );
    }

    finderId = String(foundItem.ownerId);
    foundTitle = String(foundItem.title ?? "Found Item");

    if (lostPath) {
      const lostSnap = snaps.get(lostPath);
      if (!lostSnap?.exists) {
        throw new WorkflowError(404, "Referenced LOST report not found.");
      }
      const lostItem = lostSnap.data ?? {};
      if (lostItem.ownerId !== uid || lostItem.type !== "LOST") {
        throw new WorkflowError(
          403,
          "You can only link your own LOST report to a claim.",
        );
      }
      if (lostItem.status !== "ACTIVE" && lostItem.status !== "CLAIM_PENDING") {
        throw new WorkflowError(409, "Referenced LOST report is no longer active.");
      }
    }

    if (matchPath) {
      const matchSnap = snaps.get(matchPath);
      if (!matchSnap?.exists) {
        throw new WorkflowError(404, "Referenced AI match does not exist.");
      }
      const matchData = matchSnap.data ?? {};
      const participants = Array.isArray(matchData.participantIds)
        ? matchData.participantIds
        : [];
      const matchFoundId = String(matchData.foundItemId ?? "");
      const matchLostId = String(matchData.lostItemId ?? "");

      if (
        !participants.includes(uid) ||
        matchFoundId !== foundItemId ||
        (lostItemId && matchLostId !== lostItemId)
      ) {
        throw new WorkflowError(
          403,
          "Invalid or unauthorized AI match reference for this claim.",
        );
      }
    }

    if (activeClaims.length > 0) {
      throw new WorkflowError(
        409,
        "Another verification claim is already active for this item.",
      );
    }

    const existingClaimSnap = snaps.get(claimPath);
    if (existingClaimSnap?.exists) {
      const existingStatus = existingClaimSnap.data?.status;
      if (existingStatus === "COMPLETED") {
        throw new WorkflowError(409, "Completed claims cannot be reopened.");
      }
      if (
        existingStatus === "PENDING" ||
        existingStatus === "UNDER_REVIEW" ||
        existingStatus === "APPROVED"
      ) {
        throw new WorkflowError(409, "You already have an active claim.");
      }
    }

    tx.set(claimPath, {
      claimId,
      matchId,
      lostItemId,
      foundItemId,
      claimantId: uid,
      finderId,
      participantIds: [uid, finderId],
      verificationPrompt,
      privateAnswer,
      reviewNote: null,
      status: "PENDING",
      createdAt: existingClaimSnap?.exists
        ? preserveTimestampOrServerNow(existingClaimSnap.data?.createdAt)
        : FieldValue.serverTimestamp(),
      updatedAt: FieldValue.serverTimestamp(),
    });

    tx.update(foundPath, {
      status: "CLAIM_PENDING",
      updatedAt: FieldValue.serverTimestamp(),
    });

    if (lostPath) {
      tx.update(lostPath, {
        status: "CLAIM_PENDING",
        updatedAt: FieldValue.serverTimestamp(),
      });
    }
  });

  const postCommitTasks = [
    recordRecoveryEvent(
      deps.firestore,
      foundItemId,
      "CLAIM_SUBMITTED",
      claimId,
      "Claim Request Submitted",
      `A claimant submitted private ownership verification for ${foundTitle}.`,
      "CLAIMANT",
    ),
    deps.notifications.dispatchUserNotification({
      recipientUid: finderId,
      type: "CLAIM",
      dedupKey: `submit_${claimId}`,
      title: "New Ownership Claim Received",
      body: `Someone submitted ownership verification for ${foundTitle}.`,
      deepLinkRoute: `claim_detail/${claimId}`,
      targetId: claimId,
    }),
  ];

  if (lostItemId) {
    postCommitTasks.push(
      recordRecoveryEvent(
        deps.firestore,
        lostItemId,
        "CLAIM_SUBMITTED",
        claimId,
        "Claim Request Submitted",
        "You submitted an ownership claim for review.",
        "CLAIMANT",
      ),
    );
  }

  await Promise.all(postCommitTasks);

  return {
    claimId,
    matchId,
    lostItemId,
    foundItemId,
    claimantId: uid,
    finderId,
    participantIds: [uid, finderId],
    verificationPrompt,
    privateAnswer,
    reviewNote: null,
    status: "PENDING",
  };
}

/**
 * POST /api/claims/review handler logic.
 * Allows the finder to transition a claim to UNDER_REVIEW, APPROVED, or REJECTED.
 * @param {{firestore: object, notifications: object}} deps Worker service clients.
 * @param {string} reviewerId Verified finder UID.
 * @param {Record<string, unknown>} input Request body.
 * @return {Promise<"UNDER_REVIEW" | "APPROVED" | "REJECTED">} Resulting claim status.
 */
export async function processReviewClaim(deps, reviewerId, input) {
  const uid = String(reviewerId ?? "").trim();
  const claimId = String(input?.claimId ?? "").trim();
  const action = String(input?.action ?? "").trim();
  const reviewNote = String(input?.reviewNote ?? "").trim() || null;
  const promptUpdate = String(input?.verificationPrompt ?? "").trim();

  if (!uid) {
    throw new WorkflowError(401, "Authentication is required.");
  }
  if (!claimId) {
    throw new WorkflowError(400, "Claim ID is required.");
  }
  if (!["UNDER_REVIEW", "APPROVED", "REJECTED"].includes(action)) {
    throw new WorkflowError(400, "Unsupported claim review action.");
  }

  const claimPath = `claims/${claimId}`;
  let foundItemId = "";
  let lostItemId = null;
  let claimantId = "";

  await deps.firestore.runInTransaction(async (tx) => {
    const claimSnap = await tx.get(claimPath);
    if (!claimSnap.exists) {
      throw new WorkflowError(404, "Claim not found.");
    }

    const claim = claimSnap.data ?? {};
    if (claim.finderId !== uid) {
      throw new WorkflowError(
        403,
        "Only the person who found this item can review this claim.",
      );
    }

    const currentStatus = String(claim.status ?? "");
    const valid =
      (currentStatus === "PENDING" &&
        ["UNDER_REVIEW", "APPROVED", "REJECTED"].includes(action)) ||
      (currentStatus === "UNDER_REVIEW" &&
        ["APPROVED", "REJECTED"].includes(action));

    if (!valid) {
      throw new WorkflowError(
        409,
        `Cannot transition claim from ${currentStatus || "UNKNOWN"} to ${action}.`,
      );
    }

    foundItemId = String(claim.foundItemId ?? "");
    lostItemId = typeof claim.lostItemId === "string" && claim.lostItemId
      ? claim.lostItemId
      : null;
    claimantId = String(claim.claimantId ?? "");

    const foundPath = `items/${foundItemId}`;
    const lostPath = lostItemId ? `items/${lostItemId}` : null;
    const itemPaths = lostPath ? [foundPath, lostPath] : [foundPath];
    const itemSnaps = await tx.batchGet(itemPaths);

    const claimUpdate = {
      status: action,
      reviewNote,
      updatedAt: FieldValue.serverTimestamp(),
    };
    if (promptUpdate) {
      claimUpdate.verificationPrompt = promptUpdate;
    }

    tx.update(claimPath, claimUpdate);

    if (action === "REJECTED") {
      const foundSnap = itemSnaps.get(foundPath);
      if (foundSnap?.exists && foundSnap.data?.status === "CLAIM_PENDING") {
        tx.update(foundPath, {
          status: "ACTIVE",
          updatedAt: FieldValue.serverTimestamp(),
        });
      }
      if (lostPath) {
        const lostSnap = itemSnaps.get(lostPath);
        if (lostSnap?.exists && lostSnap.data?.status === "CLAIM_PENDING") {
          tx.update(lostPath, {
            status: "ACTIVE",
            updatedAt: FieldValue.serverTimestamp(),
          });
        }
      }
    }
  });

  const eventMeta = {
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
  }[action];

  const tasks = [
    recordRecoveryEvent(
      deps.firestore,
      foundItemId,
      eventMeta.type,
      `${claimId}_${action}`,
      eventMeta.title,
      eventMeta.desc,
      "FINDER",
    ),
  ];

  if (lostItemId) {
    tasks.push(
      recordRecoveryEvent(
        deps.firestore,
        lostItemId,
        eventMeta.type,
        `${claimId}_${action}`,
        eventMeta.title,
        eventMeta.desc,
        "FINDER",
      ),
    );
  }

  if (claimantId) {
    tasks.push(
      deps.notifications.dispatchUserNotification({
        recipientUid: claimantId,
        type: "CLAIM",
        dedupKey: `review_${claimId}_${action}`,
        title: eventMeta.title,
        body: eventMeta.desc,
        deepLinkRoute: `claim_detail/${claimId}`,
        targetId: claimId,
      }),
    );
  }

  await Promise.all(tasks);
  return action;
}

/**
 * POST /api/claims/respond handler logic.
 * Allows the claimant to respond with updated private verification details while UNDER_REVIEW.
 * @param {{firestore: object, notifications: object}} deps Worker service clients.
 * @param {string} claimantId Verified claimant UID.
 * @param {Record<string, unknown>} input Request body.
 * @return {Promise<"PENDING">} Resulting claim status.
 */
export async function processRespondToClaimReview(deps, claimantId, input) {
  const uid = String(claimantId ?? "").trim();
  const claimId = String(input?.claimId ?? "").trim();
  const privateAnswer = String(input?.privateAnswer ?? "").trim();

  if (!uid) {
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

  const claimPath = `claims/${claimId}`;
  let foundItemId = "";
  let lostItemId = null;
  let finderId = "";
  let nextResponseCount = 1;

  await deps.firestore.runInTransaction(async (tx) => {
    const claimSnap = await tx.get(claimPath);
    if (!claimSnap.exists) {
      throw new WorkflowError(404, "Claim not found.");
    }

    const claim = claimSnap.data ?? {};
    if (claim.claimantId !== uid) {
      throw new WorkflowError(
        403,
        "Only the claimant can respond to a claim review request.",
      );
    }
    if (claim.status !== "UNDER_REVIEW") {
      throw new WorkflowError(
        409,
        `Cannot submit a follow-up response when claim is ${String(claim.status ?? "UNKNOWN")}.`,
      );
    }

    foundItemId = String(claim.foundItemId ?? "");
    lostItemId = typeof claim.lostItemId === "string" && claim.lostItemId
      ? claim.lostItemId
      : null;
    finderId = String(claim.finderId ?? "");
    nextResponseCount = Number(claim.responseCount ?? 0) + 1;

    tx.update(claimPath, {
      privateAnswer,
      status: "PENDING",
      responseCount: nextResponseCount,
      updatedAt: FieldValue.serverTimestamp(),
    });
  });

  const dedupRef = `${claimId}_R${nextResponseCount}`;
  const tasks = [
    recordRecoveryEvent(
      deps.firestore,
      foundItemId,
      "CLAIM_RESPONSE_SUBMITTED",
      dedupRef,
      "Claimant Updated Verification",
      "The claimant submitted follow-up ownership proof for review.",
      "CLAIMANT",
    ),
  ];

  if (lostItemId) {
    tasks.push(
      recordRecoveryEvent(
        deps.firestore,
        lostItemId,
        "CLAIM_RESPONSE_SUBMITTED",
        dedupRef,
        "Claimant Updated Verification",
        "You submitted updated ownership verification details.",
        "CLAIMANT",
      ),
    );
  }

  if (finderId) {
    tasks.push(
      deps.notifications.dispatchUserNotification({
        recipientUid: finderId,
        type: "CLAIM",
        dedupKey: `claim_response_${dedupRef}`,
        title: "Claim Verification Updated",
        body: "The claimant responded with updated verification proof.",
        deepLinkRoute: `claim_detail/${claimId}`,
        targetId: claimId,
      }),
    );
  }

  await Promise.all(tasks);
  return "PENDING";
}

/**
 * POST /api/claims/cancel handler logic.
 * Allows the claimant to cancel a PENDING or UNDER_REVIEW claim and restores active items.
 * @param {{firestore: object}} deps Worker service clients.
 * @param {string} claimantId Verified claimant UID.
 * @param {Record<string, unknown>} input Request body.
 * @return {Promise<"CANCELLED">} Resulting claim status.
 */
export async function processCancelClaim(deps, claimantId, input) {
  const uid = String(claimantId ?? "").trim();
  const claimId = String(input?.claimId ?? "").trim();

  if (!uid) {
    throw new WorkflowError(401, "Authentication is required.");
  }
  if (!claimId) {
    throw new WorkflowError(400, "Claim ID is required.");
  }

  const claimPath = `claims/${claimId}`;
  let foundItemId = "";
  let lostItemId = null;

  await deps.firestore.runInTransaction(async (tx) => {
    const claimSnap = await tx.get(claimPath);
    if (!claimSnap.exists) {
      throw new WorkflowError(404, "Claim not found.");
    }

    const claim = claimSnap.data ?? {};
    if (claim.claimantId !== uid) {
      throw new WorkflowError(403, "Only the claimant can cancel this claim.");
    }
    if (claim.status !== "PENDING" && claim.status !== "UNDER_REVIEW") {
      throw new WorkflowError(
        409,
        `Cannot cancel a claim in ${String(claim.status ?? "UNKNOWN")} status.`,
      );
    }

    foundItemId = String(claim.foundItemId ?? "");
    lostItemId = typeof claim.lostItemId === "string" && claim.lostItemId
      ? claim.lostItemId
      : null;

    const foundPath = `items/${foundItemId}`;
    const lostPath = lostItemId ? `items/${lostItemId}` : null;
    const itemSnaps = await tx.batchGet(
      lostPath ? [foundPath, lostPath] : [foundPath],
    );

    tx.update(claimPath, {
      status: "CANCELLED",
      updatedAt: FieldValue.serverTimestamp(),
    });

    const foundSnap = itemSnaps.get(foundPath);
    if (foundSnap?.exists && foundSnap.data?.status === "CLAIM_PENDING") {
      tx.update(foundPath, {
        status: "ACTIVE",
        updatedAt: FieldValue.serverTimestamp(),
      });
    }
    if (lostPath) {
      const lostSnap = itemSnaps.get(lostPath);
      if (lostSnap?.exists && lostSnap.data?.status === "CLAIM_PENDING") {
        tx.update(lostPath, {
          status: "ACTIVE",
          updatedAt: FieldValue.serverTimestamp(),
        });
      }
    }
  });

  const tasks = [
    recordRecoveryEvent(
      deps.firestore,
      foundItemId,
      "CLAIM_CANCELLED",
      claimId,
      "Claim Cancelled",
      "The claimant withdrew the ownership claim.",
      "CLAIMANT",
    ),
  ];

  if (lostItemId) {
    tasks.push(
      recordRecoveryEvent(
        deps.firestore,
        lostItemId,
        "CLAIM_CANCELLED",
        claimId,
        "Claim Cancelled",
        "You cancelled the ownership claim.",
        "CLAIMANT",
      ),
    );
  }

  await Promise.all(tasks);
  return "CANCELLED";
}

/**
 * POST /api/claims/handover handler logic.
 * Completes physical handover for an APPROVED claim, marks items RECOVERED,
 * locks conversations, invalidates SUGGESTED matches, and notifies the claimant.
 * @param {{firestore: object, notifications: object}} deps Worker service clients.
 * @param {string} actorId Verified finder UID.
 * @param {Record<string, unknown>} input Request body.
 * @return {Promise<"COMPLETED">} Resulting claim status.
 */
export async function processCompleteHandover(deps, actorId, input) {
  const uid = String(actorId ?? "").trim();
  const claimId = String(input?.claimId ?? "").trim();

  if (!uid) {
    throw new WorkflowError(401, "Authentication is required.");
  }
  if (!claimId) {
    throw new WorkflowError(400, "Claim ID is required.");
  }

  const claimPath = `claims/${claimId}`;
  let foundItemId = "";
  let lostItemId = null;
  let claimantId = "";

  await deps.firestore.runInTransaction(async (tx) => {
    const claimSnap = await tx.get(claimPath);
    if (!claimSnap.exists) {
      throw new WorkflowError(404, "Claim not found.");
    }

    const claim = claimSnap.data ?? {};
    if (claim.finderId !== uid) {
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

    foundItemId = String(claim.foundItemId ?? "");
    lostItemId = typeof claim.lostItemId === "string" && claim.lostItemId
      ? claim.lostItemId
      : null;
    claimantId = String(claim.claimantId ?? "");

    const foundPath = `items/${foundItemId}`;
    const lostPath = lostItemId ? `items/${lostItemId}` : null;
    const itemSnaps = await tx.batchGet(
      lostPath ? [foundPath, lostPath] : [foundPath],
    );

    tx.update(claimPath, {
      status: "COMPLETED",
      updatedAt: FieldValue.serverTimestamp(),
    });

    if (itemSnaps.get(foundPath)?.exists) {
      tx.update(foundPath, {
        status: "RECOVERED",
        updatedAt: FieldValue.serverTimestamp(),
      });
    }
    if (lostPath && itemSnaps.get(lostPath)?.exists) {
      tx.update(lostPath, {
        status: "RECOVERED",
        updatedAt: FieldValue.serverTimestamp(),
      });
    }
  });

  const resolvedIds = lostItemId ? [foundItemId, lostItemId] : [foundItemId];
  const postTasks = [
    recordRecoveryEvent(
      deps.firestore,
      foundItemId,
      "HANDOVER_COMPLETED",
      claimId,
      "Handover Completed",
      "Item returned to verified owner and marked recovered.",
      "FINDER",
    ),
    lockConversationsAndInvalidateMatches(
      deps.firestore,
      resolvedIds,
      "HANDOVER_COMPLETED",
    ),
  ];

  if (lostItemId) {
    postTasks.push(
      recordRecoveryEvent(
        deps.firestore,
        lostItemId,
        "HANDOVER_COMPLETED",
        claimId,
        "Handover Completed",
        "Item returned and marked recovered.",
        "FINDER",
      ),
    );
  }

  if (claimantId) {
    postTasks.push(
      deps.notifications.dispatchUserNotification({
        recipientUid: claimantId,
        type: "RECOVERY_STATUS",
        dedupKey: `handover_${claimId}`,
        title: "Item Handover Completed",
        body: "Your claimed item handover is marked recovered.",
        deepLinkRoute: `claim_detail/${claimId}`,
        targetId: claimId,
      }),
    );
  }

  await Promise.all(postTasks);
  return "COMPLETED";
}
