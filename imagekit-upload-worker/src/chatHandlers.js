import {FieldValue} from "./firestoreRestClient.js";
import {sha256Hex} from "./googleServiceAuth.js";
import {WorkflowError} from "./workflowUtils.js";

/**
 * Computes deterministic conversation document ID matching Cloud Functions convention.
 * @param {string | null | undefined} matchId Optional match ID.
 * @param {string | null | undefined} claimId Optional claim ID.
 * @param {string} foundItemId Found item ID.
 * @param {string | null | undefined} lostItemId Optional lost item ID.
 * @return {Promise<string>} Deterministic conversation document ID.
 */
export async function createConversationId(
  matchId,
  claimId,
  foundItemId,
  lostItemId,
) {
  const cleanMatch = String(matchId ?? "").trim();
  if (cleanMatch) {
    return cleanMatch;
  }
  const cleanLost = String(lostItemId ?? "").trim();
  if (cleanLost) {
    return `${cleanLost}__${String(foundItemId ?? "").trim()}`;
  }
  const cleanClaim = String(claimId ?? "").trim();
  if (cleanClaim) {
    return `claim_${cleanClaim}`;
  }
  return sha256Hex(`chat:${String(foundItemId ?? "").trim()}`);
}

/**
 * Parses a Firestore decoded timestamp value (ISO string or Date) into epoch milliseconds.
 * @param {unknown} raw Timestamp value from decoded Firestore snapshot.
 * @return {number | null} Epoch ms or null when absent/unparseable.
 */
function toEpochMillis(raw) {
  if (raw instanceof Date) {
    return Number.isFinite(raw.getTime()) ? raw.getTime() : null;
  }
  if (typeof raw === "string" && raw.trim()) {
    const ms = Date.parse(raw);
    return Number.isFinite(ms) ? ms : null;
  }
  return null;
}

/**
 * POST /api/conversations/ensure
 * Authorizes participants against the referenced claim, match, or lost/found pair
 * and idempotently returns or creates the deterministic conversation document.
 * @param {{firestore: object}} deps Worker service clients.
 * @param {string} callerUid Verified caller Firebase UID.
 * @param {Record<string, unknown>} input Request JSON body.
 * @return {Promise<Record<string, unknown>>} Conversation metadata record.
 */
export async function processEnsureConversation(deps, callerUid, input) {
  const uid = String(callerUid ?? "").trim();
  const foundItemId = String(input?.foundItemId ?? "").trim();
  const lostItemId = String(input?.lostItemId ?? "").trim() || null;
  const matchId = String(input?.matchId ?? "").trim() || null;
  const claimId = String(input?.claimId ?? "").trim() || null;

  if (!uid) {
    throw new WorkflowError(401, "Authentication is required.");
  }
  if (!foundItemId) {
    throw new WorkflowError(400, "foundItemId is required.");
  }
  if (!claimId && !matchId && !lostItemId) {
    throw new WorkflowError(400, "matchId, claimId, or lostItemId is required.");
  }

  const conversationId = await createConversationId(
    matchId,
    claimId,
    foundItemId,
    lostItemId,
  );

  const foundPath = `items/${foundItemId}`;
  const convPath = `conversations/${conversationId}`;
  const claimPath = claimId ? `claims/${claimId}` : null;
  const matchPath = matchId ? `matches/${matchId}` : null;
  const lostPath = lostItemId ? `items/${lostItemId}` : null;

  const pathsToRead = [foundPath, convPath];
  if (claimPath) pathsToRead.push(claimPath);
  if (matchPath) pathsToRead.push(matchPath);
  if (lostPath) pathsToRead.push(lostPath);

  const snaps = await deps.firestore.batchGetDocuments(pathsToRead);

  const foundSnap = snaps.get(foundPath);
  if (!foundSnap?.exists) {
    throw new WorkflowError(404, "Referenced found item does not exist.");
  }
  const foundData = foundSnap.data ?? {};
  const finderId = String(foundData.ownerId ?? "").trim();
  const foundTitle = String(foundData.title ?? "Found Item").trim() || "Found Item";
  const foundStatus = String(foundData.status ?? "ACTIVE");

  let otherUid = "";
  let itemTitle = foundTitle;

  if (claimPath) {
    const claimSnap = snaps.get(claimPath);
    if (!claimSnap?.exists) {
      throw new WorkflowError(404, "Claim not found.");
    }
    const claimData = claimSnap.data ?? {};
    const participants = Array.isArray(claimData.participantIds)
      ? claimData.participantIds
      : [];
    if (!participants.includes(uid)) {
      throw new WorkflowError(403, "Not a participant in this claim.");
    }
    if (claimData.foundItemId && String(claimData.foundItemId) !== foundItemId) {
      throw new WorkflowError(403, "Claim does not match referenced found item.");
    }
    otherUid = participants.find((id) => id !== uid) ?? "";
  } else if (matchPath) {
    const matchSnap = snaps.get(matchPath);
    if (!matchSnap?.exists) {
      throw new WorkflowError(404, "Match not found.");
    }
    const matchData = matchSnap.data ?? {};
    const participants = Array.isArray(matchData.participantIds)
      ? matchData.participantIds
      : [];
    if (!participants.includes(uid)) {
      throw new WorkflowError(403, "Not a participant in this match.");
    }
    if (matchData.foundItemId && String(matchData.foundItemId) !== foundItemId) {
      throw new WorkflowError(403, "Match does not reference this found item.");
    }
    otherUid = participants.find((id) => id !== uid) ?? "";
  } else if (lostPath) {
    const lostSnap = snaps.get(lostPath);
    if (!lostSnap?.exists) {
      throw new WorkflowError(404, "Referenced lost item does not exist.");
    }
    const lostData = lostSnap.data ?? {};
    const lostOwnerId = String(lostData.ownerId ?? "").trim();
    if (uid !== finderId && uid !== lostOwnerId) {
      throw new WorkflowError(403, "Not an owner of either matched report.");
    }
    otherUid = uid === finderId ? lostOwnerId : finderId;
    itemTitle = String(lostData.title ?? foundTitle).trim() || foundTitle;
  }

  if (!otherUid || otherUid === uid) {
    throw new WorkflowError(409, "Cannot start chat with yourself.");
  }

  const existingSnap = snaps.get(convPath);
  if (existingSnap?.exists) {
    const existingData = existingSnap.data ?? {};
    const existingParticipants = Array.isArray(existingData.participantIds)
      ? existingData.participantIds
      : [];
    if (!existingParticipants.includes(uid)) {
      throw new WorkflowError(403, "Not a participant in this conversation.");
    }
    return {
      conversationId,
      ...existingData,
    };
  }

  const participantIds = [uid, otherUid].sort();
  const isReadOnly = foundStatus === "RECOVERED" || foundStatus === "ARCHIVED";

  const record = {
    conversationId,
    matchId,
    claimId,
    lostItemId,
    foundItemId,
    itemTitle,
    participantIds,
    blockedBy: [],
    isReadOnly,
    lastMessage: "",
    lastMessageSenderId: "",
    createdAt: FieldValue.serverTimestamp(),
    updatedAt: FieldValue.serverTimestamp(),
  };

  try {
    await deps.firestore.createDocument(convPath, record);
  } catch (error) {
    if (error?.code === "ALREADY_EXISTS") {
      const racedSnap = await deps.firestore.getDocument(convPath);
      if (racedSnap?.exists) {
        const racedParticipants = Array.isArray(racedSnap.data?.participantIds)
          ? racedSnap.data.participantIds
          : [];
        if (!racedParticipants.includes(uid)) {
          throw new WorkflowError(403, "Not a participant in this conversation.");
        }
        return {
          conversationId,
          ...(racedSnap.data ?? {}),
        };
      }
    }
    throw error;
  }

  return {
    conversationId,
    matchId,
    claimId,
    lostItemId,
    foundItemId,
    itemTitle,
    participantIds,
    blockedBy: [],
    isReadOnly,
    lastMessage: "",
    lastMessageSenderId: "",
  };
}

/**
 * POST /api/conversations/block
 * Toggles caller-level block entry (`blockedBy`) on a conversation they participate in.
 * @param {{firestore: object}} deps Worker service clients.
 * @param {string} callerUid Verified caller UID.
 * @param {Record<string, unknown>} input Request JSON body.
 * @return {Promise<boolean>} Updated blocked state for caller.
 */
export async function processToggleConversationBlock(deps, callerUid, input) {
  const uid = String(callerUid ?? "").trim();
  const conversationId = String(input?.conversationId ?? "").trim();

  if (!uid) {
    throw new WorkflowError(401, "Authentication is required.");
  }
  if (!conversationId) {
    throw new WorkflowError(400, "conversationId is required.");
  }
  if (typeof input?.block !== "boolean") {
    throw new WorkflowError(400, "block must be a boolean.");
  }
  const block = input.block;
  const convPath = `conversations/${conversationId}`;

  await deps.firestore.runInTransaction(async (tx) => {
    const convSnap = await tx.get(convPath);
    if (!convSnap.exists) {
      throw new WorkflowError(404, "Conversation not found.");
    }
    const participants = Array.isArray(convSnap.data?.participantIds)
      ? convSnap.data.participantIds
      : [];
    if (!participants.includes(uid)) {
      throw new WorkflowError(403, "Only conversation participants can block.");
    }

    tx.update(convPath, {
      blockedBy: block ? FieldValue.arrayUnion(uid) : FieldValue.arrayRemove(uid),
      updatedAt: FieldValue.serverTimestamp(),
    });
  });

  return block;
}

/**
 * POST /api/conversations/message-sent
 * Verifies sent message ownership and membership against Firestore, performs a monotonic
 * conversation preview update, and dispatches idempotent CHAT notifications + FCM pushes.
 * @param {{firestore: object, notifications: object}} deps Worker service clients.
 * @param {string} callerUid Verified sender UID.
 * @param {Record<string, unknown>} input Request JSON body (`conversationId`, `messageId`).
 * @return {Promise<{updated: boolean, previewStatus: string, notifiedUids: string[], notificationRetryNeeded: boolean}>} Summary.
 */
export async function processMessageSent(deps, callerUid, input) {
  const uid = String(callerUid ?? "").trim();
  const conversationId = String(input?.conversationId ?? "").trim();
  const messageId = String(input?.messageId ?? "").trim();

  if (!uid) {
    throw new WorkflowError(401, "Authentication is required.");
  }
  if (!conversationId) {
    throw new WorkflowError(400, "conversationId is required.");
  }
  if (!messageId) {
    throw new WorkflowError(400, "messageId is required.");
  }

  const convPath = `conversations/${conversationId}`;
  const msgPath = `conversations/${conversationId}/messages/${messageId}`;

  let previewUpdated = false;
  let previewStatus = "SKIPPED";
  let recipients = [];
  let itemTitle = "Item Chat";
  let previewText = "";

  await deps.firestore.runInTransaction(async (tx) => {
    const snaps = await tx.batchGet([convPath, msgPath]);
    const convSnap = snaps.get(convPath);
    if (!convSnap?.exists) {
      throw new WorkflowError(404, "Conversation not found.");
    }
    const msgSnap = snaps.get(msgPath);
    if (!msgSnap?.exists) {
      throw new WorkflowError(404, "Message not found.");
    }

    const conv = convSnap.data ?? {};
    const msg = msgSnap.data ?? {};
    const participants = Array.isArray(conv.participantIds) ? conv.participantIds : [];
    const blockedBy = Array.isArray(conv.blockedBy) ? conv.blockedBy : [];

    if (!participants.includes(uid)) {
      throw new WorkflowError(403, "Only conversation participants can post updates.");
    }
    if (String(msg.senderId ?? "").trim() !== uid) {
      throw new WorkflowError(403, "You can only notify for your own sent messages.");
    }

    const cleanText = String(msg.text ?? "").trim();
    if (!cleanText) {
      throw new WorkflowError(400, "Message text cannot be empty.");
    }
    if (conv.isReadOnly === true) {
      throw new WorkflowError(409, "Conversation is read-only.");
    }
    if (blockedBy.length > 0) {
      throw new WorkflowError(403, "Messaging is disabled while a participant is blocked.");
    }

    itemTitle = String(conv.itemTitle ?? "Item Chat").trim() || "Item Chat";
    previewText = cleanText.slice(0, 120);
    recipients = participants.filter((p) => p !== uid && !blockedBy.includes(p));

    const existingLastMsgId = String(conv.lastMessageId ?? "").trim();
    const existingLastAtMs = toEpochMillis(conv.lastMessageAt);
    const msgSentMs = toEpochMillis(msg.sentAt);

    if (existingLastMsgId === messageId) {
      previewUpdated = false;
      previewStatus = "ALREADY_PROCESSED";
      return;
    }

    if (
      existingLastAtMs !== null &&
      msgSentMs !== null &&
      msgSentMs < existingLastAtMs
    ) {
      previewUpdated = false;
      previewStatus = "NEWER_MESSAGE_PRESENT";
      return;
    }

    tx.update(convPath, {
      lastMessage: previewText,
      lastMessageSenderId: uid,
      lastMessageId: messageId,
      lastMessageAt:
        msgSentMs !== null ? new Date(msgSentMs) : FieldValue.serverTimestamp(),
      updatedAt: FieldValue.serverTimestamp(),
    });
    previewUpdated = true;
    previewStatus = "UPDATED";
  });

  const notifiedUids = [];
  let notificationRetryNeeded = false;

  for (const recipientUid of recipients) {
    try {
      const dispatched = await deps.notifications.dispatchUserNotification({
        recipientUid,
        type: "CHAT",
        dedupKey: `${conversationId}_${messageId}`,
        title: `New message: ${itemTitle}`,
        body: previewText,
        deepLinkRoute: `chat/${conversationId}`,
        targetId: conversationId,
      });
      if (dispatched) {
        notifiedUids.push(recipientUid);
      }
    } catch {
      notificationRetryNeeded = true;
    }
  }

  return {
    updated: previewUpdated,
    previewStatus,
    notifiedUids,
    notificationRetryNeeded,
  };
}
