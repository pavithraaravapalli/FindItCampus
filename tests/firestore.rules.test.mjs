import { readFileSync } from "node:fs";
import { before, after, beforeEach, describe, it } from "mocha";

import {
  initializeTestEnvironment,
  assertSucceeds,
  assertFails
} from "@firebase/rules-unit-testing";

import {
  collection,
  deleteDoc,
  doc,
  getDoc,
  getDocs,
  serverTimestamp,
  setDoc,
  updateDoc,
  Timestamp
} from "firebase/firestore";

const PROJECT_ID = "findit-campus-f5785";

const rules = readFileSync("firebase/firestore.rules", "utf8");

let testEnv;

before(async () => {
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      host: "127.0.0.1",
      port: 8080,
      rules
    }
  });
});

after(async () => {
  await testEnv.cleanup();
});

beforeEach(async () => {
  await testEnv.clearFirestore();

  // Seed sample reports without applying security rules.
  await testEnv.withSecurityRulesDisabled(async (context) => {
    const db = context.firestore();

    await setDoc(doc(db, "items/item-a"), {
      itemId: "item-a",
      ownerId: "studentA",
      title: "Lost Laptop",
      description: "Black laptop",
      category: "ELECTRONICS",
      type: "LOST",
      images: [],
      campusLocationId: "block-1",
      locationName: "Block 1",
      locationArea: "Academic Area",
      latitude: null,
      longitude: null,
      reportedDate: Date.now(),
      status: "ACTIVE",
      schemaVersion: 1,
      aiAttributes: null,
      createdAt: Timestamp.now(),
      updatedAt: Timestamp.now()
    });

    await setDoc(doc(db, "users/studentA"), {
      uid: "studentA",
      fullName: "Student A",
      email: "a@example.com",
      profileImageUrl: null,
      createdAt: Timestamp.now(),
      updatedAt: Timestamp.now()
    });

    await setDoc(doc(db, "matches/match-a"), {
      lostItemId: "item-a",
      foundItemId: "item-b",
      participantIds: ["studentA", "studentB"],
      category: "ELECTRONICS",
      similarityScore: 0.94,
      status: "SUGGESTED",
      createdAt: Timestamp.now()
    });

    await setDoc(doc(db, "itemEmbeddings/item-a"), {
      itemId: "item-a",
      values: Array(768).fill(0.1)
    });
  });
});

describe("FindIt Campus Firestore Security Rules", () => {

  it("denies unauthenticated users from reading reports", async () => {
    const db = testEnv.unauthenticatedContext().firestore();

    await assertFails(
      getDoc(doc(db, "items/item-a"))
    );
  });

  it("allows authenticated students to read campus reports", async () => {
    const db = testEnv.authenticatedContext("studentB").firestore();

    await assertSucceeds(
      getDoc(doc(db, "items/item-a"))
    );
  });

  it("allows a student to create their own report", async () => {
    const db = testEnv.authenticatedContext("studentA").firestore();

    await assertSucceeds(
      setDoc(doc(db, "items/item-new"), {
        itemId: "item-new",
        ownerId: "studentA",
        title: "Lost Phone",
        description: "Blue phone",
        category: "ELECTRONICS",
        type: "LOST",
        images: [],
        campusLocationId: "block-2",
        locationName: "Block 2",
        locationArea: "Academic Area",
        latitude: null,
        longitude: null,
        reportedDate: Date.now(),
        status: "ACTIVE",
        schemaVersion: 1,
        aiAttributes: null,
        createdAt: serverTimestamp(),
        updatedAt: serverTimestamp()
      })
    );
  });

  it("denies creating a report under another student's UID", async () => {
    const db = testEnv.authenticatedContext("studentB").firestore();

    await assertFails(
      setDoc(doc(db, "items/item-new"), {
        itemId: "item-new",
        ownerId: "studentA",
        title: "Lost Phone",
        description: "Blue phone",
        category: "ELECTRONICS",
        type: "LOST",
        images: [],
        campusLocationId: "block-2",
        locationName: "Block 2",
        locationArea: "Academic Area",
        latitude: null,
        longitude: null,
        reportedDate: Date.now(),
        status: "ACTIVE",
        schemaVersion: 1,
        aiAttributes: null,
        createdAt: serverTimestamp(),
        updatedAt: serverTimestamp()
      })
    );
  });

  it("allows an owner to update their own report", async () => {
    const db = testEnv.authenticatedContext("studentA").firestore();

    await assertSucceeds(
      updateDoc(doc(db, "items/item-a"), {
        title: "Updated Laptop",
        reportedDate: 1700000000000,
        updatedAt: serverTimestamp()
      })
    );
  });

  it("denies another student from updating a report", async () => {
    const db = testEnv.authenticatedContext("studentB").firestore();

    await assertFails(
      updateDoc(doc(db, "items/item-a"), {
        title: "Modified by another student",
        updatedAt: serverTimestamp()
      })
    );
  });

  it("denies another student from deleting a report", async () => {
    const db = testEnv.authenticatedContext("studentB").firestore();

    await assertFails(
      deleteDoc(doc(db, "items/item-a"))
    );
  });

  it("allows an owner to delete their own report", async () => {
    const db = testEnv.authenticatedContext("studentA").firestore();

    await assertSucceeds(
      deleteDoc(doc(db, "items/item-a"))
    );
  });

  it("allows students to read their own profiles", async () => {
    const db = testEnv.authenticatedContext("studentA").firestore();

    await assertSucceeds(
      getDoc(doc(db, "users/studentA"))
    );
  });

  it("denies students from reading another student's profile", async () => {
    const db = testEnv.authenticatedContext("studentB").firestore();

    await assertFails(
      getDoc(doc(db, "users/studentA"))
    );
  });

  it("denies students from changing another student's profile", async () => {
    const db = testEnv.authenticatedContext("studentB").firestore();

    await assertFails(
      updateDoc(doc(db, "users/studentA"), {
        fullName: "Unauthorized Change",
        updatedAt: serverTimestamp()
      })
    );
  });

  it("denies changing immutable report ownership", async () => {
    const db = testEnv.authenticatedContext("studentA").firestore();

    await assertFails(
      updateDoc(doc(db, "items/item-a"), {
        ownerId: "studentB",
        updatedAt: serverTimestamp()
      })
    );
  });

  it("denies modifying AI attributes from the Android client", async () => {
    const db = testEnv.authenticatedContext("studentA").firestore();

    await assertFails(
      updateDoc(doc(db, "items/item-a"), {
        aiAttributes: { color: "black" },
        updatedAt: serverTimestamp()
      })
    );
  });

  it("allows a student to create their own profile", async () => {
    const db = testEnv.authenticatedContext("studentB").firestore();

    await assertSucceeds(
      setDoc(doc(db, "users/studentB"), {
        uid: "studentB",
        fullName: "Student B",
        email: "b@example.com",
        profileImageUrl: null,
        createdAt: serverTimestamp(),
        updatedAt: serverTimestamp()
      })
    );
  });

  it("allows a student to update their own profile", async () => {
    const db = testEnv.authenticatedContext("studentA").firestore();

    await assertSucceeds(
      updateDoc(doc(db, "users/studentA"), {
        fullName: "Updated Student A",
        updatedAt: serverTimestamp()
      })
    );
  });

  it("allows an owner to mark their report as recovered", async () => {
    const db = testEnv.authenticatedContext("studentA").firestore();

    await assertSucceeds(
      updateDoc(doc(db, "items/item-a"), {
        status: "RECOVERED",
        updatedAt: serverTimestamp()
      })
    );
  });

  it("denies an invalid status transition", async () => {
    const db = testEnv.authenticatedContext("studentA").firestore();

    await assertFails(
      updateDoc(doc(db, "items/item-a"), {
        status: "CLAIM_PENDING",
        updatedAt: serverTimestamp()
      })
    );
  });

  it("allows an owner to update report images up to 5 and denies > 5 or non-owner image edits", async () => {
    const ownerDb = testEnv.authenticatedContext("studentA").firestore();
    const otherDb = testEnv.authenticatedContext("studentB").firestore();

    await assertSucceeds(
      updateDoc(doc(ownerDb, "items/item-a"), {
        images: [
          { url: "https://example.com/1.jpg", storagePath: "item_images/studentA/1.jpg" },
          { url: "https://example.com/2.jpg", storagePath: "item_images/studentA/2.jpg" }
        ],
        updatedAt: serverTimestamp()
      })
    );

    await assertFails(
      updateDoc(doc(ownerDb, "items/item-a"), {
        images: Array.from({ length: 6 }, (_, i) => ({
          url: `https://example.com/${i}.jpg`,
          storagePath: `item_images/studentA/${i}.jpg`
        })),
        updatedAt: serverTimestamp()
      })
    );

    await assertFails(
      updateDoc(doc(otherDb, "items/item-a"), {
        images: [],
        updatedAt: serverTimestamp()
      })
    );
  });

  it("denies owner client updates bypassing an active CLAIM_PENDING workflow", async () => {
    await testEnv.withSecurityRulesDisabled(async (context) => {
      await updateDoc(doc(context.firestore(), "items/item-a"), {
        status: "CLAIM_PENDING"
      });
    });

    const db = testEnv.authenticatedContext("studentA").firestore();

    await assertFails(
      updateDoc(doc(db, "items/item-a"), {
        status: "RECOVERED",
        updatedAt: serverTimestamp()
      })
    );

    await assertFails(
      updateDoc(doc(db, "items/item-a"), {
        status: "ACTIVE",
        updatedAt: serverTimestamp()
      })
    );
  });

  it("allows a match participant to read their match", async () => {
    const db = testEnv.authenticatedContext("studentA").firestore();

    await assertSucceeds(
      getDoc(doc(db, "matches/match-a"))
    );
  });

  it("denies a non-participant from reading a match", async () => {
    const db = testEnv.authenticatedContext("studentC").firestore();

    await assertFails(
      getDoc(doc(db, "matches/match-a"))
    );
  });

  it("denies unauthenticated users from reading matches", async () => {
    const db = testEnv.unauthenticatedContext().firestore();

    await assertFails(
      getDoc(doc(db, "matches/match-a"))
    );
  });

  it("denies clients from creating matches", async () => {
    const db = testEnv.authenticatedContext("studentA").firestore();

    await assertFails(
      setDoc(doc(db, "matches/match-new"), {
        lostItemId: "item-a",
        foundItemId: "item-b",
        participantIds: ["studentA", "studentB"],
        category: "ELECTRONICS",
        similarityScore: 0.95,
        status: "SUGGESTED"
      })
    );
  });

  it("denies clients from updating matches", async () => {
    const db = testEnv.authenticatedContext("studentA").firestore();

    await assertFails(
      updateDoc(doc(db, "matches/match-a"), {
        similarityScore: 1.0
      })
    );
  });

  it("denies clients from deleting matches", async () => {
    const db = testEnv.authenticatedContext("studentA").firestore();

    await assertFails(
      deleteDoc(doc(db, "matches/match-a"))
    );
  });

  it("denies clients from reading embeddings", async () => {
    const db = testEnv.authenticatedContext("studentA").firestore();

    await assertFails(
      getDoc(doc(db, "itemEmbeddings/item-a"))
    );
  });

  it("denies clients from writing embeddings", async () => {
    const db = testEnv.authenticatedContext("studentA").firestore();

    await assertFails(
      setDoc(doc(db, "itemEmbeddings/item-new"), {
        itemId: "item-new",
        values: Array(768).fill(0.5)
      })
    );
  });
});
