import assert from "node:assert/strict";
import {before, describe, it} from "node:test";
import {GOOGLE_SECURE_TOKEN_JWKS_URL} from "../src/firebaseAuth.js";
import {
  IMAGEKIT_API_BASE_URL,
  IMAGEKIT_UPLOAD_URL,
} from "../src/imagekitClient.js";
import {createWorkerHandler} from "../src/index.js";

const TEST_PROJECT_ID = "findit-campus-f5785";
const TEST_ENV = {
  FIREBASE_PROJECT_ID: TEST_PROJECT_ID,
  IMAGEKIT_PRIVATE_KEY: "private_test_secret_key_never_expose",
  IMAGEKIT_URL_ENDPOINT: "https://ik.imagekit.io/testcampus",
};

const KEY_ID = "test-kid-rsa-1";
let rsaKeyPair;
let publicJwk;

function toBase64Url(input) {
  const bytes =
    typeof input === "string" ? new TextEncoder().encode(input) : input;
  let binary = "";
  for (let i = 0; i < bytes.length; i++) {
    binary += String.fromCharCode(bytes[i]);
  }
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}

async function signTestJwt(claimsOverrides = {}, headerOverrides = {}) {
  const nowSec = Math.floor(Date.now() / 1000);
  const header = {
    alg: "RS256",
    typ: "JWT",
    kid: KEY_ID,
    ...headerOverrides,
  };
  const payload = {
    iss: `https://securetoken.google.com/${TEST_PROJECT_ID}`,
    aud: TEST_PROJECT_ID,
    sub: "verified_student_uid_123",
    user_id: "verified_student_uid_123",
    iat: nowSec - 60,
    auth_time: nowSec - 60,
    exp: nowSec + 3600,
    ...claimsOverrides,
  };

  const encodedHeader = toBase64Url(JSON.stringify(header));
  const encodedPayload = toBase64Url(JSON.stringify(payload));
  const signingInput = new TextEncoder().encode(`${encodedHeader}.${encodedPayload}`);

  const signature = await crypto.subtle.sign(
    "RSASSA-PKCS1-v1_5",
    rsaKeyPair.privateKey,
    signingInput,
  );

  return `${encodedHeader}.${encodedPayload}.${toBase64Url(new Uint8Array(signature))}`;
}

function createPngBytes(size = 64) {
  const bytes = new Uint8Array(size);
  // PNG signature: 89 50 4E 47 0D 0A 1A 0A
  bytes.set([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a], 0);
  return bytes;
}

function createJpegBytes(size = 64) {
  const bytes = new Uint8Array(size);
  bytes.set([0xff, 0xd8, 0xff, 0xe0], 0);
  return bytes;
}

function createWebpBytes(size = 64) {
  const bytes = new Uint8Array(size);
  // "RIFF" ... "WEBP"
  bytes.set([0x52, 0x49, 0x46, 0x46], 0);
  bytes.set([0x57, 0x45, 0x42, 0x50], 8);
  return bytes;
}

function buildMultipartRequest(file, extraFields = {}, token = null) {
  const form = new FormData();
  if (file !== null) {
    form.append("file", file);
  }
  for (const [k, v] of Object.entries(extraFields)) {
    form.append(k, v);
  }
  const headers = {};
  if (token !== null) {
    headers.Authorization = token;
  }
  return new Request("https://upload.example.workers.dev/upload", {
    method: "POST",
    headers,
    body: form,
  });
}

function buildDeleteRequest(body, token = null, contentType = "application/json") {
  const headers = {};
  if (contentType !== null) {
    headers["Content-Type"] = contentType;
  }
  if (token !== null) {
    headers.Authorization = token;
  }
  const serializedBody =
    typeof body === "string" ? body : JSON.stringify(body);
  return new Request("https://upload.example.workers.dev/delete", {
    method: "POST",
    headers,
    body: serializedBody,
  });
}

describe("FindIt Campus ImageKit Upload Worker", () => {
  before(async () => {
    rsaKeyPair = await crypto.subtle.generateKey(
      {
        name: "RSASSA-PKCS1-v1_5",
        modulusLength: 2048,
        publicExponent: new Uint8Array([1, 0, 1]),
        hash: "SHA-256",
      },
      true,
      ["sign", "verify"],
    );
    const exported = await crypto.subtle.exportKey("jwk", rsaKeyPair.publicKey);
    publicJwk = {
      ...exported,
      kid: KEY_ID,
      alg: "RS256",
      use: "sig",
    };
  });

  function createMockHandler(onImageKitUpload, onImageKitFileApi) {
    const mockFetch = async (url, init = {}) => {
      if (url === GOOGLE_SECURE_TOKEN_JWKS_URL) {
        return new Response(JSON.stringify({keys: [publicJwk]}), {
          status: 200,
          headers: {
            "Content-Type": "application/json",
            "Cache-Control": "public, max-age=300",
          },
        });
      }

      if (url === IMAGEKIT_UPLOAD_URL) {
        if (onImageKitUpload) {
          return await onImageKitUpload(url, init);
        }
        const form = init.body;
        const folder = String(form.get("folder") ?? "");
        const fileName = String(form.get("fileName") ?? "");
        const uploadedFile = form.get("file");
        const cleanFolder = folder.replace(/\/+$/, "");
        const filePath = `${cleanFolder}/${fileName}`;
        return new Response(
          JSON.stringify({
            fileId: "ik_file_12345",
            name: fileName,
            filePath,
            url: `${TEST_ENV.IMAGEKIT_URL_ENDPOINT}${filePath}`,
            size: uploadedFile.size,
          }),
          {status: 200, headers: {"Content-Type": "application/json"}},
        );
      }

      if (url.startsWith(`${IMAGEKIT_API_BASE_URL}/`) && onImageKitFileApi) {
        return await onImageKitFileApi(url, init);
      }

      throw new Error(`Unexpected fetch URL: ${url}`);
    };

    return createWorkerHandler({fetchFn: mockFetch});
  }

  it("exposes GET /health without configuration details and restricts HTTP methods", async () => {
    const handler = createMockHandler();

    const healthRes = await handler(
      new Request("https://upload.example.workers.dev/health", {method: "GET"}),
      TEST_ENV,
    );
    assert.equal(healthRes.status, 200);
    const healthText = await healthRes.text();
    assert.deepEqual(JSON.parse(healthText), {status: "ok"});
    assert.equal(healthText.includes("IMAGEKIT"), false);
    assert.equal(healthText.includes(TEST_ENV.IMAGEKIT_PRIVATE_KEY), false);

    const wrongHealthMethod = await handler(
      new Request("https://upload.example.workers.dev/health", {method: "POST"}),
      TEST_ENV,
    );
    assert.equal(wrongHealthMethod.status, 405);

    const wrongUploadMethod = await handler(
      new Request("https://upload.example.workers.dev/upload", {method: "GET"}),
      TEST_ENV,
    );
    assert.equal(wrongUploadMethod.status, 405);
    assert.equal(wrongUploadMethod.headers.get("Allow"), "POST");
  });

  it("rejects missing or non-Bearer Authorization header", async () => {
    const handler = createMockHandler();
    const validPng = new File([createPngBytes()], "photo.png", {type: "image/png"});

    const missingRes = await handler(buildMultipartRequest(validPng, {}, null), TEST_ENV);
    assert.equal(missingRes.status, 401);

    const basicRes = await handler(
      buildMultipartRequest(validPng, {}, "Basic dXNlcjpwYXNz"),
      TEST_ENV,
    );
    assert.equal(basicRes.status, 401);
  });

  it("rejects invalid, tampered, wrong-algorithm, or path-traversal Firebase tokens", async () => {
    const handler = createMockHandler();
    const validPng = new File([createPngBytes()], "photo.png", {type: "image/png"});

    const malformedRes = await handler(
      buildMultipartRequest(validPng, {}, "Bearer not.a.valid.jwt"),
      TEST_ENV,
    );
    assert.equal(malformedRes.status, 401);

    // Tampered signature
    const token = await signTestJwt();
    const parts = token.split(".");
    const tamperedPayload = toBase64Url(
      JSON.stringify({
        iss: `https://securetoken.google.com/${TEST_PROJECT_ID}`,
        aud: TEST_PROJECT_ID,
        sub: "attacker_uid",
        iat: Math.floor(Date.now() / 1000) - 60,
        exp: Math.floor(Date.now() / 1000) + 3600,
      }),
    );
    const tamperedRes = await handler(
      buildMultipartRequest(validPng, {}, `Bearer ${parts[0]}.${tamperedPayload}.${parts[2]}`),
      TEST_ENV,
    );
    assert.equal(tamperedRes.status, 401);

    // Unknown kid
    const unknownKidToken = await signTestJwt({}, {kid: "non-existent-kid"});
    const unknownKidRes = await handler(
      buildMultipartRequest(validPng, {}, `Bearer ${unknownKidToken}`),
      TEST_ENV,
    );
    assert.equal(unknownKidRes.status, 401);

    // Disallowed sub characters (path traversal attempt)
    const traversalToken = await signTestJwt({sub: "../other_user"});
    const traversalRes = await handler(
      buildMultipartRequest(validPng, {}, `Bearer ${traversalToken}`),
      TEST_ENV,
    );
    assert.equal(traversalRes.status, 401);
  });

  it("rejects Firebase token with wrong audience or wrong issuer", async () => {
    const handler = createMockHandler();
    const validPng = new File([createPngBytes()], "photo.png", {type: "image/png"});

    const wrongAudToken = await signTestJwt({aud: "other-firebase-project"});
    const wrongAudRes = await handler(
      buildMultipartRequest(validPng, {}, `Bearer ${wrongAudToken}`),
      TEST_ENV,
    );
    assert.equal(wrongAudRes.status, 401);

    const wrongIssToken = await signTestJwt({
      iss: "https://securetoken.google.com/other-firebase-project",
    });
    const wrongIssRes = await handler(
      buildMultipartRequest(validPng, {}, `Bearer ${wrongIssToken}`),
      TEST_ENV,
    );
    assert.equal(wrongIssRes.status, 401);
  });

  it("rejects expired Firebase token", async () => {
    const handler = createMockHandler();
    const validPng = new File([createPngBytes()], "photo.png", {type: "image/png"});
    const pastSec = Math.floor(Date.now() / 1000) - 120;

    const expiredToken = await signTestJwt({
      iat: pastSec - 600,
      auth_time: pastSec - 600,
      exp: pastSec,
    });
    const res = await handler(
      buildMultipartRequest(validPng, {}, `Bearer ${expiredToken}`),
      TEST_ENV,
    );
    assert.equal(res.status, 401);
    const body = await res.json();
    assert.match(body.error, /expired/i);
  });

  it("rejects oversized images above 5 MB", async () => {
    const handler = createMockHandler();
    const token = await signTestJwt();

    const oversizedBytes = createPngBytes(5 * 1024 * 1024 + 1);
    const oversizedFile = new File([oversizedBytes], "huge.png", {type: "image/png"});
    const res = await handler(
      buildMultipartRequest(oversizedFile, {}, `Bearer ${token}`),
      TEST_ENV,
    );
    assert.equal(res.status, 413);

    // Also test early rejection via excessive Content-Length header
    const excessiveHeaderReq = new Request("https://upload.example.workers.dev/upload", {
      method: "POST",
      headers: {
        Authorization: `Bearer ${token}`,
        "Content-Type": "multipart/form-data; boundary=----Boundary123",
        "Content-Length": String(10 * 1024 * 1024),
      },
      body: "placeholder",
    });
    const headerRes = await handler(excessiveHeaderReq, TEST_ENV);
    assert.equal(headerRes.status, 413);
  });

  it("rejects invalid MIME types and spoofed binary signatures", async () => {
    const handler = createMockHandler();
    const token = await signTestJwt();

    const pdfFile = new File([new TextEncoder().encode("%PDF-1.4 fake payload")], "doc.pdf", {
      type: "application/pdf",
    });
    const pdfRes = await handler(
      buildMultipartRequest(pdfFile, {}, `Bearer ${token}`),
      TEST_ENV,
    );
    assert.equal(pdfRes.status, 415);

    // Spoofed image/jpeg MIME header with non-JPEG binary content
    const spoofedFile = new File([new TextEncoder().encode("<script>alert(1)</script>")], "xss.jpg", {
      type: "image/jpeg",
    });
    const spoofedRes = await handler(
      buildMultipartRequest(spoofedFile, {}, `Bearer ${token}`),
      TEST_ENV,
    );
    assert.equal(spoofedRes.status, 415);
  });

  it("uploads validated image with server-side UID folder ownership and hides private keys", async () => {
    let capturedImageKitAuthHeader = null;
    let capturedFolder = null;
    let capturedFileName = null;

    const handler = createMockHandler(async (_url, init) => {
      capturedImageKitAuthHeader = init.headers.Authorization;
      const form = init.body;
      capturedFolder = String(form.get("folder") ?? "");
      capturedFileName = String(form.get("fileName") ?? "");
      const file = form.get("file");
      const filePath = `${capturedFolder.replace(/\/+$/, "")}/${capturedFileName}`;

      return new Response(
        JSON.stringify({
          fileId: "ik_verified_999",
          name: capturedFileName,
          filePath,
          url: `${TEST_ENV.IMAGEKIT_URL_ENDPOINT}${filePath}`,
          size: file.size,
        }),
        {status: 200, headers: {"Content-Type": "application/json"}},
      );
    });

    const verifiedUid = "verified_student_uid_abc";
    const token = await signTestJwt({sub: verifiedUid, user_id: verifiedUid});

    // Client attempts to spoof ownerId, folder, and fileName — all must be ignored
    const jpegFile = new File([createJpegBytes(256)], "../../evil.exe", {
      type: "image/jpeg",
    });
    const req = buildMultipartRequest(
      jpegFile,
      {
        ownerId: "victim_student_uid",
        folder: "/item_images/victim_student_uid/",
        fileName: "malware.exe",
      },
      `Bearer ${token}`,
    );

    const res = await handler(req, TEST_ENV);
    assert.equal(res.status, 200);
    const bodyText = await res.text();
    const json = JSON.parse(bodyText);

    // Verify server-side folder ownership & safe UUID filename
    assert.equal(capturedFolder, `/item_images/${verifiedUid}/`);
    assert.match(capturedFileName, /^[0-9a-f-]{36}\.jpg$/);
    assert.equal(json.fileId, "ik_verified_999");
    assert.equal(json.name, capturedFileName);
    assert.equal(json.filePath, `/item_images/${verifiedUid}/${capturedFileName}`);
    assert.equal(
      json.url,
      `${TEST_ENV.IMAGEKIT_URL_ENDPOINT}/item_images/${verifiedUid}/${capturedFileName}`,
    );
    assert.equal(json.size, 256);
    assert.equal(json.mime, "image/jpeg");

    // Verify ImageKit HTTP Basic Auth used private key server-side and never leaked it
    assert.equal(
      capturedImageKitAuthHeader,
      `Basic ${btoa(`${TEST_ENV.IMAGEKIT_PRIVATE_KEY}:`)}`,
    );
    assert.equal(bodyText.includes(TEST_ENV.IMAGEKIT_PRIVATE_KEY), false);

    // Verify WebP also passes magic-byte & upload check cleanly
    const webpFile = new File([createWebpBytes(128)], "avatar.webp", {type: "image/webp"});
    const webpRes = await handler(
      buildMultipartRequest(webpFile, {}, `Bearer ${token}`),
      TEST_ENV,
    );
    assert.equal(webpRes.status, 200);
    const webpJson = await webpRes.json();
    assert.match(webpJson.name, /^[0-9a-f-]{36}\.webp$/);
    assert.equal(webpJson.mime, "image/webp");
  });

  describe("POST /delete", () => {
    it("deletes an owned image after verifying ImageKit metadata and hides private keys", async () => {
      const apiCalls = [];
      const verifiedUid = "verified_student_uid_owner";
      const fileId = "ik_owned_file_001";
      const ownedFilePath = `/item_images/${verifiedUid}/photo-1.jpg`;
      const expectedBasicAuth = `Basic ${btoa(`${TEST_ENV.IMAGEKIT_PRIVATE_KEY}:`)}`;

      const handler = createMockHandler(null, async (url, init) => {
        apiCalls.push({url, method: init.method, auth: init.headers?.Authorization});

        if (
          init.method === "GET" &&
          url === `${IMAGEKIT_API_BASE_URL}/${fileId}/details`
        ) {
          return new Response(
            JSON.stringify({
              fileId,
              filePath: ownedFilePath,
              name: "photo-1.jpg",
              privateMetadata: "internal-secret-do-not-forward",
            }),
            {status: 200, headers: {"Content-Type": "application/json"}},
          );
        }

        if (
          init.method === "DELETE" &&
          url === `${IMAGEKIT_API_BASE_URL}/${fileId}`
        ) {
          return new Response(null, {status: 204});
        }

        throw new Error(`Unexpected ImageKit call: ${init.method} ${url}`);
      });

      const token = await signTestJwt({sub: verifiedUid, user_id: verifiedUid});
      const res = await handler(
        buildDeleteRequest({fileId}, `Bearer ${token}`),
        TEST_ENV,
      );

      assert.equal(res.status, 200);
      const bodyText = await res.text();
      assert.deepEqual(JSON.parse(bodyText), {
        deleted: true,
        fileId,
        filePath: ownedFilePath,
      });
      assert.equal(bodyText.includes(TEST_ENV.IMAGEKIT_PRIVATE_KEY), false);
      assert.equal(bodyText.includes("internal-secret-do-not-forward"), false);

      assert.equal(apiCalls.length, 2);
      assert.deepEqual(apiCalls[0], {
        url: `${IMAGEKIT_API_BASE_URL}/${fileId}/details`,
        method: "GET",
        auth: expectedBasicAuth,
      });
      assert.deepEqual(apiCalls[1], {
        url: `${IMAGEKIT_API_BASE_URL}/${fileId}`,
        method: "DELETE",
        auth: expectedBasicAuth,
      });
    });

    it("rejects unsupported HTTP methods on /delete with 405", async () => {
      let imageKitCalled = false;
      const handler = createMockHandler(null, async () => {
        imageKitCalled = true;
        return new Response(null, {status: 500});
      });

      const res = await handler(
        new Request("https://upload.example.workers.dev/delete", {method: "DELETE"}),
        TEST_ENV,
      );
      assert.equal(res.status, 405);
      assert.equal(res.headers.get("Allow"), "POST");
      assert.equal(imageKitCalled, false);
    });

    it("rejects missing Authorization header on /delete without calling ImageKit", async () => {
      let imageKitCalled = false;
      const handler = createMockHandler(null, async () => {
        imageKitCalled = true;
        return new Response(null, {status: 500});
      });

      const res = await handler(
        buildDeleteRequest({fileId: "ik_owned_file_001"}, null),
        TEST_ENV,
      );
      assert.equal(res.status, 401);
      assert.equal(imageKitCalled, false);
    });

    it("rejects invalid or expired Firebase tokens on /delete without calling ImageKit", async () => {
      let imageKitCalled = false;
      const handler = createMockHandler(null, async () => {
        imageKitCalled = true;
        return new Response(null, {status: 500});
      });

      const malformedRes = await handler(
        buildDeleteRequest({fileId: "ik_owned_file_001"}, "Bearer invalid.jwt.token"),
        TEST_ENV,
      );
      assert.equal(malformedRes.status, 401);

      const pastSec = Math.floor(Date.now() / 1000) - 120;
      const expiredToken = await signTestJwt({
        iat: pastSec - 600,
        auth_time: pastSec - 600,
        exp: pastSec,
      });
      const expiredRes = await handler(
        buildDeleteRequest({fileId: "ik_owned_file_001"}, `Bearer ${expiredToken}`),
        TEST_ENV,
      );
      assert.equal(expiredRes.status, 401);
      assert.equal(imageKitCalled, false);
    });

    it("rejects invalid JSON, non-JSON Content-Type, missing fileId, and invalid fileId with 400", async () => {
      let imageKitCalled = false;
      const handler = createMockHandler(null, async () => {
        imageKitCalled = true;
        return new Response(null, {status: 500});
      });
      const token = await signTestJwt();

      const nonJsonRes = await handler(
        buildDeleteRequest({fileId: "ik_file_1"}, `Bearer ${token}`, "text/plain"),
        TEST_ENV,
      );
      assert.equal(nonJsonRes.status, 400);

      const badJsonRes = await handler(
        buildDeleteRequest("{bad-json", `Bearer ${token}`),
        TEST_ENV,
      );
      assert.equal(badJsonRes.status, 400);

      const missingFileIdRes = await handler(
        buildDeleteRequest({}, `Bearer ${token}`),
        TEST_ENV,
      );
      assert.equal(missingFileIdRes.status, 400);

      for (const invalidFileId of ["", "   ", "../secret", "a/b", "id?x=1", 12345, null]) {
        const invalidRes = await handler(
          buildDeleteRequest({fileId: invalidFileId}, `Bearer ${token}`),
          TEST_ENV,
        );
        assert.equal(invalidRes.status, 400);
      }

      assert.equal(imageKitCalled, false);
    });

    it("returns 404 for nonexistent ImageKit files and never calls delete", async () => {
      const apiCalls = [];
      const handler = createMockHandler(null, async (url, init) => {
        apiCalls.push({url, method: init.method});
        if (init.method === "GET") {
          return new Response(
            JSON.stringify({message: "The requested file does not exist."}),
            {status: 404, headers: {"Content-Type": "application/json"}},
          );
        }
        throw new Error("Delete endpoint must not be called for nonexistent file");
      });

      const token = await signTestJwt();
      const res = await handler(
        buildDeleteRequest({fileId: "ik_missing_404"}, `Bearer ${token}`),
        TEST_ENV,
      );
      assert.equal(res.status, 404);
      assert.equal(apiCalls.length, 1);
      assert.equal(apiCalls[0].method, "GET");
    });

    it("rejects attempts to delete another user's image with 403 and never calls delete", async () => {
      const apiCalls = [];
      const callerUid = "caller_student_uid";
      const victimUid = "victim_student_uid";
      const fileId = "ik_victim_file_77";

      const handler = createMockHandler(null, async (url, init) => {
        apiCalls.push({url, method: init.method});
        if (init.method === "GET") {
          return new Response(
            JSON.stringify({
              fileId,
              filePath: `/item_images/${victimUid}/stolen.jpg`,
            }),
            {status: 200, headers: {"Content-Type": "application/json"}},
          );
        }
        throw new Error("Delete endpoint must never be called for another user's file");
      });

      const token = await signTestJwt({sub: callerUid, user_id: callerUid});
      // Client attempts to spoof ownerId & filePath in JSON — both must be ignored
      const res = await handler(
        buildDeleteRequest(
          {
            fileId,
            ownerId: callerUid,
            filePath: `/item_images/${callerUid}/spoofed.jpg`,
          },
          `Bearer ${token}`,
        ),
        TEST_ENV,
      );

      assert.equal(res.status, 403);
      assert.equal(apiCalls.length, 1);
      assert.equal(apiCalls[0].method, "GET");
    });

    it("rejects files outside /item_images/{uid}/ with 403 and never calls delete", async () => {
      const callerUid = "caller_student_uid";
      const token = await signTestJwt({sub: callerUid, user_id: callerUid});
      const disallowedPaths = [
        "/public_assets/logo.png",
        `/item_images/${callerUid}_lookalike/image.jpg`,
        `/item_images/${callerUid}/../other_user/image.jpg`,
        `/item_images/${callerUid}/`,
        `/item_images/${callerUid}/%2e%2e/other/image.jpg`,
      ];

      for (const disallowedPath of disallowedPaths) {
        const apiCalls = [];
        const handler = createMockHandler(null, async (url, init) => {
          apiCalls.push({url, method: init.method});
          if (init.method === "GET") {
            return new Response(
              JSON.stringify({fileId: "ik_outside_1", filePath: disallowedPath}),
              {status: 200, headers: {"Content-Type": "application/json"}},
            );
          }
          throw new Error(`Delete endpoint must never be called for path: ${disallowedPath}`);
        });

        const res = await handler(
          buildDeleteRequest({fileId: "ik_outside_1"}, `Bearer ${token}`),
          TEST_ENV,
        );
        assert.equal(res.status, 403);
        assert.equal(apiCalls.length, 1);
        assert.equal(apiCalls[0].method, "GET");
      }
    });

    it("returns 502 on ImageKit metadata or delete API failure without leaking secrets", async () => {
      const uid = "verified_student_uid_502";
      const token = await signTestJwt({sub: uid, user_id: uid});

      // Metadata lookup upstream error (no delete call attempted)
      const metadataFailCalls = [];
      const metadataFailHandler = createMockHandler(null, async (url, init) => {
        metadataFailCalls.push({url, method: init.method});
        return new Response(
          `ImageKit internal upstream trace secret=${TEST_ENV.IMAGEKIT_PRIVATE_KEY}`,
          {status: 500},
        );
      });
      const metadataFailRes = await metadataFailHandler(
        buildDeleteRequest({fileId: "ik_err_meta"}, `Bearer ${token}`),
        TEST_ENV,
      );
      assert.equal(metadataFailRes.status, 502);
      const metadataFailText = await metadataFailRes.text();
      assert.equal(metadataFailText.includes(TEST_ENV.IMAGEKIT_PRIVATE_KEY), false);
      assert.equal(metadataFailText.includes("internal upstream trace"), false);
      assert.equal(metadataFailCalls.length, 1);

      // Delete API upstream error after ownership passes
      const deleteFailHandler = createMockHandler(null, async (_url, init) => {
        if (init.method === "GET") {
          return new Response(
            JSON.stringify({
              fileId: "ik_err_del",
              filePath: `/item_images/${uid}/valid.jpg`,
            }),
            {status: 200, headers: {"Content-Type": "application/json"}},
          );
        }
        return new Response("Upstream delete error stack trace details", {status: 503});
      });
      const deleteFailRes = await deleteFailHandler(
        buildDeleteRequest({fileId: "ik_err_del"}, `Bearer ${token}`),
        TEST_ENV,
      );
      assert.equal(deleteFailRes.status, 502);
      const deleteFailText = await deleteFailRes.text();
      assert.equal(deleteFailText.includes("stack trace"), false);
      assert.equal(deleteFailText.includes(TEST_ENV.IMAGEKIT_PRIVATE_KEY), false);
    });
  });

  describe("Purpose-Scoped Folders and Cross-Folder Protection", () => {
    it("supports purpose=profile and purpose=item uploads and rejects invalid purpose values", async () => {
      const capturedFolders = [];
      const handler = createMockHandler(async (_url, init) => {
        const form = init.body;
        const folder = String(form.get("folder") ?? "");
        const fileName = String(form.get("fileName") ?? "");
        capturedFolders.push(folder);
        const file = form.get("file");
        const filePath = `${folder.replace(/\/+$/, "")}/${fileName}`;
        return new Response(
          JSON.stringify({
            fileId: `ik_${capturedFolders.length}`,
            name: fileName,
            filePath,
            url: `${TEST_ENV.IMAGEKIT_URL_ENDPOINT}${filePath}`,
            size: file.size,
          }),
          {status: 200, headers: {"Content-Type": "application/json"}},
        );
      });

      const uid = "purpose_uid_42";
      const token = await signTestJwt({sub: uid, user_id: uid});
      const pngFile = new File([createPngBytes()], "avatar.png", {type: "image/png"});

      // Profile purpose stores in /profile_images/{uid}/
      const profileRes = await handler(
        buildMultipartRequest(pngFile, {purpose: "profile"}, `Bearer ${token}`),
        TEST_ENV,
      );
      assert.equal(profileRes.status, 200);
      const profileJson = await profileRes.json();
      assert.equal(capturedFolders[0], `/profile_images/${uid}/`);
      assert.match(profileJson.filePath, new RegExp(`^/profile_images/${uid}/[0-9a-f-]{36}\\.png$`));

      // Explicit item purpose stores in /item_images/{uid}/
      const itemRes = await handler(
        buildMultipartRequest(pngFile, {purpose: "item"}, `Bearer ${token}`),
        TEST_ENV,
      );
      assert.equal(itemRes.status, 200);
      assert.equal(capturedFolders[1], `/item_images/${uid}/`);

      // Invalid purpose values rejected with 400 before ImageKit call
      for (const badPurpose of ["admin", "../profile", "users", "profile_images"]) {
        const badRes = await handler(
          buildMultipartRequest(pngFile, {purpose: badPurpose}, `Bearer ${token}`),
          TEST_ENV,
        );
        assert.equal(badRes.status, 400);
      }
      assert.equal(capturedFolders.length, 2);
    });

    it("deletes owned profile_images and rejects cross-folder or cross-user profile deletions", async () => {
      const uid = "purpose_uid_99";
      const token = await signTestJwt({sub: uid, user_id: uid});
      let deleteCalls = 0;

      const handler = createMockHandler(null, async (url, init) => {
        if (init.method === "GET") {
          if (url.endsWith("/ik_own_profile/details")) {
            return new Response(
              JSON.stringify({fileId: "ik_own_profile", filePath: `/profile_images/${uid}/avatar.jpg`}),
              {status: 200, headers: {"Content-Type": "application/json"}},
            );
          }
          if (url.endsWith("/ik_other_profile/details")) {
            return new Response(
              JSON.stringify({fileId: "ik_other_profile", filePath: "/profile_images/other_user/avatar.jpg"}),
              {status: 200, headers: {"Content-Type": "application/json"}},
            );
          }
          if (url.endsWith("/ik_own_item/details")) {
            return new Response(
              JSON.stringify({fileId: "ik_own_item", filePath: `/item_images/${uid}/photo.jpg`}),
              {status: 200, headers: {"Content-Type": "application/json"}},
            );
          }
        }
        if (init.method === "DELETE") {
          deleteCalls++;
          return new Response(null, {status: 204});
        }
        throw new Error(`Unexpected call: ${init.method} ${url}`);
      });

      // Owned profile image deletes cleanly (with or without purpose: "profile")
      const okProfileRes = await handler(
        buildDeleteRequest({fileId: "ik_own_profile", purpose: "profile"}, `Bearer ${token}`),
        TEST_ENV,
      );
      assert.equal(okProfileRes.status, 200);
      assert.equal(deleteCalls, 1);

      // Other user's profile image is rejected with 403 and delete is NOT called
      const otherProfileRes = await handler(
        buildDeleteRequest({fileId: "ik_other_profile"}, `Bearer ${token}`),
        TEST_ENV,
      );
      assert.equal(otherProfileRes.status, 403);
      assert.equal(deleteCalls, 1);

      // Cross-folder mismatch (file is in /item_images/{uid}/ but caller asserts purpose: "profile") -> 403
      const crossFolderRes = await handler(
        buildDeleteRequest({fileId: "ik_own_item", purpose: "profile"}, `Bearer ${token}`),
        TEST_ENV,
      );
      assert.equal(crossFolderRes.status, 403);
      assert.equal(deleteCalls, 1);

      // Invalid delete purpose -> 400 without calling ImageKit
      const badDeletePurposeRes = await handler(
        buildDeleteRequest({fileId: "ik_own_item", purpose: "admin"}, `Bearer ${token}`),
        TEST_ENV,
      );
      assert.equal(badDeletePurposeRes.status, 400);
      assert.equal(deleteCalls, 1);
    });
  });
});
