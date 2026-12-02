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
  where,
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
    title: "Black Dell Laptop",
    description: "Found near library turnstile",
    category: "ELECTRONICS",
    type: "FOUND",
    images: [],
    campusLocationId: "loc_library",
    locationName: "Central Library",
    locationArea: "Library",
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

describe("Claims and Recovery Timeline", function () {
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

  after(async function () {
    if (testEnv) {
      await testEnv.cleanup();
    }
  });

  beforeEach(async function () {
    await testEnv.clearFirestore();
  });

  it("allows authorized claim submission, prevents self-claims and conflicting active claims", async function () {
    const foundItem = buildItem({ itemId: "found-c1", ownerId: "finderB", type: "FOUND" });
    const lostItem = buildItem({ itemId: "lost-c1", ownerId: "claimantA", type: "LOST" });
    await seedItem(foundItem);
    await seedItem(lostItem);

    // Self-claim denied
    await assert.rejects(
      functionsModule.processSubmitClaim("finderB", {
        foundItemId: "found-c1",
        privateAnswer: "Sticker on lid",
      }),
      (err) => err.statusCode === 403,
    );

    // Authorized claim succeeds
    const claim = await functionsModule.processSubmitClaim("claimantA", {
      foundItemId: "found-c1",
      lostItemId: "lost-c1",
      privateAnswer: "Has blue LPU sticker and scratch near hinge",
    });

    assert.equal(claim.status, "PENDING");
    assert.equal(claim.finderId, "finderB");

    // Both found & lost items transition to CLAIM_PENDING
    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      const f = await getDoc(doc(ctx.firestore(), "items/found-c1"));
      const l = await getDoc(doc(ctx.firestore(), "items/lost-c1"));
      assert.equal(f.data().status, "CLAIM_PENDING");
      assert.equal(l.data().status, "CLAIM_PENDING");
    });

    // Second conflicting user cannot submit active claim
    await assert.rejects(
      functionsModule.processSubmitClaim("claimantC", {
        foundItemId: "found-c1",
        privateAnswer: "Different serial number",
      }),
      (err) => err.statusCode === 409,
    );
  });

  it("enforces claim review authorization, approval, rejection, handover completion, and invalid transitions", async function () {
    const foundItem = buildItem({ itemId: "found-r1", ownerId: "finderB", type: "FOUND" });
    const lostItem = buildItem({ itemId: "lost-r1", ownerId: "claimantA", type: "LOST" });
    await seedItem(foundItem);
    await seedItem(lostItem);

    const claim = await functionsModule.processSubmitClaim("claimantA", {
      foundItemId: "found-r1",
      lostItemId: "lost-r1",
      privateAnswer: "Serial ending 8821",
    });

    // Non-finder cannot review/approve
    await assert.rejects(
      functionsModule.processReviewClaim("claimantA", {
        claimId: claim.claimId,
        action: "APPROVED",
      }),
      (err) => err.statusCode === 403,
    );

    // Cannot complete handover before APPROVED
    await assert.rejects(
      functionsModule.processCompleteHandover("finderB", { claimId: claim.claimId }),
      (err) => err.statusCode === 409,
    );

    // Finder moves to UNDER_REVIEW then claimant submits follow-up before APPROVED
    const underReview = await functionsModule.processReviewClaim("finderB", {
      claimId: claim.claimId,
      action: "UNDER_REVIEW",
      verificationPrompt: "Provide charger serial or engraved tag",
    });
    assert.equal(underReview, "UNDER_REVIEW");

    // Non-claimant cannot respond to review request
    await assert.rejects(
      functionsModule.processRespondToClaimReview("finderB", {
        claimId: claim.claimId,
        privateAnswer: "Finder trying to spoof response",
      }),
      (err) => err.statusCode === 403,
    );

    // Claimant responds cleanly -> claim returns to PENDING and finder gets notified
    const returnedToPending = await functionsModule.processRespondToClaimReview("claimantA", {
      claimId: claim.claimId,
      privateAnswer: "Tag says LPU-BOT-42 and USB-C adapter has scuff",
    });
    assert.equal(returnedToPending, "PENDING");

    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      const c = await getDoc(doc(ctx.firestore(), "claims", claim.claimId));
      assert.equal(c.data().status, "PENDING");
      assert.equal(c.data().privateAnswer, "Tag says LPU-BOT-42 and USB-C adapter has scuff");
      assert.equal(c.data().responseCount, 1);
      const finderNotifs = await getDocs(collection(ctx.firestore(), "users/finderB/notifications"));
      assert.ok(finderNotifs.docs.some((d) => d.data().title === "Claim Verification Updated"));
    });

    const approved = await functionsModule.processReviewClaim("finderB", {
      claimId: claim.claimId,
      action: "APPROVED",
    });
    assert.equal(approved, "APPROVED");

    // Claimant cannot cancel an APPROVED claim
    await assert.rejects(
      functionsModule.processCancelClaim("claimantA", { claimId: claim.claimId }),
      (err) => err.statusCode === 409,
    );

    // Finder completes handover -> COMPLETED + items RECOVERED
    await functionsModule.processCompleteHandover("finderB", { claimId: claim.claimId });

    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      const db = ctx.firestore();
      const c = await getDoc(doc(db, "claims", claim.claimId));
      const f = await getDoc(doc(db, "items/found-r1"));
      const l = await getDoc(doc(db, "items/lost-r1"));
      assert.equal(c.data().status, "COMPLETED");
      assert.equal(f.data().status, "RECOVERED");
      assert.equal(l.data().status, "RECOVERED");
    });

    // Completed claim cannot be reopened or rejected
    await assert.rejects(
      functionsModule.processReviewClaim("finderB", {
        claimId: claim.claimId,
        action: "REJECTED",
      }),
      (err) => err.statusCode === 409,
    );
  });

  it("restores ACTIVE status when claim is rejected or cancelled", async function () {
    const foundItem = buildItem({ itemId: "found-rej", ownerId: "finderB", type: "FOUND" });
    await seedItem(foundItem);

    const claim = await functionsModule.processSubmitClaim("claimantA", {
      foundItemId: "found-rej",
      privateAnswer: "Black case with keychain",
    });

    await functionsModule.processReviewClaim("finderB", {
      claimId: claim.claimId,
      action: "REJECTED",
      reviewNote: "Did not match item serial",
    });

    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      const f = await getDoc(doc(ctx.firestore(), "items/found-rej"));
      assert.equal(f.data().status, "ACTIVE");
    });

    // Another claimant can now claim the restored ACTIVE item and cancel it
    const claim2 = await functionsModule.processSubmitClaim("claimantC", {
      foundItemId: "found-rej",
      privateAnswer: "Correct sticker detail",
    });
    await functionsModule.processCancelClaim("claimantC", { claimId: claim2.claimId });

    await testEnv.withSecurityRulesDisabled(async (ctx) => {
      const f = await getDoc(doc(ctx.firestore(), "items/found-rej"));
      const c2 = await getDoc(doc(ctx.firestore(), "claims", claim2.claimId));
      assert.equal(f.data().status, "ACTIVE");
      assert.equal(c2.data().status, "CANCELLED");
    });
  });

  it("enforces claim security rules and recovery timeline integrity and deduplication", async function () {
    const foundItem = buildItem({ itemId: "found-sec", ownerId: "finderB", type: "FOUND" });
    await seedItem(foundItem);

    await functionsModule.processItemCreated("found-sec", foundItem);
    const claim = await functionsModule.processSubmitClaim("claimantA", {
      foundItemId: "found-sec",
      privateAnswer: "Hidden initials RK inside",
    });

    // Duplicate recovery event call with same refId creates only 1 event
    await functionsModule.recordRecoveryEvent(
      "found-sec",
      "CLAIM_SUBMITTED",
      claim.claimId,
      "Claim Request Submitted",
      "Duplicate retry test",
      "CLAIMANT",
    );

    const dbClaimant = testEnv.authenticatedContext("claimantA").firestore();
    const dbFinder = testEnv.authenticatedContext("finderB").firestore();
    const dbOther = testEnv.authenticatedContext("studentC").firestore();

    // Participants can read claim; unrelated user cannot
    await assertSucceeds(getDoc(doc(dbClaimant, "claims", claim.claimId)));
    await assertSucceeds(getDoc(doc(dbFinder, "claims", claim.claimId)));
    await assertSucceeds(
      getDocs(
        query(
          collection(dbClaimant, "claims"),
          where("participantIds", "array-contains", "claimantA"),
        ),
      ),
    );
    await assertFails(getDoc(doc(dbOther, "claims", claim.claimId)));
    await assertFails(getDocs(collection(dbOther, "claims")));

    // Clients cannot write claims directly
    await assertFails(
      updateDoc(doc(dbFinder, "claims", claim.claimId), { status: "APPROVED" }),
    );
    await assertFails(
      setDoc(doc(dbClaimant, "claims", "forged"), {
        participantIds: ["claimantA", "finderB"],
        status: "APPROVED",
      }),
    );

    // Authenticated user can read ordered recoveryEvents, cannot forge or modify them
    const timelineSnap = await assertSucceeds(
      getDocs(
        query(
          collection(dbOther, "items/found-sec/recoveryEvents"),
          orderBy("createdAt", "asc"),
        ),
      ),
    );
    assert.equal(timelineSnap.size, 2); // REPORT_PUBLISHED + 1 deduplicated CLAIM_SUBMITTED

    await assertFails(
      setDoc(doc(dbClaimant, "items/found-sec/recoveryEvents/forged"), {
        eventType: "ITEM_RECOVERED",
        createdAt: serverTimestamp(),
      }),
    );
    await assertFails(
      deleteDoc(doc(dbFinder, "items/found-sec/recoveryEvents", timelineSnap.docs[0].id)),
    );
  });
});
