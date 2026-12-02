import {sha256Hex} from "./googleServiceAuth.js";
import {FieldValue, FirestoreRestError} from "./firestoreRestClient.js";

const FCM_API_BASE = "https://fcm.googleapis.com/v1";
const MAX_FCM_TOKENS_PER_DISPATCH = 10;

const UNREGISTERED_ERROR_CODES = new Set([
  "UNREGISTERED",
  "SENDER_ID_MISMATCH",
]);

/**
 * Computes deterministic SHA-256 notification ID matching Cloud Functions convention.
 * @param {string} recipientUid Target student UID.
 * @param {string} type Notification category.
 * @param {string} dedupKey Unique source event key.
 * @return {Promise<string>} Hex notification document ID.
 */
export async function createNotificationId(recipientUid, type, dedupKey) {
  return sha256Hex(`notif:${recipientUid}:${type}:${dedupKey}`);
}

/**
 * Resolves notification delivery toggle for a given category.
 * @param {string} type Notification category.
 * @param {Record<string, unknown> | undefined} prefs Stored preferences document data.
 * @return {boolean} True when delivery is enabled for that category.
 */
export function preferenceFlagForType(type, prefs) {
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
    default:
      return true;
  }
}

/**
 * Inspects an FCM HTTP v1 error response to determine if the device token is permanently invalid.
 * @param {number} status HTTP status code.
 * @param {unknown} body Parsed JSON error payload.
 * @return {boolean} True if token should be pruned from Firestore.
 */
function isPermanentTokenError(status, body) {
  if (status === 404 || status === 410) {
    return true;
  }
  const details = Array.isArray(body?.error?.details) ? body.error.details : [];
  for (const detail of details) {
    if (UNREGISTERED_ERROR_CODES.has(String(detail?.errorCode ?? ""))) {
      return true;
    }
  }
  const message = String(body?.error?.message ?? "").toLowerCase();
  return (
    status === 400 &&
    message.includes("not a valid fcm registration token")
  );
}

/**
 * Creates an FCM HTTP v1 + Firestore notification dispatcher.
 * @param {{
 *   projectId: string,
 *   firestore: object,
 *   getAccessToken: () => Promise<string>,
 *   fetchFn?: typeof fetch
 * }} config Dependencies.
 * @return {{dispatchUserNotification: Function}} Notification dispatcher API.
 */
export function createFcmDispatcher(config) {
  const projectId = String(config?.projectId ?? "").trim();
  const firestore = config.firestore;
  const getAccessToken = config.getAccessToken;
  const fetchFn = config.fetchFn ?? ((...args) => globalThis.fetch(...args));

  if (!projectId || !firestore || !getAccessToken) {
    throw new Error("createFcmDispatcher requires projectId, firestore, and getAccessToken.");
  }

  const fcmSendUrl = `${FCM_API_BASE}/projects/${projectId}/messages:send`;

  /**
   * Persists a deduplicated notification record in `users/{uid}/notifications/{id}`
   * and sends FCM HTTP v1 push notifications if enabled by user preferences.
   * @param {{
   *   recipientUid: string,
   *   type: "MATCH" | "CHAT" | "CLAIM" | "RECOVERY_STATUS" | "MODERATION",
   *   dedupKey: string,
   *   title: string,
   *   body: string,
   *   deepLinkRoute: string,
   *   targetId: string
   * }} input Notification payload.
   * @return {Promise<boolean>} True if newly created and processed.
   */
  async function dispatchUserNotification(input) {
    const uid = String(input?.recipientUid ?? "").trim();
    if (!uid) {
      return false;
    }

    const prefSnap = await firestore.getDocument(
      `users/${uid}/preferences/notifications`,
    );
    const prefs = prefSnap.exists ? prefSnap.data : undefined;
    if (!preferenceFlagForType(input.type, prefs)) {
      return false;
    }

    const notifId = await createNotificationId(uid, input.type, input.dedupKey);
    const title = String(input.title ?? "").trim().slice(0, 100);
    const body = String(input.body ?? "").trim().slice(0, 240);
    const deepLinkRoute = String(input.deepLinkRoute ?? "").trim();
    const targetId = String(input.targetId ?? "").trim();

    try {
      await firestore.createDocument(`users/${uid}/notifications/${notifId}`, {
        notificationId: notifId,
        userId: uid,
        type: input.type,
        title,
        body,
        deepLinkRoute,
        targetId,
        read: false,
        createdAt: FieldValue.serverTimestamp(),
      });
    } catch (error) {
      if (error instanceof FirestoreRestError && error.code === "ALREADY_EXISTS") {
        return false;
      }
      throw error;
    }

    const tokenDocs = await firestore.runQuery(`users/${uid}`, {
      collectionId: "fcmTokens",
      limit: MAX_FCM_TOKENS_PER_DISPATCH,
    });

    const tokens = tokenDocs
      .map((doc) => ({
        path: doc.path,
        token: String(doc.data?.token ?? "").trim(),
      }))
      .filter((entry) => entry.token.length > 0);

    if (tokens.length === 0) {
      return true;
    }

    try {
      const accessToken = await getAccessToken();
      const staleTokenPaths = [];

      await Promise.all(
        tokens.map(async (entry) => {
          try {
            const response = await fetchFn(fcmSendUrl, {
              method: "POST",
              headers: {
                Authorization: `Bearer ${accessToken}`,
                "Content-Type": "application/json",
              },
              body: JSON.stringify({
                message: {
                  token: entry.token,
                  notification: {
                    title,
                    body,
                  },
                  android: {
                    priority: "HIGH",
                    notification: {
                      channel_id: "findit_campus_alerts",
                    },
                  },
                  data: {
                    type: String(input.type),
                    deepLinkRoute,
                    targetId,
                    notificationId: notifId,
                  },
                },
              }),
            });

            if (!response.ok) {
              const errBody = await response.json().catch(() => null);
              if (isPermanentTokenError(response.status, errBody)) {
                staleTokenPaths.push(entry.path);
              }
            }
          } catch {
            // Individual push failures must not block saved inbox notifications.
          }
        }),
      );

      if (staleTokenPaths.length > 0) {
        await firestore
          .commitWrites(staleTokenPaths.map((path) => ({type: "delete", path})))
          .catch(() => undefined);
      }
    } catch {
      // FCM access-token failure leaves the persisted Firestore inbox notification intact.
    }

    return true;
  }

  return {
    dispatchUserNotification,
  };
}
