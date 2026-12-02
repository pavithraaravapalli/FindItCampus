import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { initializeTestEnvironment } from "@firebase/rules-unit-testing";
import {
  collection,
  deleteDoc,
  doc,
  getDoc,
  getDocs,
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
    ownerId: "studentA",
    title: "Black Dell Laptop",
    description: "Black Dell Inspiron laptop in padded sleeve",
    category: "ELECTRONICS",
    type: "LOST",
    images: [],
    campusLocationId: "block-34",
    locationName: "Block 34",
    locationArea: "Academic Area",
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
    const db = context.firestore();
    await setDoc(doc(db, "items", item.itemId), item);
  });
}

async function readDoc(path) {
  let result;
  await testEnv.withSecurityRulesDisabled(async (context) => {
    const db = context.firestore();
    result = await getDoc(doc(db, path));
  });
  return result;
}

async function readAllMatches() {
  let docs = [];
  await testEnv.withSecurityRulesDisabled(async (context) => {
    const db = context.firestore();
    const snap = await getDocs(collection(db, "matches"));
    docs = snap.docs.map((d) => ({ id: d.id, ...d.data() }));
  });
  return docs;
}

describe("FindIt Campus AI Matching Cloud Functions", function () {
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

  it("matches a new LOST report with an existing FOUND report", async function () {
    const foundItem = buildItem({
      itemId: "found-1",
      ownerId: "studentB",
      type: "FOUND",
      title: "Black Dell Laptop",
      description: "Found Black Dell Inspiron laptop near library",
    });
    const lostItem = buildItem({
      itemId: "lost-1",
      ownerId: "studentA",
      type: "LOST",
      title: "Black Dell Laptop",
      description: "Lost Black Dell Inspiron laptop near library",
    });

    await seedItem(foundItem);
    await seedItem(lostItem);

    await functionsModule.processItemCreated("lost-1", lostItem);

    const matchId = functionsModule.createMatchId("lost-1", "found-1");
    const matchSnap = await readDoc(`matches/${matchId}`);
    assert.equal(matchSnap.exists(), true);

    const match = matchSnap.data();
    assert.equal(match.lostItemId, "lost-1");
    assert.equal(match.foundItemId, "found-1");
    assert.deepEqual(match.participantIds.sort(), ["studentA", "studentB"]);
    assert.equal(match.category, "ELECTRONICS");
    assert.equal(match.status, "SUGGESTED");
    assert.ok(match.similarityScore >= 0.78);
  });

  it("matches a new FOUND report with an existing LOST report", async function () {
    const lostItem = buildItem({
      itemId: "lost-2",
      ownerId: "studentA",
      type: "LOST",
      title: "Silver Casio Scientific Calculator",
      description: "Casio fx-991EX left in Block 34 room 201",
    });
    const foundItem = buildItem({
      itemId: "found-2",
      ownerId: "studentB",
      type: "FOUND",
      title: "Silver Casio Scientific Calculator",
      description: "Casio fx-991EX found in Block 34 room 201",
    });

    await seedItem(lostItem);
    await seedItem(foundItem);

    await functionsModule.processItemCreated("found-2", foundItem);

    const matchId = functionsModule.createMatchId("lost-2", "found-2");
    const matchSnap = await readDoc(`matches/${matchId}`);
    assert.equal(matchSnap.exists(), true);
    assert.equal(matchSnap.data().lostItemId, "lost-2");
    assert.equal(matchSnap.data().foundItemId, "found-2");
    assert.equal(matchSnap.data().status, "SUGGESTED");
  });

  it("does not match unrelated reports", async function () {
    const foundItem = buildItem({
      itemId: "found-unrelated",
      ownerId: "studentB",
      type: "FOUND",
      title: "Wireless Bluetooth Headphones",
      description: "Sony noise cancelling headphones with charging cable",
    });
    const lostItem = buildItem({
      itemId: "lost-unrelated",
      ownerId: "studentA",
      type: "LOST",
      title: "MacBook Pro Charger Brick",
      description: "White 96W USB-C power adapter",
    });

    await seedItem(foundItem);
    await seedItem(lostItem);

    await functionsModule.processItemCreated("lost-unrelated", lostItem);

    const matches = await readAllMatches();
    assert.equal(matches.length, 0);
  });

  it("does not match reports in different categories", async function () {
    const foundItem = buildItem({
      itemId: "found-cat",
      ownerId: "studentB",
      type: "FOUND",
      category: "BAGS",
      title: "Black Leather Wallet Case",
      description: "Black leather case with zipper",
    });
    const lostItem = buildItem({
      itemId: "lost-cat",
      ownerId: "studentA",
      type: "LOST",
      category: "WALLETS",
      title: "Black Leather Wallet Case",
      description: "Black leather case with zipper",
    });

    await seedItem(foundItem);
    await seedItem(lostItem);

    await functionsModule.processItemCreated("lost-cat", lostItem);

    const matches = await readAllMatches();
    assert.equal(matches.length, 0);
  });

  it("does not match reports owned by the same user", async function () {
    const foundItem = buildItem({
      itemId: "found-same-owner",
      ownerId: "studentA",
      type: "FOUND",
      title: "Blue Water Bottle",
      description: "Steel insulated bottle",
      category: "OTHER",
    });
    const lostItem = buildItem({
      itemId: "lost-same-owner",
      ownerId: "studentA",
      type: "LOST",
      title: "Blue Water Bottle",
      description: "Steel insulated bottle",
      category: "OTHER",
    });

    await seedItem(foundItem);
    await seedItem(lostItem);

    await functionsModule.processItemCreated("lost-same-owner", lostItem);

    const matches = await readAllMatches();
    assert.equal(matches.length, 0);
  });

  it("does not match inactive reports and still finds active candidates", async function () {
    for (let i = 0; i < 6; i++) {
      await seedItem(
        buildItem({
          itemId: `inactive-found-${i}`,
          ownerId: "studentB",
          type: "FOUND",
          status: i % 2 === 0 ? "RECOVERED" : "ARCHIVED",
          title: "Black Dell Laptop",
          description: "Black Dell Inspiron laptop",
        }),
      );
    }

    const activeFound = buildItem({
      itemId: "active-found",
      ownerId: "studentC",
      type: "FOUND",
      status: "ACTIVE",
      title: "Black Dell Laptop",
      description: "Black Dell Inspiron laptop",
    });
    const lostItem = buildItem({
      itemId: "lost-active-check",
      ownerId: "studentA",
      type: "LOST",
      status: "ACTIVE",
      title: "Black Dell Laptop",
      description: "Black Dell Inspiron laptop",
    });

    await seedItem(activeFound);
    await seedItem(lostItem);

    await functionsModule.processItemCreated("lost-active-check", lostItem);

    const matches = await readAllMatches();
    assert.equal(matches.length, 1);
    assert.equal(matches[0].foundItemId, "active-found");
  });

  it("regenerates embedding when matching content changes and skips unrelated edits", async function () {
    const itemBefore = buildItem({
      itemId: "edit-embed-1",
      ownerId: "studentA",
      type: "LOST",
      title: "Red Notebook",
      description: "Spiral physics notes",
      category: "BOOKS_AND_NOTES",
    });
    await seedItem(itemBefore);

    await functionsModule.processItemCreated("edit-embed-1", itemBefore);

    const initialEmbedSnap = await readDoc("itemEmbeddings/edit-embed-1");
    assert.equal(initialEmbedSnap.exists(), true);
    const initialHash = initialEmbedSnap.data().contentHash;
    const initialUpdatedAt = initialEmbedSnap.data().updatedAt.toMillis();

    // Unrelated change (locationName only) should NOT regenerate embedding
    const itemLocationEdited = {
      ...itemBefore,
      locationName: "Central Library",
    };
    await functionsModule.processItemUpdated(
      "edit-embed-1",
      itemBefore,
      itemLocationEdited,
    );

    const afterUnrelatedSnap = await readDoc("itemEmbeddings/edit-embed-1");
    assert.equal(afterUnrelatedSnap.data().contentHash, initialHash);
    assert.equal(afterUnrelatedSnap.data().updatedAt.toMillis(), initialUpdatedAt);

    // Matching content change MUST regenerate embedding and update contentHash
    const itemContentEdited = {
      ...itemLocationEdited,
      title: "Blue Organic Chemistry Textbook",
      description: "Hardcover textbook with yellow sticky notes",
    };
    await seedItem(itemContentEdited);
    await functionsModule.processItemUpdated(
      "edit-embed-1",
      itemLocationEdited,
      itemContentEdited,
    );

    const updatedEmbedSnap = await readDoc("itemEmbeddings/edit-embed-1");
    assert.notEqual(updatedEmbedSnap.data().contentHash, initialHash);
    assert.equal(
      updatedEmbedSnap.data().contentHash,
      functionsModule.createContentHash(
        itemContentEdited.title,
        itemContentEdited.description,
        itemContentEdited.category,
      ),
    );
  });

  it("invalidates stale matches when an edited report no longer matches", async function () {
    const foundItem = buildItem({
      itemId: "found-stale",
      ownerId: "studentB",
      type: "FOUND",
      title: "Black Dell Laptop",
      description: "Black Dell Inspiron laptop",
      category: "ELECTRONICS",
    });
    const lostBefore = buildItem({
      itemId: "lost-stale",
      ownerId: "studentA",
      type: "LOST",
      title: "Black Dell Laptop",
      description: "Black Dell Inspiron laptop",
      category: "ELECTRONICS",
    });

    await seedItem(foundItem);
    await seedItem(lostBefore);
    await functionsModule.processItemCreated("lost-stale", lostBefore);

    const matchId = functionsModule.createMatchId("lost-stale", "found-stale");
    let matchSnap = await readDoc(`matches/${matchId}`);
    assert.equal(matchSnap.data().status, "SUGGESTED");

    const lostAfter = {
      ...lostBefore,
      title: "Apple AirPods Pro Gen 2",
      description: "White earbuds charging case with engraving",
    };
    await seedItem(lostAfter);
    await functionsModule.processItemUpdated("lost-stale", lostBefore, lostAfter);

    matchSnap = await readDoc(`matches/${matchId}`);
    assert.equal(matchSnap.exists(), true);
    assert.equal(matchSnap.data().status, "INVALIDATED");
  });

  it("handles RECOVERED and ARCHIVED transitions and item deletion cleanly", async function () {
    const foundItem = buildItem({
      itemId: "found-rec",
      ownerId: "studentB",
      type: "FOUND",
      title: "Silver Student ID Card",
      description: "LPU student ID card near UniMall",
      category: "ID_CARDS",
    });
    const lostItem = buildItem({
      itemId: "lost-rec",
      ownerId: "studentA",
      type: "LOST",
      title: "Silver Student ID Card",
      description: "LPU student ID card near UniMall",
      category: "ID_CARDS",
    });

    await seedItem(foundItem);
    await seedItem(lostItem);
    await functionsModule.processItemCreated("lost-rec", lostItem);

    const matchId = functionsModule.createMatchId("lost-rec", "found-rec");
    let matchSnap = await readDoc(`matches/${matchId}`);
    assert.equal(matchSnap.data().status, "SUGGESTED");

    // Transition to RECOVERED -> invalidate SUGGESTED match while preserving record
    const lostRecovered = { ...lostItem, status: "RECOVERED" };
    await seedItem(lostRecovered);
    await functionsModule.processItemUpdated("lost-rec", lostItem, lostRecovered);

    matchSnap = await readDoc(`matches/${matchId}`);
    assert.equal(matchSnap.exists(), true);
    assert.equal(matchSnap.data().status, "INVALIDATED");
    assert.equal(matchSnap.data().invalidationReason, "ITEM_RECOVERED");

    // Transition to ARCHIVED -> remains invalidated, no new matches generated
    const lostArchived = { ...lostRecovered, status: "ARCHIVED" };
    await seedItem(lostArchived);
    await functionsModule.processItemUpdated(
      "lost-rec",
      lostRecovered,
      lostArchived,
    );

    const matchesAfterArchive = await readAllMatches();
    assert.equal(matchesAfterArchive.length, 1);
    assert.equal(matchesAfterArchive[0].status, "INVALIDATED");

    // Delete active item -> cleans up embedding and any SUGGESTED matches
    const lostItem2 = buildItem({
      itemId: "lost-del",
      ownerId: "studentC",
      type: "LOST",
      title: "Silver Student ID Card",
      description: "LPU student ID card near UniMall",
      category: "ID_CARDS",
    });
    await seedItem(lostItem2);
    await functionsModule.processItemCreated("lost-del", lostItem2);

    const matchId2 = functionsModule.createMatchId("lost-del", "found-rec");
    assert.equal((await readDoc(`matches/${matchId2}`)).exists(), true);
    assert.equal((await readDoc("itemEmbeddings/lost-del")).exists(), true);

    await testEnv.withSecurityRulesDisabled(async (context) => {
      await deleteDoc(doc(context.firestore(), "items", "lost-del"));
    });
    await functionsModule.processItemDeleted("lost-del");

    assert.equal((await readDoc(`matches/${matchId2}`)).exists(), false);
    assert.equal((await readDoc("itemEmbeddings/lost-del")).exists(), false);
  });

  it("handles duplicate event deliveries idempotently without duplicate matches", async function () {
    const foundItem = buildItem({
      itemId: "found-dup",
      ownerId: "studentB",
      type: "FOUND",
      title: "Brown Leather Wallet",
      description: "Leather wallet with library pass",
      category: "WALLETS",
    });
    const lostItem = buildItem({
      itemId: "lost-dup",
      ownerId: "studentA",
      type: "LOST",
      title: "Brown Leather Wallet",
      description: "Leather wallet with library pass",
      category: "WALLETS",
    });

    await seedItem(foundItem);
    await seedItem(lostItem);

    await functionsModule.processItemCreated("lost-dup", lostItem);
    await functionsModule.processItemCreated("lost-dup", lostItem);
    await functionsModule.processItemCreated("found-dup", foundItem);

    const matches = await readAllMatches();
    assert.equal(matches.length, 1);
    assert.equal(matches[0].status, "SUGGESTED");
  });

  it("preserves original item document integrity during matching and updates", async function () {
    const foundItem = buildItem({
      itemId: "found-integrity",
      ownerId: "studentB",
      type: "FOUND",
      title: "Blue Hostel Keys",
      description: "Keys with blue LPU keychain",
      category: "KEYS",
    });
    const lostItem = buildItem({
      itemId: "lost-integrity",
      ownerId: "studentA",
      type: "LOST",
      title: "Blue Hostel Keys",
      description: "Keys with blue LPU keychain",
      category: "KEYS",
    });

    await seedItem(foundItem);
    await seedItem(lostItem);

    await functionsModule.processItemCreated("lost-integrity", lostItem);

    const lostAfterMatch = (await readDoc("items/lost-integrity")).data();
    const foundAfterMatch = (await readDoc("items/found-integrity")).data();

    assert.equal(lostAfterMatch.ownerId, "studentA");
    assert.equal(lostAfterMatch.aiAttributes, null);
    assert.equal(lostAfterMatch.title, "Blue Hostel Keys");
    assert.equal(lostAfterMatch.status, "ACTIVE");

    assert.equal(foundAfterMatch.ownerId, "studentB");
    assert.equal(foundAfterMatch.aiAttributes, null);
    assert.equal(foundAfterMatch.status, "ACTIVE");

    // Verify client update still works with security rules intact
    const ownerDb = testEnv.authenticatedContext("studentA").firestore();
    await updateDoc(doc(ownerDb, "items/lost-integrity"), {
      title: "Blue Hostel Keys Updated",
      updatedAt: serverTimestamp(),
    });
  });

  it("allows both match participants to list matches via participantIds and blocks unrelated users", async function () {
    const foundItem = buildItem({
      itemId: "found-query-1",
      ownerId: "studentB",
      type: "FOUND",
      title: "Silver Student ID Card",
      description: "LPU ID card found at Block 34",
      category: "ID_CARDS",
    });
    const lostItem = buildItem({
      itemId: "lost-query-1",
      ownerId: "studentA",
      type: "LOST",
      title: "Silver Student ID Card",
      description: "LPU ID card lost at Block 34",
      category: "ID_CARDS",
    });

    await seedItem(foundItem);
    await seedItem(lostItem);
    await functionsModule.processItemCreated("lost-query-1", lostItem);

    const dbA = testEnv.authenticatedContext("studentA").firestore();
    const dbB = testEnv.authenticatedContext("studentB").firestore();
    const dbC = testEnv.authenticatedContext("studentC").firestore();

    const snapA = await getDocs(
      query(
        collection(dbA, "matches"),
        where("participantIds", "array-contains", "studentA"),
      ),
    );
    const snapB = await getDocs(
      query(
        collection(dbB, "matches"),
        where("participantIds", "array-contains", "studentB"),
      ),
    );
    const snapC = await getDocs(
      query(
        collection(dbC, "matches"),
        where("participantIds", "array-contains", "studentC"),
      ),
    );

    assert.equal(snapA.size, 1);
    assert.equal(snapB.size, 1);
    assert.equal(snapC.size, 0);

    const matchId = snapA.docs[0].id;
    await assert.rejects(getDoc(doc(dbC, "matches", matchId)));
    await assert.rejects(getDocs(collection(dbC, "matches")));
    await assert.rejects(
      getDocs(
        query(
          collection(dbC, "matches"),
          where("participantIds", "array-contains", "studentA"),
        ),
      ),
    );
  });

  it("allows participants to dismiss matches, blocks outsiders, and never resurrects DISMISSED matches on edit", async function () {
    const foundItem = buildItem({
      itemId: "found-dismiss-1",
      ownerId: "studentB",
      type: "FOUND",
      title: "Blue Bottle",
      description: "Insulated steel water bottle near Gate 1",
      category: "OTHER",
    });
    const lostItem = buildItem({
      itemId: "lost-dismiss-1",
      ownerId: "studentA",
      type: "LOST",
      title: "Blue Bottle",
      description: "Insulated steel water bottle lost near Gate 1",
      category: "OTHER",
    });

    await seedItem(foundItem);
    await seedItem(lostItem);
    await functionsModule.processItemCreated("lost-dismiss-1", lostItem);

    const matchId = functionsModule.createMatchId("lost-dismiss-1", "found-dismiss-1");

    // Non-participant blocked
    await assert.rejects(
      () => functionsModule.processDismissMatch("studentC", {matchId}),
      (err) => err.statusCode === 403,
    );

    // Participant dismisses match
    const dismissedStatus = await functionsModule.processDismissMatch("studentA", {matchId});
    assert.equal(dismissedStatus, "DISMISSED");

    const matchSnap = await readDoc(`matches/${matchId}`);
    assert.equal(matchSnap.data().status, "DISMISSED");
    assert.equal(matchSnap.data().dismissedBy, "studentA");

    // Updating item details must NOT flip DISMISSED match back to SUGGESTED
    const updatedLost = {
      ...lostItem,
      description: "Insulated steel water bottle lost near Gate 1 afternoon",
    };
    await functionsModule.processItemUpdated("lost-dismiss-1", lostItem, updatedLost);
    const matchAfterEdit = await readDoc(`matches/${matchId}`);
    assert.equal(matchAfterEdit.data().status, "DISMISSED");
  });
});
