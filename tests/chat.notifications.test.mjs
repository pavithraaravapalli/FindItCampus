import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import {
  assertFails,
  assertSucceeds,
  initializeTestEnvironment,
} from "@firebase/rules-unit-testing";
import {
  collection,
  deleteDoc,
  doc,
  getDoc,
  getDocs,
  orderBy,
  query,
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
  const itemId = overrides.itemId ?? "item-default";
  return {
    itemId,
    ownerId: "finderB",
    title: "Black Headphones",
    description: "Found in Block 34 lobby",
    category: "ELECTRONICS",
    type: "FOUND",
    images: [],
    campusLocationId: "loc_block34",
    locationName: "Academic Block 34",
    locationArea: "Block 34",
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

async function seedItem(item) {
  await testEnv.withSecurityRulesDisabled(async (context) => {
    await setDoc(doc(context.firestore(), "items", item.itemId), item);
  });
}

describe("In-App Chat and Smart Notifications", function () {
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

  it("enforces participant chat security, block state, and read-only lock", async function () {
    await seedItem(buildItem({ itemId: "lost-1", ownerId: "userA", type: "LOST", title: "Lost Sony WH1000" }));
    await seedItem(buildItem({ itemId: "found-1", ownerId: "userB", type: "FOUND", title: "Found Headphones" }));

    const conv = await functionsModule.processEnsureConversation("userA", {
      lostItemId: "lost-1",
      foundItemId: "found-1",
    });
    const convId = String(conv.conversationId);
    assert.equal(convId, "lost-1__found-1");

    // Non-participant cannot create conversation or read messages
    await assert.rejects(
      () =>
        functionsModule.processEnsureConversation("intruderC", {
          lostItemId: "lost-1",
          foundItemId: "found-1",
        }),
      (err) => err.statusCode === 403,
    );

    const userA = testEnv.authenticatedContext("userA").firestore();
    const userB = testEnv.authenticatedContext("userB").firestore();
    const outsider = testEnv.authenticatedContext("intruderC").firestore();

    await assertFails(getDoc(doc(outsider, "conversations", convId)));
    await assertSucceeds(getDoc(doc(userA, "conversations", convId)));

    // Spoofed senderId is denied
    await assertFails(
      setDoc(doc(userA, "conversations", convId, "messages", "m_spoof"), {
        messageId: "m_spoof",
        senderId: "userB",
        text: "Spoof attempt",
        sentAt: serverTimestamp(),
      }),
    );

    // Valid participant send succeeds
    await assertSucceeds(
      setDoc(doc(userA, "conversations", convId, "messages", "m_1"), {
        messageId: "m_1",
        senderId: "userA",
        text: "Hi! Does it have a small scratch on the left hinge?",
        sentAt: serverTimestamp(),
      }),
    );

    // Process message trigger metadata & chat notification
    await functionsModule.processChatMessageCreated(convId, "m_1", {
      senderId: "userA",
      text: "Hi! Does it have a small scratch on the left hinge?",
    });

    // Recipient reads message and updates own read receipt
    const msgs = await assertSucceeds(
      getDocs(query(collection(userB, "conversations", convId, "messages"), orderBy("sentAt", "asc"))),
    );
    assert.equal(msgs.size, 1);

    await assertSucceeds(
      updateDoc(doc(userB, "conversations", convId), {
        "lastReadAt.userB": serverTimestamp(),
      }),
    );

    // Cannot spoof other participant's read receipt
    await assertFails(
      updateDoc(doc(userB, "conversations", convId), {
        "lastReadAt.userA": serverTimestamp(),
      }),
    );

    // Messages cannot be edited or deleted
    await assertFails(
      updateDoc(doc(userA, "conversations", convId, "messages", "m_1"), {
        text: "Edited",
      }),
    );
    await assertFails(deleteDoc(doc(userA, "conversations", convId, "messages", "m_1")));

    // Blocking stops new messages until unblocked
    await functionsModule.processToggleConversationBlock("userB", convId, true);
    await assertFails(
      setDoc(doc(userA, "conversations", convId, "messages", "m_blocked"), {
        messageId: "m_blocked",
        senderId: "userA",
        text: "Can you reply?",
        sentAt: serverTimestamp(),
      }),
    );

    await functionsModule.processToggleConversationBlock("userB", convId, false);
    await assertSucceeds(
      setDoc(doc(userA, "conversations", convId, "messages", "m_2"), {
        messageId: "m_2",
        senderId: "userA",
        text: "Thanks for unblocking!",
        sentAt: serverTimestamp(),
      }),
    );

    // Item resolution locks conversation read-only
    await functionsModule.lockConversationsForResolvedItem("found-1");
    await assertFails(
      setDoc(doc(userB, "conversations", convId, "messages", "m_after_recovery"), {
        messageId: "m_after_recovery",
        senderId: "userB",
        text: "Post recovery ping",
        sentAt: serverTimestamp(),
      }),
    );
  });

  it("deduplicates notifications, respects user preferences, and restricts inbox writes", async function () {
    const userA = testEnv.authenticatedContext("userA").firestore();
    const userB = testEnv.authenticatedContext("userB").firestore();

    // User A can save own FCM token and notification preferences
    await assertSucceeds(
      setDoc(doc(userA, "users", "userA", "fcmTokens", "tok_1"), {
        token: "sample-fcm-token-123",
        platform: "android",
        updatedAt: serverTimestamp(),
      }),
    );

    // Cross-user token/preference writes are denied
    await assertFails(
      setDoc(doc(userB, "users", "userA", "preferences", "notifications"), {
        matchesEnabled: false,
        chatEnabled: false,
        claimsEnabled: false,
        statusEnabled: false,
        updatedAt: serverTimestamp(),
      }),
    );

    // User A disables CHAT notifications, keeps CLAIM enabled
    await assertSucceeds(
      setDoc(doc(userA, "users", "userA", "preferences", "notifications"), {
        matchesEnabled: true,
        chatEnabled: false,
        claimsEnabled: true,
        statusEnabled: true,
        updatedAt: serverTimestamp(),
      }),
    );

    // Opted-out category is skipped
    const chatSent = await functionsModule.dispatchUserNotification({
      recipientUid: "userA",
      type: "CHAT",
      dedupKey: "msg_skip",
      title: "New message",
      body: "Hello",
      deepLinkRoute: "chat/c1",
      targetId: "c1",
    });
    assert.equal(chatSent, false);

    // Enabled category inserts once and ignores retry duplicate
    const first = await functionsModule.dispatchUserNotification({
      recipientUid: "userA",
      type: "CLAIM",
      dedupKey: "claim_evt_1",
      title: "Claim Approved",
      body: "Ready for handover",
      deepLinkRoute: "claim_detail/claim_1",
      targetId: "claim_1",
    });
    const duplicate = await functionsModule.dispatchUserNotification({
      recipientUid: "userA",
      type: "CLAIM",
      dedupKey: "claim_evt_1",
      title: "Claim Approved",
      body: "Ready for handover",
      deepLinkRoute: "claim_detail/claim_1",
      targetId: "claim_1",
    });
    assert.equal(first, true);
    assert.equal(duplicate, false);

    // Client cannot create notifications directly
    await assertFails(
      setDoc(doc(userA, "users", "userA", "notifications", "forged_n"), {
        notificationId: "forged_n",
        userId: "userA",
        type: "CLAIM",
        title: "Forged",
        body: "Forged",
        deepLinkRoute: "matches",
        targetId: "m1",
        read: false,
        createdAt: serverTimestamp(),
      }),
    );

    // Owner can read and mark notifications read
    const inbox = await assertSucceeds(
      getDocs(collection(userA, "users", "userA", "notifications")),
    );
    assert.equal(inbox.size, 1);
    const notifDoc = inbox.docs[0];
    assert.equal(notifDoc.data().read, false);

    await assertSucceeds(
      updateDoc(doc(userA, "users", "userA", "notifications", notifDoc.id), {
        read: true,
        readAt: serverTimestamp(),
      }),
    );
  });
});
