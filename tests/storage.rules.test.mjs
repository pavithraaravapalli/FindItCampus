import { readFileSync } from "node:fs";
import { initializeTestEnvironment } from "@firebase/rules-unit-testing";
import {
  ref,
  uploadBytes,
  deleteObject
} from "firebase/storage";
import { assertFails, assertSucceeds } from "@firebase/rules-unit-testing";
import { after, before, describe, it } from "mocha";

const PROJECT_ID = "findit-campus-f5785";
const OWNER_ID = "studentA";
const OTHER_ID = "studentB";

let testEnv;

describe("FindIt Campus Storage Security Rules", function () {
  before(async function () {
    testEnv = await initializeTestEnvironment({
      projectId: PROJECT_ID,
      storage: {
        host: "127.0.0.1",
        port: 9199,
        rules: readFileSync("storage.rules", "utf8")
      }
    });
  });

  after(async function () {
    if (testEnv) await testEnv.cleanup();
  });

  it("allows a student to upload an image to their own folder", async function () {
    const storage = testEnv.authenticatedContext(OWNER_ID).storage();
    const file = new Uint8Array(1024);

    await assertSucceeds(
      uploadBytes(
        ref(storage, `item_images/${OWNER_ID}/test.jpg`),
        file,
        { contentType: "image/jpeg" }
      )
    );
  });

  it("denies uploading to another student's folder", async function () {
    const storage = testEnv.authenticatedContext(OWNER_ID).storage();

    await assertFails(
      uploadBytes(
        ref(storage, `item_images/${OTHER_ID}/test.jpg`),
        new Uint8Array(1024),
        { contentType: "image/jpeg" }
      )
    );
  });

  it("denies images larger than 5 MB", async function () {
    const storage = testEnv.authenticatedContext(OWNER_ID).storage();

    await assertFails(
      uploadBytes(
        ref(storage, `item_images/${OWNER_ID}/large.jpg`),
        new Uint8Array(6 * 1024 * 1024),
        { contentType: "image/jpeg" }
      )
    );
  });

  it("denies unsupported file types", async function () {
    const storage = testEnv.authenticatedContext(OWNER_ID).storage();

    await assertFails(
      uploadBytes(
        ref(storage, `item_images/${OWNER_ID}/document.pdf`),
        new Uint8Array(1024),
        { contentType: "application/pdf" }
      )
    );
  });

  it("denies a student from deleting another student's image", async function () {
    const storage = testEnv.authenticatedContext(OWNER_ID).storage();

    await assertFails(
      deleteObject(
        ref(storage, `item_images/${OTHER_ID}/existing.jpg`)
      )
    );
  });

  it("allows a student to delete their own image", async function () {
    const storage = testEnv.authenticatedContext(OWNER_ID).storage();
    const imageRef = ref(
      storage,
      `item_images/${OWNER_ID}/delete-test.jpg`
    );

    await uploadBytes(imageRef, new Uint8Array(1024), {
      contentType: "image/jpeg"
    });

    await assertSucceeds(deleteObject(imageRef));
  });

  it("allows profile avatar upload/delete for owner and blocks cross-user writes", async function () {
    const ownerStorage = testEnv.authenticatedContext(OWNER_ID).storage();
    const otherStorage = testEnv.authenticatedContext(OTHER_ID).storage();
    const avatarRef = ref(ownerStorage, `profile_images/${OWNER_ID}/avatar.png`);

    await assertSucceeds(
      uploadBytes(avatarRef, new Uint8Array(2048), { contentType: "image/png" })
    );

    await assertFails(
      uploadBytes(
        ref(otherStorage, `profile_images/${OWNER_ID}/hijack.png`),
        new Uint8Array(1024),
        { contentType: "image/png" }
      )
    );

    await assertFails(
      deleteObject(ref(otherStorage, `profile_images/${OWNER_ID}/avatar.png`))
    );

    await assertSucceeds(deleteObject(avatarRef));
  });
});
