import {getApps, initializeApp} from "firebase-admin/app";
import {FieldValue, getFirestore} from "firebase-admin/firestore";
import {
  dispatchUserNotification,
  lockConversationsForResolvedItem,
} from "./chatAndNotificationService";
import {recordRecoveryEvent} from "./recoveryService";
import {WorkflowError} from "./workflowUtils";

if (getApps().length === 0) {
  initializeApp();
}

const db = getFirestore();

export type AbuseTargetType = "ITEM" | "CHAT" | "CLAIM";
export type ModerationAction = "DISMISS" | "HIDE_ITEM" | "RESTRICT_CHAT";

export interface ModerateAbuseInput {
  reportId: string;
  action: ModerationAction;
  moderatorNote?: string | null;
}

/**
 * Generates deterministic abuse report ID to stop duplicate submissions.
 * @param {string} reporterId Authenticated reporter UID.
 * @param {AbuseTargetType} targetType Target entity kind.
 * @param {string} targetId Target document ID.
 * @return {string} Deterministic report ID.
 */
export function createAbuseReportId(
  reporterId: string,
  targetType: AbuseTargetType,
  targetId: string,
): string {
  return `${reporterId.trim()}_${targetType}_${targetId.trim()}`;
}

/**
 * Processes an admin moderation decision using verified custom claims.
 * @param {string} adminUid Admin Firebase UID.
 * @param {boolean} isAdmin True only when decoded ID token has admin claim.
 * @param {ModerateAbuseInput} input Moderation action payload.
 * @return {Promise<string>} Resulting abuse report status.
 */
export async function processModerateAbuseReport(
  adminUid: string,
  isAdmin: boolean,
  input: ModerateAbuseInput,
): Promise<string> {
  if (!adminUid.trim()) {
    throw new WorkflowError(401, "Authentication is required.");
  }
  if (!isAdmin) {
    throw new WorkflowError(403, "Admin custom claim is required.");
  }

  const reportId = String(input.reportId ?? "").trim();
  const action = input.action;
  const moderatorNote = input.moderatorNote?.trim() || null;

  if (!reportId) {
    throw new WorkflowError(400, "reportId is required.");
  }
  if (!["DISMISS", "HIDE_ITEM", "RESTRICT_CHAT"].includes(action)) {
    throw new WorkflowError(400, "Unsupported moderation action.");
  }

  const reportRef = db.collection("abuseReports").doc(reportId);
  const reportSnap = await reportRef.get();
  if (!reportSnap.exists) {
    throw new WorkflowError(404, "Abuse report not found.");
  }

  const reportData = reportSnap.data() ?? {};
  const targetType = String(reportData.targetType ?? "");
  const targetId = String(reportData.targetId ?? "");
  const reporterId = String(reportData.reporterId ?? "");
  const nextStatus = action === "DISMISS" ? "DISMISSED" : "RESOLVED";

  if (action === "HIDE_ITEM" && targetType === "ITEM" && targetId) {
    const itemRef = db.collection("items").doc(targetId);
    const itemSnap = await itemRef.get();
    if (itemSnap.exists) {
      await itemRef.update({
        status: "ARCHIVED",
        updatedAt: FieldValue.serverTimestamp(),
      });
    }
    const [lostMatches, foundMatches] = await Promise.all([
      db.collection("matches").where("lostItemId", "==", targetId).get(),
      db.collection("matches").where("foundItemId", "==", targetId).get(),
    ]);
    for (const matchDoc of [...lostMatches.docs, ...foundMatches.docs]) {
      if (matchDoc.get("status") === "SUGGESTED") {
        await matchDoc.ref.update({
          status: "INVALIDATED",
          invalidationReason: "MODERATED",
          updatedAt: FieldValue.serverTimestamp(),
        });
      }
    }
    await recordRecoveryEvent(
      targetId,
      "ITEM_ARCHIVED",
      `${targetId}_ARCHIVED`,
      "Report Archived",
      "Report hidden following safety review.",
      "SYSTEM",
    );
    await lockConversationsForResolvedItem(targetId);
  }

  if (action === "RESTRICT_CHAT" && targetType === "CHAT" && targetId) {
    const convRef = db.collection("conversations").doc(targetId);
    const convSnap = await convRef.get();
    if (convSnap.exists) {
      await convRef.update({
        isReadOnly: true,
        updatedAt: FieldValue.serverTimestamp(),
      });
    }
  }

  await reportRef.update({
    status: nextStatus,
    actionTaken: action,
    moderatorNote,
    moderatedBy: adminUid,
    updatedAt: FieldValue.serverTimestamp(),
  });

  if (reporterId) {
    await dispatchUserNotification({
      recipientUid: reporterId,
      type: "MODERATION",
      dedupKey: `mod_${reportId}_${action}`,
      title: "Safety Report Reviewed",
      body: action === "DISMISS" ?
        "Moderators reviewed your report and dismissed the flag." :
        "Moderators reviewed your report and took protective action.",
      deepLinkRoute: "notifications",
      targetId: reportId,
    });
  }

  return nextStatus;
}
