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
  orderBy,
  query,
  serverTimestamp,
  setDoc,
  Timestamp,
  where,
} from "firebase/firestore";
import { after, before, beforeEach, describe, it } from "mocha";

const PROJECT_ID = "findit-campus-f5785";
const rules = readFileSync("firebase/firestore.rules", "utf8");

let testEnv;
let functionsModule;

function buildItem(overrides = {}) {
  const itemId = overrides.itemId ?? "e2e-item";
  return {
    itemId,
    ownerId: "studentA",
    title: "Silver MacBook Air M2",
    description: "Left in Block 34 Room 201 with LPU robotics sticker",
    category: "ELECTRONICS",
    type: "LOST",
    images: [],
    campusLocationId: "loc_academic",
    locationName: "Academic Blocks (Block 25 to 38)",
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

describe("End-to-End Two-Account Recovery Workflow & Security Audit", function () {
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

  it("completes 12-step two-student recovery workflow with security and rate-limit enforcement", async function () {
    const dbA = testEnv.authenticatedContext("studentA").firestore();
    const dbB = testEnv.authenticatedContext("studentB").firestore();
    const dbOutsider = testEnv.authenticatedContext("studentC").firestore();

    // 1. Account A creates LOST report
    const lostItem = buildItem({
      itemId: "lost-e2e-1",
      ownerId: "studentA",
      type: "LOST",
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    });
    await assertSucceeds(setDoc(doc(dbA, "items", "lost-e2e-1"), lostItem));
    await functionsModule.processItemCreated("lost-e2e-1", {
      ...lostItem,
      createdAt: undefined,
      updatedAt: undefined,
    });

    // 2. Account B creates FOUND report
    const foundItem = buildItem({
      itemId: "found-e2e-1",
      ownerId: "studentB",
      type: "FOUND",
      title: "Silver MacBook Air M2 Found",
      description: "Found in Block 34 Room 201 with robotics sticker",
      createdAt: serverTimestamp(),
      updatedAt: serverTimestamp(),
    });
    await assertSucceeds(setDoc(doc(dbB, "items", "found-e2e-1"), foundItem));

    // 3. AI matching runs and generates match suggestion
    await functionsModule.processItemCreated("found-e2e-1", {
      ...foundItem,
      createdAt: undefined,
      updatedAt: undefined,
    });

    // 4. Both A & B see the match via participantIds; C cannot
    const matchesA = await assertSucceeds(
      getDocs(query(collection(dbA, "matches"), where("participantIds", "array-contains", "studentA"))),
    );
    const matchesB = await assertSucceeds(
      getDocs(query(collection(dbB, "matches"), where("participantIds", "array-contains", "studentB"))),
    );
    assert.equal(matchesA.size, 1);
    assert.equal(matchesB.size, 1);
    const matchId = matchesA.docs[0].id;
    await assertFails(getDoc(doc(dbOutsider, "matches", matchId)));

    // Negative check: Student C cannot submit a claim referencing A & B's match
    await assert.rejects(
      () =>
        functionsModule.processSubmitClaim("studentC", {
          foundItemId: "found-e2e-1",
          matchId,
          privateAnswer: "Trying to hijack A/B match",
        }),
      (err) => err.statusCode === 403,
    );

    // 5 & 6. Account A submits claim -> Account B receives CLAIM notification
    const claim = await functionsModule.processSubmitClaim("studentA", {
      foundItemId: "found-e2e-1",
      lostItemId: "lost-e2e-1",
      matchId,
      verificationPrompt: "What sticker is near the trackpad?",
      privateAnswer: "LPU Robotics Club 2025 matte sticker.",
    });
    assert.equal(claim.status, "PENDING");

    const notifsB = await assertSucceeds(
      getDocs(collection(dbB, "users", "studentB", "notifications")),
    );
    assert.ok(notifsB.docs.some((d) => d.data().type === "CLAIM" && d.data().targetId === claim.claimId));

    // 7. Both open conversation and exchange messages
    const conv = await functionsModule.processEnsureConversation("studentA", {
      foundItemId: "found-e2e-1",
      lostItemId: "lost-e2e-1",
      matchId,
      claimId: claim.claimId,
    });
    const convId = String(conv.conversationId);
    await assertSucceeds(
      setDoc(doc(dbA, "conversations", convId, "messages", "msg-1"), {
        messageId: "msg-1",
        senderId: "studentA",
        text: "Can we meet at Central Library front desk at 4 PM?",
        sentAt: serverTimestamp(),
      }),
    );
    await functionsModule.processChatMessageCreated(convId, "msg-1", {
      senderId: "studentA",
      text: "Can we meet at Central Library front desk at 4 PM?",
    });

    // 8. Account B requests additional private verification details (UNDER_REVIEW)
    const reviewStatus = await functionsModule.processReviewClaim("studentB", {
      claimId: claim.claimId,
      action: "UNDER_REVIEW",
      verificationPrompt: "Please share the last 4 characters of serial number.",
      reviewNote: "Waiting for serial confirmation.",
    });
    assert.equal(reviewStatus, "UNDER_REVIEW");

    // 9. Account A cannot approve or complete handover on their own claim
    await assert.rejects(
      () =>
        functionsModule.processReviewClaim("studentA", {
          claimId: claim.claimId,
          action: "APPROVED",
        }),
      (err) => err.statusCode === 403,
    );

    const approvedStatus = await functionsModule.processReviewClaim("studentB", {
      claimId: claim.claimId,
      action: "APPROVED",
      reviewNote: "Serial matched!",
    });
    assert.equal(approvedStatus, "APPROVED");

    // 10. Successful handover marks both reports RECOVERED
    await functionsModule.processCompleteHandover("studentB", {
      claimId: claim.claimId,
    });

    const foundAfter = await getDoc(doc(dbB, "items", "found-e2e-1"));
    const lostAfter = await getDoc(doc(dbA, "items", "lost-e2e-1"));
    assert.equal(foundAfter.data().status, "RECOVERED");
    assert.equal(lostAfter.data().status, "RECOVERED");

    // 11. Recovery timeline contains all authorized events, client forgery rejected
    const timeline = await assertSucceeds(
      getDocs(query(collection(dbA, "items", "found-e2e-1", "recoveryEvents"), orderBy("createdAt", "asc"))),
    );
    const eventTypes = timeline.docs.map((d) => d.data().eventType);
    assert.ok(eventTypes.includes("REPORT_PUBLISHED"));
    assert.ok(eventTypes.includes("AI_MATCH_DETECTED"));
    assert.ok(eventTypes.includes("CLAIM_SUBMITTED"));
    assert.ok(eventTypes.includes("CLAIM_UNDER_REVIEW"));
    assert.ok(eventTypes.includes("CLAIM_APPROVED"));
    assert.ok(eventTypes.includes("HANDOVER_COMPLETED"));

    await assertFails(
      setDoc(doc(dbA, "items", "found-e2e-1", "recoveryEvents", "forged_evt"), {
        eventId: "forged_evt",
        itemId: "found-e2e-1",
        eventType: "HANDOVER_COMPLETED",
        title: "Forged",
        description: "Client forgery",
        actorRole: "OWNER",
        createdAt: serverTimestamp(),
      }),
    );

    // 12. Conversation became read-only after handover recovery
    const convAfter = await getDoc(doc(dbA, "conversations", convId));
    assert.equal(convAfter.data().isReadOnly, true);
    await assertFails(
      setDoc(doc(dbA, "conversations", convId, "messages", "msg-after"), {
        messageId: "msg-after",
        senderId: "studentA",
        text: "Trying after recovery",
        sentAt: serverTimestamp(),
      }),
    );

    // Negative check: duplicate/reopen claim on RECOVERED item rejected
    await assert.rejects(
      () =>
        functionsModule.processSubmitClaim("studentA", {
          foundItemId: "found-e2e-1",
          privateAnswer: "Duplicate attempt",
        }),
      (err) => err.statusCode === 409,
    );

    // Negative check: server-side rate limiting blocks excess bursts with 429
    await functionsModule.enforceRateLimit("spammer1", "submitClaim", 2, 60000);
    await functionsModule.enforceRateLimit("spammer1", "submitClaim", 2, 60000);
    await assert.rejects(
      () => functionsModule.enforceRateLimit("spammer1", "submitClaim", 2, 60000),
      (err) => err.statusCode === 429,
    );
  });
});
