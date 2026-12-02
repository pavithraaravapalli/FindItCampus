import {getApps, initializeApp} from "firebase-admin/app";
import {FieldValue, getFirestore} from "firebase-admin/firestore";
import {getStorage} from "firebase-admin/storage";
import {dispatchUserNotification} from "./chatAndNotificationService";
import {
  cleanupRecoveryAndClaimsForDeletedItem,
  recordRecoveryEvent,
} from "./recoveryService";
import {WorkflowError} from "./workflowUtils";

if (getApps().length === 0) {
  initializeApp();
}

const db = getFirestore();

export interface AccountDeletionSummary {
  deletedItems: number;
  deletedMatches: number;
  deletedClaims: number;
  lockedConversations: number;
  deletedConversations: number;
  deletedAbuseReports: number;
  deletedSubcollectionDocs: number;
  deletedStoragePaths: number;
}

/**
 * Deletes all documents inside a subcollection in chunks.
 * @param {FirebaseFirestore.CollectionReference} colRef Target collection.
 * @return {Promise<number>} Number of deleted documents.
 */
async function deleteCollectionDocs(
  colRef: FirebaseFirestore.CollectionReference,
): Promise<number> {
  let deleted = 0;
  let hasMore = true;
  while (hasMore) {
    const snap = await colRef.limit(200).get();
    if (snap.empty) {
      break;
    }
    const batch = db.batch();
    for (const docSnap of snap.docs) {
      batch.delete(docSnap.ref);
    }
    await batch.commit();
    deleted += snap.size;
    hasMore = snap.size === 200;
  }
  return deleted;
}

/**
 * Best-effort deletion of known Storage paths using Admin SDK.
 * @param {string[]} storagePaths List of bucket object paths.
 * @return {Promise<number>} Count of paths attempted cleanly.
 */
async function deleteStoragePathsBestEffort(
  storagePaths: string[],
): Promise<number> {
  const cleanPaths = Array.from(
    new Set(storagePaths.map((p) => p.trim()).filter((p) => p.length > 0)),
  );
  if (cleanPaths.length === 0) {
    return 0;
  }

  let deleted = 0;
  try {
    const bucket = getStorage().bucket();
    if (!bucket.name) {
      return 0;
    }
    for (const objectPath of cleanPaths) {
      try {
        await bucket.file(objectPath).delete({ignoreNotFound: true});
        deleted++;
      } catch {
        // Storage cleanup failures should not block Firestore cleanup.
      }
    }
  } catch {
    return 0;
  }
  return deleted;
}

/**
 * Deletes all user-owned Firestore data, subcollections, and dangling refs
 * while safely updating surviving participants' shared records.
 * @param {string} callerUid Authenticated user UID.
 * @return {Promise<AccountDeletionSummary>} Deletion counts summary.
 */
export async function processDeleteUserAccount(
  callerUid: string,
): Promise<AccountDeletionSummary> {
  const uid = callerUid.trim();
  if (!uid) {
    throw new WorkflowError(401, "Authentication is required.");
  }

  const summary: AccountDeletionSummary = {
    deletedItems: 0,
    deletedMatches: 0,
    deletedClaims: 0,
    lockedConversations: 0,
    deletedConversations: 0,
    deletedAbuseReports: 0,
    deletedSubcollectionDocs: 0,
    deletedStoragePaths: 0,
  };

  const storagePathsToDelete: string[] = [];

  // 1. Identify user's owned items before claim restoration.
  const ownedItemsSnap = await db
    .collection("items")
    .where("ownerId", "==", uid)
    .get();
  const ownedItemIds = new Set(ownedItemsSnap.docs.map((d) => d.id));

  // 2. Restore surviving participants' items before deleting claims.
  const [claimantClaims, finderClaims] = await Promise.all([
    db.collection("claims").where("claimantId", "==", uid).get(),
    db.collection("claims").where("finderId", "==", uid).get(),
  ]);

  const seenClaims = new Set<string>();
  for (const claimDoc of [...claimantClaims.docs, ...finderClaims.docs]) {
    if (seenClaims.has(claimDoc.id)) {
      continue;
    }
    seenClaims.add(claimDoc.id);
    const data = claimDoc.data();
    const status = String(data.status ?? "");
    const foundItemId = String(data.foundItemId ?? "");
    const lostItemId =
      typeof data.lostItemId === "string" ? data.lostItemId : "";
    const finderId = String(data.finderId ?? "");
    const claimantId = String(data.claimantId ?? "");

    if (["PENDING", "UNDER_REVIEW", "APPROVED"].includes(status)) {
      if (foundItemId && !ownedItemIds.has(foundItemId)) {
        const foundRef = db.collection("items").doc(foundItemId);
        const foundSnap = await foundRef.get();
        if (foundSnap.exists && foundSnap.get("status") === "CLAIM_PENDING") {
          await foundRef.update({
            status: "ACTIVE",
            updatedAt: FieldValue.serverTimestamp(),
          });
          await recordRecoveryEvent(
            foundItemId,
            "CLAIM_CANCELLED",
            `acct_del_${claimDoc.id}`,
            "Claim Closed",
            "Claimant account deleted; item returned to active listings.",
            "SYSTEM",
          );
          if (finderId && finderId !== uid) {
            await dispatchUserNotification({
              recipientUid: finderId,
              type: "CLAIM",
              dedupKey: `acct_del_claim_${claimDoc.id}`,
              title: "Verification Claim Closed",
              body: "A claimant deleted their account; item returned.",
              deepLinkRoute: `item_detail/${foundItemId}`,
              targetId: foundItemId,
            });
          }
        }
      }

      if (lostItemId && !ownedItemIds.has(lostItemId)) {
        const lostRef = db.collection("items").doc(lostItemId);
        const lostSnap = await lostRef.get();
        if (lostSnap.exists && lostSnap.get("status") === "CLAIM_PENDING") {
          await lostRef.update({
            status: "ACTIVE",
            updatedAt: FieldValue.serverTimestamp(),
          });
          await recordRecoveryEvent(
            lostItemId,
            "CLAIM_CANCELLED",
            `acct_del_${claimDoc.id}`,
            "Matched Report Removed",
            "Matched found report was deleted; report returned to active.",
            "SYSTEM",
          );
          if (claimantId && claimantId !== uid) {
            await dispatchUserNotification({
              recipientUid: claimantId,
              type: "CLAIM",
              dedupKey: `acct_del_found_${claimDoc.id}`,
              title: "Matched Report Removed",
              body: "A matched report was deleted by its owner.",
              deepLinkRoute: `item_detail/${lostItemId}`,
              targetId: lostItemId,
            });
          }
        }
      }
    }

    await claimDoc.ref.delete();
    summary.deletedClaims++;
  }

  // 3. Delete owned items, embeddings, matches, and residual claims.
  for (const itemDoc of ownedItemsSnap.docs) {
    const itemId = itemDoc.id;
    const itemData = itemDoc.data();
    const images = Array.isArray(itemData.images) ? itemData.images : [];
    for (const img of images) {
      if (img && typeof img.storagePath === "string") {
        storagePathsToDelete.push(img.storagePath);
      }
    }

    await db.collection("itemEmbeddings").doc(itemId).delete();

    const [lostMatches, foundMatches] = await Promise.all([
      db.collection("matches").where("lostItemId", "==", itemId).get(),
      db.collection("matches").where("foundItemId", "==", itemId).get(),
    ]);
    for (const matchDoc of [...lostMatches.docs, ...foundMatches.docs]) {
      await matchDoc.ref.delete();
      summary.deletedMatches++;
    }

    await cleanupRecoveryAndClaimsForDeletedItem(itemId);
    await itemDoc.ref.delete();
    summary.deletedItems++;
  }

  // 3. Remove any residual matches mentioning this user.
  const residualMatches = await db
    .collection("matches")
    .where("participantIds", "array-contains", uid)
    .get();
  for (const matchDoc of residualMatches.docs) {
    await matchDoc.ref.delete();
    summary.deletedMatches++;
  }

  // 4. Remove user from conversations or delete single-participant threads.
  const convSnap = await db
    .collection("conversations")
    .where("participantIds", "array-contains", uid)
    .get();
  for (const convDoc of convSnap.docs) {
    const participants = Array.isArray(convDoc.get("participantIds")) ?
      (convDoc.get("participantIds") as string[]) :
      [];
    const remaining = participants.filter((p) => p !== uid);
    if (remaining.length === 0) {
      summary.deletedSubcollectionDocs += await deleteCollectionDocs(
        convDoc.ref.collection("messages"),
      );
      await convDoc.ref.delete();
      summary.deletedConversations++;
    } else {
      await convDoc.ref.update({
        participantIds: remaining,
        isReadOnly: true,
        deletedParticipantIds: FieldValue.arrayUnion(uid),
        updatedAt: FieldValue.serverTimestamp(),
      });
      summary.lockedConversations++;
    }
  }

  // 5. Remove abuse reports authored by this user.
  const abuseSnap = await db
    .collection("abuseReports")
    .where("reporterId", "==", uid)
    .get();
  for (const reportDoc of abuseSnap.docs) {
    await reportDoc.ref.delete();
    summary.deletedAbuseReports++;
  }

  // 6. Delete user subcollections and profile document.
  const userRef = db.collection("users").doc(uid);
  const userSnap = await userRef.get();
  if (userSnap.exists) {
    const profileStoragePath = userSnap.get("profileImagePath");
    if (typeof profileStoragePath === "string" && profileStoragePath.trim()) {
      storagePathsToDelete.push(profileStoragePath);
    }
  }

  const subcollections = ["fcmTokens", "preferences", "notifications"];
  for (const sub of subcollections) {
    summary.deletedSubcollectionDocs += await deleteCollectionDocs(
      userRef.collection(sub),
    );
  }
  await userRef.delete();

  // 7. Best-effort Storage deletion for any collected paths.
  summary.deletedStoragePaths =
    await deleteStoragePathsBestEffort(storagePathsToDelete);

  return summary;
}
