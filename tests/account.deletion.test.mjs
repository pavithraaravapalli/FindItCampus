import assert from "node:assert/strict";
import {readFileSync} from "node:fs";
import {initializeTestEnvironment} from "@firebase/rules-unit-testing";
import {
  collection,
  doc,
  getDoc,
  getDocs,
  setDoc,
  Timestamp,
} from "firebase/firestore";
import {after, before, beforeEach, describe, it} from "mocha";

const PROJECT_ID = "findit-campus-f5785";
const rules = readFileSync("firebase/firestore.rules", "utf8");

let testEnv;
let functionsModule;

function buildItem(overrides = {}) {
  const itemId = overrides.itemId ?? "item-del";
  return {
    itemId,
    ownerId: "studentA",
    title: "Backpack",
    description: "Black backpack",
    category: "BAGS",
    type: "LOST",
    images: [],
    campusLocationId: "loc_1",
    locationName: "Block 34",
    locationArea: "Academic",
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

describe("Complete Account Deletion Workflow", function () {
  this.timeout(20000);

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

  it("rejects empty UID during server account deletion", async function () {
    await assert.rejects(
      () => functionsModule.processDeleteUserAccount(""),
      (err) => err.statusCode === 401,
    );
  });

  it("removes user subcollections, owned reports, embeddings, claims, matches, and safely updates shared records", async function () {
    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      const db = ctx.firestore();

      // User profile + subcollections (fcmTokens, preferences, notifications)
      await setDoc(doc(db, "users/studentA"), {
        uid: "studentA",
        fullName: "Student A",
        email: "a@lpu.in",
        profileImageUrl: "https://example.com/a.jpg",
        profileImagePath: "profile_images/studentA/avatar.jpg",
      });
      await setDoc(doc(db, "users/studentA/fcmTokens/tok1"), {
        token: "fcm-tok-1",
        platform: "android",
      });
      await setDoc(doc(db, "users/studentA/preferences/notifications"), {
        matchesEnabled: true,
        chatEnabled: true,
        claimsEnabled: true,
        statusEnabled: true,
      });
      await setDoc(doc(db, "users/studentA/notifications/n1"), {
        title: "Match",
        read: false,
      });

      // Owned FOUND item + surviving claimant B's LOST item in CLAIM_PENDING
      await setDoc(
        doc(db, "items/found-a1"),
        buildItem({
          itemId: "found-a1",
          ownerId: "studentA",
          type: "FOUND",
          status: "CLAIM_PENDING",
        }),
      );
      await setDoc(doc(db, "items/found-a1/recoveryEvents/evt1"), {
        eventType: "REPORT_PUBLISHED",
      });
      await setDoc(doc(db, "itemEmbeddings/found-a1"), {
        itemId: "found-a1",
        values: [0.1, 0.2],
      });
      await setDoc(
        doc(db, "items/lost-b1"),
        buildItem({
          itemId: "lost-b1",
          ownerId: "studentB",
          type: "LOST",
          status: "CLAIM_PENDING",
        }),
      );
      await setDoc(doc(db, "claims/claim-on-a1"), {
        claimId: "claim-on-a1",
        foundItemId: "found-a1",
        lostItemId: "lost-b1",
        finderId: "studentA",
        claimantId: "studentB",
        participantIds: ["studentA", "studentB"],
        status: "PENDING",
      });

      // Owned LOST item linked to claim on studentB's FOUND item
      await setDoc(
        doc(db, "items/lost-a2"),
        buildItem({
          itemId: "lost-a2",
          ownerId: "studentA",
          type: "LOST",
          status: "CLAIM_PENDING",
        }),
      );
      await setDoc(
        doc(db, "items/found-b2"),
        buildItem({
          itemId: "found-b2",
          ownerId: "studentB",
          type: "FOUND",
          status: "CLAIM_PENDING",
        }),
      );
      await setDoc(doc(db, "claims/claim-on-b2"), {
        claimId: "claim-on-b2",
        foundItemId: "found-b2",
        lostItemId: "lost-a2",
        finderId: "studentB",
        claimantId: "studentA",
        participantIds: ["studentA", "studentB"],
        status: "UNDER_REVIEW",
      });

      // Matches
      await setDoc(doc(db, "matches/m1"), {
        lostItemId: "lost-b1",
        foundItemId: "found-a1",
        participantIds: ["studentA", "studentB"],
        status: "SUGGESTED",
      });

      // Shared conversation & solo conversation with messages
      await setDoc(doc(db, "conversations/conv-shared"), {
        conversationId: "conv-shared",
        participantIds: ["studentA", "studentB"],
        isReadOnly: false,
      });
      await setDoc(doc(db, "conversations/conv-shared/messages/msg1"), {
        messageId: "msg1",
        senderId: "studentA",
        text: "Hello",
      });
      await setDoc(doc(db, "conversations/conv-solo"), {
        conversationId: "conv-solo",
        participantIds: ["studentA"],
        isReadOnly: false,
      });
      await setDoc(doc(db, "conversations/conv-solo/messages/msg2"), {
        messageId: "msg2",
        senderId: "studentA",
        text: "Note",
      });

      // Abuse report filed by studentA
      await setDoc(doc(db, "abuseReports/studentA_ITEM_found-b2"), {
        reportId: "studentA_ITEM_found-b2",
        reporterId: "studentA",
        targetType: "ITEM",
        targetId: "found-b2",
        status: "OPEN",
      });
    });

    const summary = await functionsModule.processDeleteUserAccount("studentA");
    assert.equal(summary.deletedItems, 2);
    assert.equal(summary.lockedConversations, 1);
    assert.equal(summary.deletedConversations, 1);
    assert.equal(summary.deletedAbuseReports, 1);

    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      const db = ctx.firestore();
      assert.equal((await getDoc(doc(db, "users/studentA"))).exists(), false);
      assert.equal((await getDocs(collection(db, "users/studentA/fcmTokens"))).size, 0);
      assert.equal((await getDocs(collection(db, "users/studentA/preferences"))).size, 0);
      assert.equal((await getDocs(collection(db, "users/studentA/notifications"))).size, 0);

      assert.equal((await getDoc(doc(db, "items/found-a1"))).exists(), false);
      assert.equal((await getDoc(doc(db, "items/lost-a2"))).exists(), false);
      assert.equal((await getDoc(doc(db, "itemEmbeddings/found-a1"))).exists(), false);
      assert.equal((await getDocs(collection(db, "items/found-a1/recoveryEvents"))).size, 0);

      assert.equal((await getDoc(doc(db, "claims/claim-on-a1"))).exists(), false);
      assert.equal((await getDoc(doc(db, "claims/claim-on-b2"))).exists(), false);
      assert.equal((await getDoc(doc(db, "matches/m1"))).exists(), false);

      // Surviving user items returned to ACTIVE
      assert.equal((await getDoc(doc(db, "items/lost-b1"))).data().status, "ACTIVE");
      assert.equal((await getDoc(doc(db, "items/found-b2"))).data().status, "ACTIVE");

      // Solo conversation removed; shared conversation locked & studentA removed from participantIds
      assert.equal((await getDoc(doc(db, "conversations/conv-solo"))).exists(), false);
      assert.equal((await getDocs(collection(db, "conversations/conv-solo/messages"))).size, 0);
      const sharedConv = (await getDoc(doc(db, "conversations/conv-shared"))).data();
      assert.deepEqual(sharedConv.participantIds, ["studentB"]);
      assert.equal(sharedConv.isReadOnly, true);
      assert.deepEqual(sharedConv.deletedParticipantIds, ["studentA"]);

      assert.equal(
        (await getDoc(doc(db, "abuseReports/studentA_ITEM_found-b2"))).exists(),
        false,
      );
    });
  });
});
