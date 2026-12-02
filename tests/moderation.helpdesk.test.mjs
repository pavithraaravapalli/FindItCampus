import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import {
  assertFails,
  assertSucceeds,
  initializeTestEnvironment,
} from "@firebase/rules-unit-testing";
import {
  collection,
  doc,
  getDoc,
  getDocs,
  serverTimestamp,
  setDoc,
  Timestamp,
  updateDoc,
} from "firebase/firestore";
import { after, before, beforeEach, describe, it } from "mocha";

const PROJECT_ID = "findit-campus-f5785";
const rules = readFileSync("firebase/firestore.rules", "utf8");

let testEnv;
let functionsModule;

function buildItem(overrides = {}) {
  const itemId = overrides.itemId ?? "item-mod-1";
  return {
    itemId,
    ownerId: "offender1",
    title: "Suspicious Listing",
    description: "Send fee to claim",
    category: "OTHER",
    type: "FOUND",
    images: [],
    campusLocationId: "loc_main_gate",
    locationName: "Main Gate",
    locationArea: "Gate",
    latitude: null,
    longitude: null,
    reportedDate: Date.now(),
    status: "ACTIVE",
    schemaVersion: 1,
    aiAttributes: null,
    createdAt: Timestamp.now(),
    updatedAt: Timestamp.now(),
    ...overrides,
  };
}

describe("Abuse Reporting, Admin Moderation, and Help Desk", function () {
  this.timeout(15000);

  before(async function () {
    process.env.FIRESTORE_EMULATOR_HOST = "127.0.0.1:8080";
    process.env.GCLOUD_PROJECT = PROJECT_ID;
    process.env.GOOGLE_CLOUD_PROJECT = PROJECT_ID;
    process.env.FINDIT_USE_MOCK_EMBEDDINGS = "true";

    testEnv = await initializeTestEnvironment({
      projectId: PROJECT_ID,
      firestore: {
        host: "127.0.0.1",
        port: 8080,
        rules,
      },
    });

    functionsModule = await import("../functions/lib/index.js");
  });

  beforeEach(async function () {
    await testEnv.clearFirestore();
  });

  after(async function () {
    await testEnv.cleanup();
  });

  it("enforces deterministic abuse reports, admin custom-claim moderation, and HIDE_ITEM", async function () {
    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      await setDoc(doc(ctx.firestore(), "items", "item-bad"), buildItem({ itemId: "item-bad" }));
      await setDoc(doc(ctx.firestore(), "conversations", "conv-bad"), {
        conversationId: "conv-bad",
        foundItemId: "item-bad",
        participantIds: ["offender1", "studentA"],
        isReadOnly: false,
        blockedBy: [],
      });
    });

    const studentA = testEnv.authenticatedContext("studentA").firestore();
    const studentB = testEnv.authenticatedContext("studentB").firestore();
    const adminUser = testEnv.authenticatedContext("admin1", { admin: true }).firestore();

    const reportId = functionsModule.createAbuseReportId("studentA", "ITEM", "item-bad");
    await assertSucceeds(
      setDoc(doc(studentA, "abuseReports", reportId), {
        reportId,
        reporterId: "studentA",
        targetType: "ITEM",
        targetId: "item-bad",
        reason: "SCAM_OR_PHISHING",
        details: "Asks for external payment",
        status: "OPEN",
        createdAt: serverTimestamp(),
        updatedAt: serverTimestamp(),
      }),
    );

    // Other non-admin students cannot read or forge updates on studentA's report
    await assertFails(getDoc(doc(studentB, "abuseReports", reportId)));
    await assertFails(updateDoc(doc(studentB, "abuseReports", reportId), { status: "RESOLVED" }));

    // Duplicate deterministic report ID fails client-side re-create/overwrite
    await assertFails(
      setDoc(doc(studentA, "abuseReports", reportId), {
        reportId,
        reporterId: "studentA",
        targetType: "ITEM",
        targetId: "item-bad",
        reason: "SPAM",
        details: "Duplicate overwrite",
        status: "OPEN",
        createdAt: serverTimestamp(),
        updatedAt: serverTimestamp(),
      }),
    );

    // Admin with admin custom claim can read queue
    await assertSucceeds(getDoc(doc(adminUser, "abuseReports", reportId)));

    // Non-admin caller blocked from Cloud Function moderation logic
    await assert.rejects(
      () =>
        functionsModule.processModerateAbuseReport("studentB", false, {
          reportId,
          action: "HIDE_ITEM",
        }),
      (err) => err.statusCode === 403,
    );

    // Verified admin hides reported item and notifies reporter
    const resultingStatus = await functionsModule.processModerateAbuseReport("admin1", true, {
      reportId,
      action: "HIDE_ITEM",
      moderatorNote: "Verified policy violation.",
    });
    assert.equal(resultingStatus, "RESOLVED");

    const itemAfter = await getDoc(doc(studentA, "items", "item-bad"));
    assert.equal(itemAfter.data().status, "ARCHIVED");

    const convAfter = await getDoc(doc(studentA, "conversations", "conv-bad"));
    assert.equal(convAfter.data().isReadOnly, true);

    const eventsAfter = await getDocs(collection(studentA, "items", "item-bad", "recoveryEvents"));
    assert.equal(eventsAfter.docs.some((d) => d.data().eventType === "ITEM_ARCHIVED"), true);

    const reporterAlerts = await getDocs(collection(studentA, "users", "studentA", "notifications"));
    assert.equal(reporterAlerts.size, 1);
    assert.equal(reporterAlerts.docs[0].data().type, "MODERATION");
  });

  it("locks conversations when an item is deleted via processItemDeleted", async function () {
    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      await setDoc(doc(ctx.firestore(), "conversations", "conv-del-1"), {
        conversationId: "conv-del-1",
        foundItemId: "item-del-1",
        participantIds: ["studentA", "studentB"],
        isReadOnly: false,
        blockedBy: [],
      });
    });

    await functionsModule.processItemDeleted("item-del-1");

    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      const convSnap = await getDoc(doc(ctx.firestore(), "conversations", "conv-del-1"));
      assert.equal(convSnap.data().isReadOnly, true);
    });
  });

  it("allows authenticated read of campusHelpDesk/config and denies client writes", async function () {
    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      await setDoc(doc(ctx.firestore(), "campusHelpDesk", "config"), {
        officeName: "Not configured yet",
        officeLocation: "Not configured yet",
        officeHours: "Not configured yet",
        supportEmail: "Not configured yet",
      });
    });

    const student = testEnv.authenticatedContext("studentA").firestore();
    const anon = testEnv.unauthenticatedContext().firestore();

    await assertFails(getDoc(doc(anon, "campusHelpDesk", "config")));
    const configSnap = await assertSucceeds(getDoc(doc(student, "campusHelpDesk", "config")));
    assert.equal(configSnap.data().officeName, "Not configured yet");

    await assertFails(
      setDoc(doc(student, "campusHelpDesk", "config"), {
        officeName: "Fake Office",
      }),
    );
  });

  it("restricts updateHelpDeskConfig to admins and validates all configuration fields", async function () {
    const validInput = {
      officeName: "Central Lost & Found Desk",
      officeLocation: "Student Services Desk, Ground Floor",
      officeHours: "Mon-Fri 09:00-17:00",
      supportEmail: "helpdesk@campus.edu.example",
      supportPhone: "+91 1824 5550100",
    };

    await assert.rejects(
      () => functionsModule.processUpdateHelpDeskConfig("", true, validInput),
      (err) => err.statusCode === 401,
    );

    await assert.rejects(
      () => functionsModule.processUpdateHelpDeskConfig("studentA", false, validInput),
      (err) => err.statusCode === 403,
    );

    await assert.rejects(
      () =>
        functionsModule.processUpdateHelpDeskConfig("admin1", true, {
          ...validInput,
          officeName: "Not configured yet",
        }),
      (err) => err.statusCode === 400,
    );
    await assert.rejects(
      () =>
        functionsModule.processUpdateHelpDeskConfig("admin1", true, {
          ...validInput,
          supportEmail: "not-an-email",
        }),
      (err) => err.statusCode === 400,
    );
    await assert.rejects(
      () =>
        functionsModule.processUpdateHelpDeskConfig("admin1", true, {
          ...validInput,
          supportPhone: "123",
        }),
      (err) => err.statusCode === 400,
    );

    const saved = await functionsModule.processUpdateHelpDeskConfig(
      "admin1",
      true,
      validInput,
    );
    assert.equal(saved.officeName, "Central Lost & Found Desk");

    const studentA = testEnv.authenticatedContext("studentA").firestore();
    const docSnap = await assertSucceeds(getDoc(doc(studentA, "campusHelpDesk", "config")));
    assert.equal(docSnap.data().supportEmail, "helpdesk@campus.edu.example");
    assert.equal(docSnap.data().updatedBy, "admin1");
  });
});
