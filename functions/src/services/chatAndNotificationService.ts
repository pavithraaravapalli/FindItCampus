import {createHash} from "node:crypto";
import {getApps, initializeApp} from "firebase-admin/app";
import {FieldValue, getFirestore} from "firebase-admin/firestore";
import {getMessaging} from "firebase-admin/messaging";
import * as logger from "firebase-functions/logger";
import {WorkflowError} from "./workflowUtils";

if (getApps().length === 0) {
  initializeApp();
}

const db = getFirestore();

export type NotificationCategory =
  | "MATCH"
  | "CHAT"
  | "CLAIM"
  | "RECOVERY_STATUS"
  | "MODERATION";

export interface NotificationDispatchInput {
  recipientUid: string;
  type: NotificationCategory;
  dedupKey: string;
  title: string;
  body: string;
  deepLinkRoute: string;
  targetId: string;
}

export interface EnsureConversationInput {
  matchId?: string | null;
  claimId?: string | null;
  lostItemId?: string | null;
  foundItemId: string;
}

/**
 * Computes deterministic conversation ID for a report pair or claim.
 * @param {string | null | undefined} matchId Optional match ID.
 * @param {string | null | undefined} claimId Optional claim ID.
 * @param {string} foundItemId Found item ID.
 * @param {string | null | undefined} lostItemId Optional lost item ID.
 * @return {string} Deterministic conversation document ID.
 */
export function createConversationId(
  matchId: string | null | undefined,
  claimId: string | null | undefined,
  foundItemId: string,
  lostItemId?: string | null,
): string {
  const cleanMatch = matchId?.trim();
  if (cleanMatch) {
    return cleanMatch;
  }
  const cleanLost = lostItemId?.trim();
  if (cleanLost) {
    return `${cleanLost}__${foundItemId.trim()}`;
  }
  const cleanClaim = claimId?.trim();
  if (cleanClaim) {
    return `claim_${cleanClaim}`;
  }
  return createHash("sha256")
    .update(`chat:${foundItemId.trim()}`)
    .digest("hex");
}

/**
 * Computes deterministic notification ID to prevent duplicate delivery.
 * @param {string} recipientUid Target student UID.
 * @param {NotificationCategory} type Notification category.
 * @param {string} dedupKey Unique source event key.
 * @return {string} Deterministic notification ID.
 */
export function createNotificationId(
  recipientUid: string,
  type: NotificationCategory,
  dedupKey: string,
): string {
  return createHash("sha256")
    .update(`notif:${recipientUid}:${type}:${dedupKey}`)
    .digest("hex");
}

/**
 * Resolves notification delivery toggle for a given category.
 * @param {NotificationCategory} type Notification category.
 * @param {Record<string, unknown> | undefined} prefs Stored preferences.
 * @return {boolean} True when category is enabled.
 */
function preferenceFlagForType(
  type: NotificationCategory,
  prefs: Record<string, unknown> | undefined,
): boolean {
  if (!prefs) {
    return true;
  }
  switch (type) {
  case "MATCH":
    return prefs.matchesEnabled !== false;
  case "CHAT":
    return prefs.chatEnabled !== false;
  case "CLAIM":
    return prefs.claimsEnabled !== false;
  case "RECOVERY_STATUS":
    return prefs.statusEnabled !== false;
  case "MODERATION":
    return true;
  }
}

/**
 * Persists a deduplicated notification record and sends FCM push if enabled.
 * @param {NotificationDispatchInput} input Notification payload.
 * @return {Promise<boolean>} True if newly created and processed.
 */
export async function dispatchUserNotification(
  input: NotificationDispatchInput,
): Promise<boolean> {
  const uid = input.recipientUid.trim();
  if (!uid) {
    return false;
  }

  const prefSnap = await db
    .collection("users")
    .doc(uid)
    .collection("preferences")
    .doc("notifications")
    .get();
  const prefs = prefSnap.exists ? prefSnap.data() : undefined;
  if (!preferenceFlagForType(input.type, prefs)) {
    return false;
  }

  const notifId = createNotificationId(uid, input.type, input.dedupKey);
  const notifRef = db
    .collection("users")
    .doc(uid)
    .collection("notifications")
    .doc(notifId);

  try {
    await notifRef.create({
      notificationId: notifId,
      userId: uid,
      type: input.type,
      title: input.title.trim().slice(0, 100),
      body: input.body.trim().slice(0, 240),
      deepLinkRoute: input.deepLinkRoute.trim(),
      targetId: input.targetId.trim(),
      read: false,
      createdAt: FieldValue.serverTimestamp(),
    });
  } catch (error) {
    const err = error as {code?: unknown};
    if (err.code === 6 || err.code === "already-exists") {
      return false;
    }
    throw error;
  }

  const tokenSnap = await db
    .collection("users")
    .doc(uid)
    .collection("fcmTokens")
    .limit(20)
    .get();

  const tokens = tokenSnap.docs
    .map((doc) => ({
      ref: doc.ref,
      token: String(doc.get("token") ?? "").trim(),
    }))
    .filter((entry) => entry.token.length > 0);

  if (tokens.length === 0) {
    return true;
  }

  try {
    const response = await getMessaging().sendEachForMulticast({
      tokens: tokens.map((entry) => entry.token),
      notification: {
        title: input.title.trim().slice(0, 100),
        body: input.body.trim().slice(0, 240),
      },
      android: {
        priority: "high",
        notification: {
          channelId: "findit_campus_alerts",
        },
      },
      data: {
        type: input.type,
        deepLinkRoute: input.deepLinkRoute.trim(),
        targetId: input.targetId.trim(),
        notificationId: notifId,
      },
    });

    await Promise.all(
      response.responses.map(async (res, idx) => {
        const code = res.error?.code;
        if (
          !res.success &&
          (code === "messaging/registration-token-not-registered" ||
            code === "messaging/invalid-registration-token" ||
            code === "messaging/mismatched-credential")
        ) {
          await tokens[idx].ref.delete().catch(() => undefined);
        }
      }),
    );
  } catch (error) {
    logger.warn("FCM push delivery skipped or failed; inbox record saved.", {
      uid,
      notifId,
      error,
    });
  }

  return true;
}

/**
 * Ensures an in-app chat conversation exists between valid match/claim users.
 * @param {string} callerUid Authenticated student UID.
 * @param {EnsureConversationInput} input Conversation seed parameters.
 * @return {Promise<Record<string, unknown>>} Conversation metadata.
 */
export async function processEnsureConversation(
  callerUid: string,
  input: EnsureConversationInput,
): Promise<Record<string, unknown>> {
  const foundItemId = String(input.foundItemId ?? "").trim();
  const lostItemId = String(input.lostItemId ?? "").trim() || null;
  const matchId = String(input.matchId ?? "").trim() || null;
  const claimId = String(input.claimId ?? "").trim() || null;

  if (!foundItemId) {
    throw new WorkflowError(400, "foundItemId is required.");
  }

  const foundSnap = await db.collection("items").doc(foundItemId).get();
  if (!foundSnap.exists) {
    throw new WorkflowError(404, "Referenced found item does not exist.");
  }
  const foundData = foundSnap.data() ?? {};
  const finderId = String(foundData.ownerId ?? "").trim();
  const foundTitle = String(foundData.title ?? "Found Item").trim();
  const foundStatus = String(foundData.status ?? "ACTIVE");

  let otherUid = "";
  let itemTitle = foundTitle;

  if (claimId) {
    const claimSnap = await db.collection("claims").doc(claimId).get();
    if (!claimSnap.exists) {
      throw new WorkflowError(404, "Claim not found.");
    }
    const participants = (claimSnap.get("participantIds") as string[]) ?? [];
    if (!participants.includes(callerUid)) {
      throw new WorkflowError(403, "Not a participant in this claim.");
    }
    otherUid = participants.find((id) => id !== callerUid) ?? "";
  } else if (matchId) {
    const matchSnap = await db.collection("matches").doc(matchId).get();
    if (!matchSnap.exists) {
      throw new WorkflowError(404, "Match not found.");
    }
    const participants = (matchSnap.get("participantIds") as string[]) ?? [];
    if (!participants.includes(callerUid)) {
      throw new WorkflowError(403, "Not a participant in this match.");
    }
    otherUid = participants.find((id) => id !== callerUid) ?? "";
  } else if (lostItemId) {
    const lostSnap = await db.collection("items").doc(lostItemId).get();
    if (!lostSnap.exists) {
      throw new WorkflowError(404, "Referenced lost item does not exist.");
    }
    const lostOwnerId = String(lostSnap.get("ownerId") ?? "").trim();
    if (callerUid !== finderId && callerUid !== lostOwnerId) {
      throw new WorkflowError(403, "Not an owner of either matched report.");
    }
    otherUid = callerUid === finderId ? lostOwnerId : finderId;
    itemTitle = String(lostSnap.get("title") ?? foundTitle).trim();
  } else {
    throw new WorkflowError(
      400,
      "matchId, claimId, or lostItemId is required.",
    );
  }

  if (!otherUid || otherUid === callerUid) {
    throw new WorkflowError(409, "Cannot start chat with yourself.");
  }

  const participantIds = [callerUid, otherUid].sort();
  const conversationId = createConversationId(
    matchId,
    claimId,
    foundItemId,
    lostItemId,
  );
  const convRef = db.collection("conversations").doc(conversationId);
  const existing = await convRef.get();

  if (existing.exists) {
    return {
      conversationId,
      ...(existing.data() ?? {}),
    };
  }

  const isReadOnly = foundStatus === "RECOVERED" || foundStatus === "ARCHIVED";
  const record = {
    conversationId,
    matchId,
    claimId,
    lostItemId,
    foundItemId,
    itemTitle,
    participantIds,
    blockedBy: [] as string[],
    isReadOnly,
    lastMessage: "",
    lastMessageSenderId: "",
    createdAt: FieldValue.serverTimestamp(),
    updatedAt: FieldValue.serverTimestamp(),
  };

  await convRef.set(record);
  return record;
}

/**
 * Toggles user-level block status on a conversation.
 * @param {string} callerUid Authenticated student UID.
 * @param {string} conversationId Target conversation ID.
 * @param {boolean} block True to block, false to unblock.
 * @return {Promise<boolean>} Updated blocked state for caller.
 */
export async function processToggleConversationBlock(
  callerUid: string,
  conversationId: string,
  block: boolean,
): Promise<boolean> {
  const cleanId = conversationId.trim();
  if (!cleanId) {
    throw new WorkflowError(400, "conversationId is required.");
  }

  const convRef = db.collection("conversations").doc(cleanId);
  const snap = await convRef.get();
  if (!snap.exists) {
    throw new WorkflowError(404, "Conversation not found.");
  }
  const participants = (snap.get("participantIds") as string[]) ?? [];
  if (!participants.includes(callerUid)) {
    throw new WorkflowError(403, "Only conversation participants can block.");
  }

  await convRef.update({
    blockedBy: block ?
      FieldValue.arrayUnion(callerUid) :
      FieldValue.arrayRemove(callerUid),
    updatedAt: FieldValue.serverTimestamp(),
  });
  return block;
}

/**
 * Handles post-create message updates and recipient notifications.
 * @param {string} conversationId Conversation document ID.
 * @param {string} messageId Message document ID.
 * @param {Record<string, unknown>} msgData Created message payload.
 */
export async function processChatMessageCreated(
  conversationId: string,
  messageId: string,
  msgData: Record<string, unknown>,
): Promise<void> {
  const senderId = String(msgData.senderId ?? "").trim();
  const text = String(msgData.text ?? "").trim();
  if (!senderId || !text) {
    return;
  }

  const convRef = db.collection("conversations").doc(conversationId);
  const convSnap = await convRef.get();
  if (!convSnap.exists) {
    return;
  }

  await convRef.update({
    lastMessage: text.slice(0, 120),
    lastMessageSenderId: senderId,
    lastMessageAt: FieldValue.serverTimestamp(),
    updatedAt: FieldValue.serverTimestamp(),
  });

  const participants = (convSnap.get("participantIds") as string[]) ?? [];
  const blockedBy = (convSnap.get("blockedBy") as string[]) ?? [];
  const itemTitle = String(convSnap.get("itemTitle") ?? "Item Chat").trim();

  for (const uid of participants) {
    if (uid !== senderId && !blockedBy.includes(uid)) {
      await dispatchUserNotification({
        recipientUid: uid,
        type: "CHAT",
        dedupKey: `${conversationId}_${messageId}`,
        title: `New message: ${itemTitle}`,
        body: text.slice(0, 120),
        deepLinkRoute: `chat/${conversationId}`,
        targetId: conversationId,
      });
    }
  }
}

/**
 * Marks conversations referencing an item read-only once recovered/archived.
 * @param {string} itemId Item ID.
 */
export async function lockConversationsForResolvedItem(
  itemId: string,
): Promise<void> {
  const [lostSnaps, foundSnaps] = await Promise.all([
    db.collection("conversations").where("lostItemId", "==", itemId).get(),
    db.collection("conversations").where("foundItemId", "==", itemId).get(),
  ]);

  const seen = new Set<string>();
  const batch = db.batch();
  for (const doc of [...lostSnaps.docs, ...foundSnaps.docs]) {
    if (!seen.has(doc.id)) {
      seen.add(doc.id);
      batch.update(doc.ref, {
        isReadOnly: true,
        updatedAt: FieldValue.serverTimestamp(),
      });
    }
  }
  if (seen.size > 0) {
    await batch.commit();
  }
}
