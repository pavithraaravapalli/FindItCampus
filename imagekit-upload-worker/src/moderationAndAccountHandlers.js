import {recordRecoveryEvent} from "./claimsHandlers.js";
import {FieldValue} from "./firestoreRestClient.js";
import {WorkflowError} from "./workflowUtils.js";

const EMAIL_REGEX = /^[^\s@]+@[^\s@]+\.[^\s@]{2,}$/;
const PHONE_ALLOWED_CHARS = /^[+\d\s().-]+$/;
const ACCOUNT_DELETE_MAX_BATCH_ITEMS = 15;
const ACCOUNT_DELETE_MAX_BATCH_CONVS = 15;
const ACCOUNT_DELETE_MAX_BATCH_DOCS = 40;
const ACCOUNT_DELETE_MAX_MESSAGES_PER_CONV = 80;
const ACCOUNT_DELETE_MAX_EVENTS_PER_ITEM = 50;
const ACCOUNT_DELETE_MAX_EFFECTS_PER_PASS = 4;
const ACCOUNT_DELETE_EFFECTS_COLLECTION = "_pendingDeletionEffects";
const MODERATION_DEFAULT_PAGE_LIMIT = 80;
const MODERATION_DEFAULT_MAX_WRITES_PER_PASS = 240;
const MODERATION_MAX_ROUNDS_PER_PASS = 4;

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
 * POST /api/moderation/report
 * Admin-only moderation action (`DISMISS`, `HIDE_ITEM`, `RESTRICT_CHAT`) with bounded, resumable
 * related match and conversation cleanup for large items within Cloudflare Free limits.
 * @param {{
 *   firestore: object,
 *   notifications: object,
 *   getSubrequestsRemaining?: () => number,
 *   moderationPageLimit?: number,
 *   moderationMaxWritesPerPass?: number
 * }} deps Worker service clients.
 * @param {{uid: string, isAdmin: boolean}} caller Verified admin caller.
 * @param {Record<string, unknown>} input Request body (`reportId`, `action`, optional `moderatorNote`).
 * @return {Promise<{status: string, hasMore: boolean}>} Resulting report status and pagination flag.
 */
export async function processModerateAbuseReport(deps, caller, input) {
  const adminUid = String(caller?.uid ?? "").trim();
  if (!adminUid) {
    throw new WorkflowError(401, "Authentication is required.");
  }
  if (caller?.isAdmin !== true) {
    throw new WorkflowError(403, "Admin custom claim is required.");
  }

  const reportId = String(input?.reportId ?? "").trim();
  const action = String(input?.action ?? "").trim();
  const moderatorNote = String(input?.moderatorNote ?? "").trim() || null;

  if (!reportId) {
    throw new WorkflowError(400, "reportId is required.");
  }
  if (!["DISMISS", "HIDE_ITEM", "RESTRICT_CHAT"].includes(action)) {
    throw new WorkflowError(400, "Unsupported moderation action.");
  }

  const reportPath = `abuseReports/${reportId}`;
  const reportSnap = await deps.firestore.getDocument(reportPath);
  if (!reportSnap.exists) {
    throw new WorkflowError(404, "Abuse report not found.");
  }

  const reportData = reportSnap.data ?? {};
  const targetType = String(reportData.targetType ?? "").trim();
  const targetId = String(reportData.targetId ?? "").trim();
  const reporterId = String(reportData.reporterId ?? "").trim();
  const nextStatus = action === "DISMISS" ? "DISMISSED" : "RESOLVED";

  if (action === "HIDE_ITEM" && targetType !== "ITEM") {
    throw new WorkflowError(
      400,
      "HIDE_ITEM can only be applied to ITEM abuse reports.",
    );
  }
  if (action === "RESTRICT_CHAT" && targetType !== "CHAT") {
    throw new WorkflowError(
      400,
      "RESTRICT_CHAT can only be applied to CHAT abuse reports.",
    );
  }
  if ((action === "HIDE_ITEM" || action === "RESTRICT_CHAT") && !targetId) {
    throw new WorkflowError(
      400,
      `${action} requires a non-empty targetId.`,
    );
  }

  const batchedWrites = [];
  const queuedWritePaths = new Set();
  const queueUpdate = (path, data) => {
    if (queuedWritePaths.has(path)) {
      return false;
    }
    queuedWritePaths.add(path);
    batchedWrites.push({type: "update", path, data});
    return true;
  };

  let archivedItemExists = false;
  let hasMore = false;
  let nextCursors = null;

  if (action === "HIDE_ITEM") {
    const pageLimit =
      Number(deps?.moderationPageLimit) > 0
        ? Math.floor(Number(deps.moderationPageLimit))
        : MODERATION_DEFAULT_PAGE_LIMIT;
    const maxWritesPerPass =
      Number(deps?.moderationMaxWritesPerPass) > 0
        ? Math.floor(Number(deps.moderationMaxWritesPerPass))
        : MODERATION_DEFAULT_MAX_WRITES_PER_PASS;

    const itemPath = `items/${targetId}`;
    const itemSnap = await deps.firestore.getDocument(itemPath);
    if (itemSnap.exists) {
      archivedItemExists = true;
      if (itemSnap.data?.status !== "ARCHIVED") {
        queueUpdate(itemPath, {
          status: "ARCHIVED",
          updatedAt: FieldValue.serverTimestamp(),
        });
      }
    }

    const prevCursors =
      reportData.cleanupCursors && typeof reportData.cleanupCursors === "object"
        ? reportData.cleanupCursors
        : {};
    const streams = [
      {
        key: "lostMatches",
        collectionId: "matches",
        field: "lostItemId",
        kind: "match",
        after: prevCursors.lostMatchesAfter || null,
        done: prevCursors.lostMatchesDone === true,
      },
      {
        key: "foundMatches",
        collectionId: "matches",
        field: "foundItemId",
        kind: "match",
        after: prevCursors.foundMatchesAfter || null,
        done: prevCursors.foundMatchesDone === true,
      },
      {
        key: "lostConvs",
        collectionId: "conversations",
        field: "lostItemId",
        kind: "conv",
        after: prevCursors.lostConvsAfter || null,
        done: prevCursors.lostConvsDone === true,
      },
      {
        key: "foundConvs",
        collectionId: "conversations",
        field: "foundItemId",
        kind: "conv",
        after: prevCursors.foundConvsAfter || null,
        done: prevCursors.foundConvsDone === true,
      },
    ];

    for (let round = 0; round < MODERATION_MAX_ROUNDS_PER_PASS; round++) {
      const activeStreams = streams.filter((s) => !s.done);
      if (activeStreams.length === 0 || batchedWrites.length >= maxWritesPerPass) {
        break;
      }
      const remSubrequests = deps.getSubrequestsRemaining?.() ?? 50;
      if (remSubrequests <= activeStreams.length + 10) {
        break;
      }

      const pageResults = await Promise.all(
        activeStreams.map((stream) =>
          deps.firestore
            .runQuery("", {
              collectionId: stream.collectionId,
              where: [{field: stream.field, op: "EQUAL", value: targetId}],
              orderBy: [{field: "__name__", direction: "ASCENDING"}],
              startAfterName: stream.after || undefined,
              limit: pageLimit,
            })
            .then((docs) => ({stream, docs})),
        ),
      );

      let hitWriteBudget = false;
      for (const {stream, docs} of pageResults) {
        if (hitWriteBudget) {
          break;
        }
        let completedPage = true;
        for (const doc of docs) {
          if (!doc.exists) {
            stream.after = doc.path;
            continue;
          }
          const needsWrite =
            stream.kind === "match"
              ? doc.data?.status === "SUGGESTED"
              : doc.data?.isReadOnly !== true;

          if (needsWrite && batchedWrites.length >= maxWritesPerPass) {
            completedPage = false;
            hitWriteBudget = true;
            break;
          }

          if (needsWrite) {
            if (stream.kind === "match") {
              queueUpdate(doc.path, {
                status: "INVALIDATED",
                invalidationReason: "MODERATED",
                updatedAt: FieldValue.serverTimestamp(),
              });
            } else {
              queueUpdate(doc.path, {
                isReadOnly: true,
                updatedAt: FieldValue.serverTimestamp(),
              });
            }
          }
          stream.after = doc.path;
        }

        if (completedPage && docs.length < pageLimit) {
          stream.done = true;
          stream.after = null;
        }
      }
    }

    hasMore = streams.some((s) => !s.done);
    if (hasMore) {
      nextCursors = {
        lostMatchesAfter: streams[0].after,
        lostMatchesDone: streams[0].done,
        foundMatchesAfter: streams[1].after,
        foundMatchesDone: streams[1].done,
        lostConvsAfter: streams[2].after,
        lostConvsDone: streams[2].done,
        foundConvsAfter: streams[3].after,
        foundConvsDone: streams[3].done,
      };
    }
  } else if (action === "RESTRICT_CHAT") {
    const convPath = `conversations/${targetId}`;
    const convSnap = await deps.firestore.getDocument(convPath);
    if (!convSnap.exists) {
      throw new WorkflowError(404, "Target conversation no longer exists.");
    }
    if (convSnap.data?.isReadOnly !== true) {
      queueUpdate(convPath, {
        isReadOnly: true,
        updatedAt: FieldValue.serverTimestamp(),
      });
    }
  }

  if (hasMore) {
    batchedWrites.push({
      type: "update",
      path: reportPath,
      data: {
        cleanupCursors: nextCursors,
        moderatedBy: adminUid,
        updatedAt: FieldValue.serverTimestamp(),
      },
    });
  } else {
    batchedWrites.push({
      type: "update",
      path: reportPath,
      data: {
        status: nextStatus,
        actionTaken: action,
        moderatorNote,
        moderatedBy: adminUid,
        cleanupCursors: FieldValue.delete(),
        updatedAt: FieldValue.serverTimestamp(),
      },
    });
  }

  await commitInChunks(deps.firestore, batchedWrites);

  const postTasks = [];
  if (archivedItemExists && targetId) {
    postTasks.push(
      recordRecoveryEvent(
        deps.firestore,
        targetId,
        "ITEM_ARCHIVED",
        `${targetId}_ARCHIVED`,
        "Report Archived",
        "Report hidden following safety review.",
        "SYSTEM",
      ),
    );
  }

  if (!hasMore && reporterId) {
    postTasks.push(
      deps.notifications.dispatchUserNotification({
        recipientUid: reporterId,
        type: "MODERATION",
        dedupKey: `mod_${reportId}_${action}`,
        title: "Safety Report Reviewed",
        body:
          action === "DISMISS"
            ? "Moderators reviewed your report and dismissed the flag."
            : "Moderators reviewed your report and took protective action.",
        deepLinkRoute: "notifications",
        targetId: reportId,
      }),
    );
  }

  await Promise.all(postTasks);
  return {
    status: hasMore ? String(reportData.status ?? "OPEN") : nextStatus,
    hasMore,
  };
}

function isPlaceholderValue(value) {
  const lower = String(value ?? "").trim().toLowerCase();
  return (
    lower === "not configured yet" ||
    lower === "tbd" ||
    lower === "na" ||
    lower === "n/a" ||
    lower === "placeholder"
  );
}

/**
 * Validates Campus Help Desk configuration fields identically to adminToolsService.ts.
 * @param {Record<string, unknown>} input Candidate config payload.
 * @return {{officeName: string, officeLocation: string, officeHours: string, supportEmail: string, supportPhone: string}} Config.
 */
export function validateHelpDeskConfig(input) {
  const officeName = String(input?.officeName ?? "").trim();
  const officeLocation = String(input?.officeLocation ?? "").trim();
  const officeHours = String(input?.officeHours ?? "").trim();
  const supportEmail = String(input?.supportEmail ?? "").trim();
  const supportPhone = String(input?.supportPhone ?? "").trim();

  if (
    officeName.length < 2 ||
    officeName.length > 120 ||
    isPlaceholderValue(officeName)
  ) {
    throw new WorkflowError(
      400,
      "officeName must be a valid non-placeholder string (2..120 chars).",
    );
  }
  if (
    officeLocation.length < 2 ||
    officeLocation.length > 200 ||
    isPlaceholderValue(officeLocation)
  ) {
    throw new WorkflowError(
      400,
      "officeLocation must be a valid non-placeholder string (2..200 chars).",
    );
  }
  if (
    officeHours.length < 2 ||
    officeHours.length > 120 ||
    isPlaceholderValue(officeHours)
  ) {
    throw new WorkflowError(
      400,
      "officeHours must be a valid non-placeholder string (2..120 chars).",
    );
  }
  if (
    !EMAIL_REGEX.test(supportEmail) ||
    supportEmail.length > 160 ||
    isPlaceholderValue(supportEmail)
  ) {
    throw new WorkflowError(400, "supportEmail must be a valid email address.");
  }

  const digitCount = supportPhone.replace(/\D/g, "").length;
  if (
    supportPhone.length < 7 ||
    supportPhone.length > 25 ||
    !PHONE_ALLOWED_CHARS.test(supportPhone) ||
    digitCount < 7 ||
    isPlaceholderValue(supportPhone)
  ) {
    throw new WorkflowError(
      400,
      "supportPhone must be a valid phone number containing 7+ digits.",
    );
  }

  return {
    officeName,
    officeLocation,
    officeHours,
    supportEmail,
    supportPhone,
  };
}

/**
 * POST /api/admin/helpdesk
 * Admin-only update of `campusHelpDesk/config`.
 * @param {{firestore: object}} deps Worker service clients.
 * @param {{uid: string, isAdmin: boolean}} caller Verified admin caller.
 * @param {Record<string, unknown>} input Request body.
 * @return {Promise<Record<string, string>>} Saved configuration fields.
 */
export async function processUpdateHelpDeskConfig(deps, caller, input) {
  const adminUid = String(caller?.uid ?? "").trim();
  if (!adminUid) {
    throw new WorkflowError(401, "Authentication is required.");
  }
  if (caller?.isAdmin !== true) {
    throw new WorkflowError(403, "Admin custom claim is required.");
  }

  const validated = validateHelpDeskConfig(input);
  await deps.firestore.setDocument(
    "campusHelpDesk/config",
    {
      ...validated,
      updatedBy: adminUid,
      updatedAt: FieldValue.serverTimestamp(),
    },
    {merge: true},
  );

  return validated;
}

/**
 * POST /api/account/delete
 * Performs bounded, idempotent, resumable deletion of all user-owned Firestore data,
 * subcollections, partner item restoration, conversation cleanup/locking, and profile doc.
 * Leaves `users/{uid}` intact until the final pass (`hasMore === false`) so interrupted runs
 * or large workloads can resume safely within Cloudflare Free subrequest limits.
 * @param {{firestore: object, notifications: object, getSubrequestsRemaining?: () => number}} deps Worker deps.
 * @param {string} callerUid Verified caller Firebase UID (with recent auth_time <= 900s).
 * @return {Promise<{deleted: boolean, hasMore: boolean, summary: Record<string, number | boolean>}>} Summary.
 */
export async function processDeleteUserAccount(deps, callerUid) {
  const uid = String(callerUid ?? "").trim();
  if (!uid) {
    throw new WorkflowError(401, "Authentication is required.");
  }

  const summary = {
    deletedItems: 0,
    deletedMatches: 0,
    deletedClaims: 0,
    restoredPartnerItems: 0,
    lockedConversations: 0,
    deletedConversations: 0,
    deletedAbuseReports: 0,
    deletedSubcollectionDocs: 0,
    processedPartnerEffects: 0,
    pendingPartnerEffects: 0,
    deletedUserDoc: false,
  };

  let hasMore = false;
  const userPath = `users/${uid}`;

  // 1. Query bounded batches across all user-owned root collections & user subcollections (11 subrequests)
  const [
    userSnap,
    ownedItems,
    claimantClaims,
    finderClaims,
    participantMatches,
    participantConvs,
    authoredAbuseReports,
    fcmTokenDocs,
    prefDocs,
    notifDocs,
    storedPendingEffectDocs,
  ] = await Promise.all([
    deps.firestore.getDocument(userPath),
    deps.firestore.runQuery("", {
      collectionId: "items",
      where: [{field: "ownerId", op: "EQUAL", value: uid}],
      limit: ACCOUNT_DELETE_MAX_BATCH_ITEMS,
    }),
    deps.firestore.runQuery("", {
      collectionId: "claims",
      where: [{field: "claimantId", op: "EQUAL", value: uid}],
      limit: ACCOUNT_DELETE_MAX_BATCH_DOCS,
    }),
    deps.firestore.runQuery("", {
      collectionId: "claims",
      where: [{field: "finderId", op: "EQUAL", value: uid}],
      limit: ACCOUNT_DELETE_MAX_BATCH_DOCS,
    }),
    deps.firestore.runQuery("", {
      collectionId: "matches",
      where: [{field: "participantIds", op: "ARRAY_CONTAINS", value: uid}],
      limit: ACCOUNT_DELETE_MAX_BATCH_DOCS,
    }),
    deps.firestore.runQuery("", {
      collectionId: "conversations",
      where: [{field: "participantIds", op: "ARRAY_CONTAINS", value: uid}],
      limit: ACCOUNT_DELETE_MAX_BATCH_CONVS,
    }),
    deps.firestore.runQuery("", {
      collectionId: "abuseReports",
      where: [{field: "reporterId", op: "EQUAL", value: uid}],
      limit: ACCOUNT_DELETE_MAX_BATCH_DOCS,
    }),
    deps.firestore.runQuery(userPath, {
      collectionId: "fcmTokens",
      limit: ACCOUNT_DELETE_MAX_BATCH_DOCS,
    }),
    deps.firestore.runQuery(userPath, {
      collectionId: "preferences",
      limit: ACCOUNT_DELETE_MAX_BATCH_DOCS,
    }),
    deps.firestore.runQuery(userPath, {
      collectionId: "notifications",
      limit: ACCOUNT_DELETE_MAX_BATCH_DOCS,
    }),
    deps.firestore.runQuery(userPath, {
      collectionId: ACCOUNT_DELETE_EFFECTS_COLLECTION,
      limit: ACCOUNT_DELETE_MAX_BATCH_DOCS,
    }),
  ]);

  if (
    ownedItems.length === ACCOUNT_DELETE_MAX_BATCH_ITEMS ||
    claimantClaims.length === ACCOUNT_DELETE_MAX_BATCH_DOCS ||
    finderClaims.length === ACCOUNT_DELETE_MAX_BATCH_DOCS ||
    participantMatches.length === ACCOUNT_DELETE_MAX_BATCH_DOCS ||
    participantConvs.length === ACCOUNT_DELETE_MAX_BATCH_CONVS ||
    authoredAbuseReports.length === ACCOUNT_DELETE_MAX_BATCH_DOCS ||
    fcmTokenDocs.length === ACCOUNT_DELETE_MAX_BATCH_DOCS ||
    prefDocs.length === ACCOUNT_DELETE_MAX_BATCH_DOCS ||
    notifDocs.length === ACCOUNT_DELETE_MAX_BATCH_DOCS ||
    storedPendingEffectDocs.length === ACCOUNT_DELETE_MAX_BATCH_DOCS
  ) {
    hasMore = true;
  }

  const ownedItemIds = new Set(ownedItems.map((d) => d.id));
  const writes = [];
  const seenDeletePaths = new Set();
  const addDelete = (path) => {
    if (!seenDeletePaths.has(path)) {
      seenDeletePaths.add(path);
      writes.push({type: "delete", path});
      return true;
    }
    return false;
  };

  // 2. Gather claims & partner item IDs needing restoration
  const claimsMap = new Map();
  for (const cDoc of [...claimantClaims, ...finderClaims]) {
    claimsMap.set(cDoc.id, cDoc);
  }

  const partnerItemPaths = new Set();
  for (const cDoc of claimsMap.values()) {
    const status = String(cDoc.data?.status ?? "");
    if (["PENDING", "UNDER_REVIEW", "APPROVED"].includes(status)) {
      const fId = String(cDoc.data?.foundItemId ?? "").trim();
      const lId = String(cDoc.data?.lostItemId ?? "").trim();
      if (fId && !ownedItemIds.has(fId)) partnerItemPaths.add(`items/${fId}`);
      if (lId && !ownedItemIds.has(lId)) partnerItemPaths.add(`items/${lId}`);
    }
  }

  // Batch-read partner items & owned item embeddings in 1 subrequest
  const batchReadPaths = [
    ...partnerItemPaths,
    ...ownedItems.map((d) => `itemEmbeddings/${d.id}`),
  ];
  const partnerAndEmbMap =
    batchReadPaths.length > 0
      ? await deps.firestore.batchGetDocuments(batchReadPaths)
      : new Map();

  // Check recoveryEvents & claims/matches referencing owned items cleanly within subrequest budget
  const itemCleanupSubQueries = [];
  const maxItemsToDeepClean = Math.min(ownedItems.length, 6);
  if (ownedItems.length > maxItemsToDeepClean) {
    hasMore = true;
  }
  const activeOwnedSlice = ownedItems.slice(0, maxItemsToDeepClean);
  for (const itemDoc of activeOwnedSlice) {
    itemCleanupSubQueries.push(
      deps.firestore.runQuery(`items/${itemDoc.id}`, {
        collectionId: "recoveryEvents",
        limit: ACCOUNT_DELETE_MAX_EVENTS_PER_ITEM,
      }),
    );
  }

  // Single-participant conversations need message subcollections drained before doc deletion
  const singleParticipantConvs = [];
  const multiParticipantConvs = [];
  for (const convDoc of participantConvs) {
    const participants = Array.isArray(convDoc.data?.participantIds)
      ? convDoc.data.participantIds
      : [];
    const remaining = participants.filter((p) => p !== uid);
    if (remaining.length === 0) {
      singleParticipantConvs.push(convDoc);
    } else {
      multiParticipantConvs.push({convDoc, remaining});
    }
  }

  const maxSingleConvsPerPass = Math.min(singleParticipantConvs.length, 6);
  if (singleParticipantConvs.length > maxSingleConvsPerPass) {
    hasMore = true;
  }
  const convMsgSubQueries = singleParticipantConvs
    .slice(0, maxSingleConvsPerPass)
    .map((convDoc) =>
      deps.firestore
        .runQuery(convDoc.path, {
          collectionId: "messages",
          limit: ACCOUNT_DELETE_MAX_MESSAGES_PER_CONV,
        })
        .then((msgs) => ({convDoc, msgs})),
    );

  const [itemEventsResults, convMsgResults] = await Promise.all([
    Promise.all(itemCleanupSubQueries),
    Promise.all(convMsgSubQueries),
  ]);

  // 3. Restore surviving partner items & stage durable pending post-effects BEFORE deleting claims
  const newPartnerEffects = [];
  const seenRestoredItemIds = new Set();
  const stagedClaimDeletePaths = [];

  for (const [claimId, claimDoc] of claimsMap.entries()) {
    const data = claimDoc.data ?? {};
    const status = String(data.status ?? "");
    const foundItemId = String(data.foundItemId ?? "").trim();
    const lostItemId = String(data.lostItemId ?? "").trim();
    const finderId = String(data.finderId ?? "").trim();
    const claimantId = String(data.claimantId ?? "").trim();

    if (["PENDING", "UNDER_REVIEW", "APPROVED"].includes(status)) {
      if (foundItemId && !ownedItemIds.has(foundItemId)) {
        const foundSnap = partnerAndEmbMap.get(`items/${foundItemId}`);
        if (foundSnap?.exists && foundSnap.data?.status === "CLAIM_PENDING") {
          if (!seenRestoredItemIds.has(foundItemId)) {
            seenRestoredItemIds.add(foundItemId);
            writes.push({
              type: "update",
              path: `items/${foundItemId}`,
              data: {
                status: "ACTIVE",
                updatedAt: FieldValue.serverTimestamp(),
              },
            });
            summary.restoredPartnerItems++;
          }
          newPartnerEffects.push({
            effectId: `found_${claimId}`,
            itemId: foundItemId,
            refId: `acct_del_${claimId}`,
            title: "Claim Closed",
            desc: "Claimant account deleted; item returned to active listings.",
            recipientUid: finderId && finderId !== uid ? finderId : null,
            notifDedupKey: `acct_del_claim_${claimId}`,
            notifTitle: "Verification Claim Closed",
            notifBody: "A claimant deleted their account; item returned.",
          });
        }
      }

      if (lostItemId && !ownedItemIds.has(lostItemId)) {
        const lostSnap = partnerAndEmbMap.get(`items/${lostItemId}`);
        if (lostSnap?.exists && lostSnap.data?.status === "CLAIM_PENDING") {
          if (!seenRestoredItemIds.has(lostItemId)) {
            seenRestoredItemIds.add(lostItemId);
            writes.push({
              type: "update",
              path: `items/${lostItemId}`,
              data: {
                status: "ACTIVE",
                updatedAt: FieldValue.serverTimestamp(),
              },
            });
            summary.restoredPartnerItems++;
          }
          newPartnerEffects.push({
            effectId: `lost_${claimId}`,
            itemId: lostItemId,
            refId: `acct_del_${claimId}`,
            title: "Matched Report Removed",
            desc: "Matched found report was deleted; report returned to active.",
            recipientUid: claimantId && claimantId !== uid ? claimantId : null,
            notifDedupKey: `acct_del_found_${claimId}`,
            notifTitle: "Matched Report Removed",
            notifBody: "A matched report was deleted by its owner.",
          });
        }
      }
    }

    stagedClaimDeletePaths.push(claimDoc.path);
  }

  // Persist new partner post-effects durably before removing the source claim documents
  const effectQueue = new Map();
  for (const effDoc of storedPendingEffectDocs) {
    if (!effDoc?.exists) continue;
    const d = effDoc.data ?? {};
    const effectId = String(d.effectId ?? effDoc.id ?? "").trim();
    if (!effectId) continue;
    effectQueue.set(effectId, {
      effectId,
      itemId: String(d.itemId ?? "").trim(),
      refId: String(d.refId ?? "").trim(),
      title: String(d.title ?? "Claim Closed"),
      desc: String(d.desc ?? ""),
      recipientUid: String(d.recipientUid ?? "").trim() || null,
      notifDedupKey: String(d.notifDedupKey ?? "").trim(),
      notifTitle: String(d.notifTitle ?? "Verification Claim Closed"),
      notifBody: String(d.notifBody ?? ""),
    });
  }

  for (const eff of newPartnerEffects) {
    if (!effectQueue.has(eff.effectId)) {
      effectQueue.set(eff.effectId, eff);
    }
    writes.push({
      type: "set",
      path: `${userPath}/${ACCOUNT_DELETE_EFFECTS_COLLECTION}/${eff.effectId}`,
      data: {
        ...eff,
        createdAt: FieldValue.serverTimestamp(),
      },
    });
  }

  for (const claimPath of stagedClaimDeletePaths) {
    if (addDelete(claimPath)) {
      summary.deletedClaims++;
    }
  }

  // 4. Delete owned items, their recoveryEvents & embeddings (when subcollection completely drained)
  for (let i = 0; i < activeOwnedSlice.length; i++) {
    const itemDoc = activeOwnedSlice[i];
    const evDocs = itemEventsResults[i] ?? [];
    for (const ev of evDocs) {
      if (addDelete(ev.path)) {
        summary.deletedSubcollectionDocs++;
      }
    }
    const embPath = `itemEmbeddings/${itemDoc.id}`;
    if (partnerAndEmbMap.get(embPath)?.exists) {
      addDelete(embPath);
    }

    if (evDocs.length === ACCOUNT_DELETE_MAX_EVENTS_PER_ITEM) {
      // Keep item document for next pass until recoveryEvents subcollection is empty
      hasMore = true;
    } else if (addDelete(itemDoc.path)) {
      summary.deletedItems++;
    }
  }

  // 5. Delete residual matches involving this user
  for (const mDoc of participantMatches) {
    if (addDelete(mDoc.path)) {
      summary.deletedMatches++;
    }
  }

  // 6. Lock surviving multi-participant conversations or delete drained single-participant ones
  for (const {convDoc, remaining} of multiParticipantConvs) {
    writes.push({
      type: "update",
      path: convDoc.path,
      data: {
        participantIds: remaining,
        isReadOnly: true,
        deletedParticipantIds: FieldValue.arrayUnion(uid),
        updatedAt: FieldValue.serverTimestamp(),
      },
    });
    summary.lockedConversations++;
  }

  for (const {convDoc, msgs} of convMsgResults) {
    for (const msg of msgs) {
      if (addDelete(msg.path)) {
        summary.deletedSubcollectionDocs++;
      }
    }
    if (msgs.length === ACCOUNT_DELETE_MAX_MESSAGES_PER_CONV) {
      hasMore = true;
    } else if (addDelete(convDoc.path)) {
      summary.deletedConversations++;
    }
  }

  // 7. Delete abuseReports authored by uid
  for (const reportDoc of authoredAbuseReports) {
    if (addDelete(reportDoc.path)) {
      summary.deletedAbuseReports++;
    }
  }

  // 8. Delete user subcollection docs (`fcmTokens`, `preferences`, `notifications`)
  for (const subDoc of [...fcmTokenDocs, ...prefDocs, ...notifDocs]) {
    if (addDelete(subDoc.path)) {
      summary.deletedSubcollectionDocs++;
    }
  }

  const allEffects = Array.from(effectQueue.values());
  const effectsBudget =
    Number(deps?.accountDeleteMaxEffectsPerPass) > 0
      ? Math.floor(Number(deps.accountDeleteMaxEffectsPerPass))
      : ACCOUNT_DELETE_MAX_EFFECTS_PER_PASS;

  if (allEffects.length > effectsBudget) {
    hasMore = true;
  }

  // 9. Delete `users/{uid}` ONLY when no data batches AND no pending partner effects remain
  if (!hasMore && allEffects.length === 0 && userSnap.exists) {
    if (addDelete(userPath)) {
      summary.deletedUserDoc = true;
    }
  }

  if (writes.length > 0) {
    await commitInChunks(deps.firestore, writes);
  }

  // 10. Process bounded pending partner effects idempotently & delete completed queue entries
  const effectsToProcess = allEffects.slice(0, effectsBudget);
  let remainingEffects = allEffects.length - effectsToProcess.length;
  const succeededEffectPaths = [];
  let deferredDueToBudget = false;
  let effectError = null;

  for (let i = 0; i < effectsToProcess.length; i++) {
    const eff = effectsToProcess[i];
    if (i > 0) {
      const rem = deps.getSubrequestsRemaining?.() ?? 50;
      if (rem < 12) {
        deferredDueToBudget = true;
        remainingEffects += effectsToProcess.length - i;
        break;
      }
    }

    try {
      await recordRecoveryEvent(
        deps.firestore,
        eff.itemId,
        "CLAIM_CANCELLED",
        eff.refId,
        eff.title,
        eff.desc,
        "SYSTEM",
      );
      if (eff.recipientUid) {
        await deps.notifications.dispatchUserNotification({
          recipientUid: eff.recipientUid,
          type: "CLAIM",
          dedupKey: eff.notifDedupKey,
          title: eff.notifTitle,
          body: eff.notifBody,
          deepLinkRoute: `item_detail/${eff.itemId}`,
          targetId: eff.itemId,
        });
      }
      succeededEffectPaths.push(
        `${userPath}/${ACCOUNT_DELETE_EFFECTS_COLLECTION}/${eff.effectId}`,
      );
      summary.processedPartnerEffects++;
    } catch (err) {
      effectError = err;
      remainingEffects += effectsToProcess.length - i;
      break;
    }
  }

  if (remainingEffects > 0 || deferredDueToBudget || effectError) {
    hasMore = true;
  }

  const finalEffectWrites = succeededEffectPaths.map((path) => ({
    type: "delete",
    path,
  }));
  if (!hasMore && !effectError && userSnap.exists && !seenDeletePaths.has(userPath)) {
    finalEffectWrites.push({type: "delete", path: userPath});
    summary.deletedUserDoc = true;
  }
  if (finalEffectWrites.length > 0) {
    await commitInChunks(deps.firestore, finalEffectWrites);
  }
  if (effectError) {
    throw effectError;
  }

  summary.pendingPartnerEffects = remainingEffects;

  return {
    deleted: !hasMore,
    hasMore,
    summary,
  };
}
