import assert from "node:assert/strict";
import {before, describe, it} from "node:test";
import {createFirebaseTokenVerifier} from "../src/firebaseAuth.js";
import {
  createFcmDispatcher,
  createNotificationId,
  preferenceFlagForType,
} from "../src/fcmClient.js";
import {
  createFirestoreRestClient,
  decodeFirestoreFields,
  encodeFirestoreValue,
  FieldValue,
  FirestoreRestError,
} from "../src/firestoreRestClient.js";
import {
  createGoogleServiceAuth,
  resolveServiceAccountConfig,
  ServiceAuthError,
} from "../src/googleServiceAuth.js";
import {
  authenticateRequest,
  enforceRateLimit,
  handleWorkflowError,
  parseJsonObjectBody,
  WorkflowError,
} from "../src/workflowUtils.js";

const TEST_PROJECT_ID = "findit-campus-f5785";

let saKeyPair;
let saPrivatePem;
let authUserKeyPair;
let authUserPublicJwk;

function toBase64(bytes) {
  let binary = "";
  for (let i = 0; i < bytes.length; i++) {
    binary += String.fromCharCode(bytes[i]);
  }
  return btoa(binary);
}

function toBase64Url(input) {
  const bytes =
    typeof input === "string" ? new TextEncoder().encode(input) : input;
  return toBase64(bytes)
    .replace(/\+/g, "-")
    .replace(/\//g, "_")
    .replace(/=+$/g, "");
}

function fromBase64Url(segment) {
  const normalized = segment.replace(/-/g, "+").replace(/_/g, "/");
  const padded = normalized + "=".repeat((4 - (normalized.length % 4)) % 4);
  const binary = atob(padded);
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) {
    bytes[i] = binary.charCodeAt(i);
  }
  return bytes;
}

function toPkcs8Pem(pkcs8Buffer) {
  const b64 = toBase64(new Uint8Array(pkcs8Buffer));
  const lines = b64.match(/.{1,64}/g) ?? [b64];
  return `-----BEGIN PRIVATE KEY-----\n${lines.join("\n")}\n-----END PRIVATE KEY-----`;
}

async function signTestFirebaseJwt(claimsOverrides = {}) {
  const nowSec = Math.floor(Date.now() / 1000);
  const header = {alg: "RS256", typ: "JWT", kid: "infra-kid-1"};
  const payload = {
    iss: `https://securetoken.google.com/${TEST_PROJECT_ID}`,
    aud: TEST_PROJECT_ID,
    sub: "student_uid_infra_1",
    user_id: "student_uid_infra_1",
    iat: nowSec - 30,
    auth_time: nowSec - 30,
    exp: nowSec + 3600,
    ...claimsOverrides,
  };
  const h = toBase64Url(JSON.stringify(header));
  const p = toBase64Url(JSON.stringify(payload));
  const sig = await crypto.subtle.sign(
    "RSASSA-PKCS1-v1_5",
    authUserKeyPair.privateKey,
    new TextEncoder().encode(`${h}.${p}`),
  );
  return `${h}.${p}.${toBase64Url(new Uint8Array(sig))}`;
}

describe("Milestone 1: OAuth, Firestore REST, FCM & Rate Limit Infrastructure", () => {
  before(async () => {
    saKeyPair = await crypto.subtle.generateKey(
      {
        name: "RSASSA-PKCS1-v1_5",
        modulusLength: 2048,
        publicExponent: new Uint8Array([1, 0, 1]),
        hash: "SHA-256",
      },
      true,
      ["sign", "verify"],
    );
    const pkcs8 = await crypto.subtle.exportKey("pkcs8", saKeyPair.privateKey);
    saPrivatePem = toPkcs8Pem(pkcs8);

    authUserKeyPair = await crypto.subtle.generateKey(
      {
        name: "RSASSA-PKCS1-v1_5",
        modulusLength: 2048,
        publicExponent: new Uint8Array([1, 0, 1]),
        hash: "SHA-256",
      },
      true,
      ["sign", "verify"],
    );
    authUserPublicJwk = {
      ...(await crypto.subtle.exportKey("jwk", authUserKeyPair.publicKey)),
      kid: "infra-kid-1",
      use: "sig",
      alg: "RS256",
    };
  });

  describe("Google Service Account OAuth2", () => {
    it("signs verifiable RS256 assertions, caches tokens, deduplicates concurrent calls, and refreshes before expiry", async () => {
      let nowMs = 1_700_000_000_000;
      let tokenCallCount = 0;
      const seenAssertions = [];

      const serviceAuth = createGoogleServiceAuth({
        nowMsFn: () => nowMs,
        fetchFn: async (url, init) => {
          assert.equal(url, "https://oauth2.googleapis.com/token");
          tokenCallCount++;
          const form = new URLSearchParams(String(init.body));
          assert.equal(
            form.get("grant_type"),
            "urn:ietf:params:oauth:grant-type:jwt-bearer",
          );
          seenAssertions.push(form.get("assertion"));
          return new Response(
            JSON.stringify({
              access_token: `oauth_access_token_${tokenCallCount}`,
              expires_in: 3600,
              token_type: "Bearer",
            }),
            {status: 200, headers: {"Content-Type": "application/json"}},
          );
        },
      });

      const env = {
        FIREBASE_PROJECT_ID: TEST_PROJECT_ID,
        FIREBASE_SERVICE_ACCOUNT_JSON: JSON.stringify({
          type: "service_account",
          project_id: TEST_PROJECT_ID,
          client_email: "worker-sa@findit-campus-f5785.iam.gserviceaccount.com",
          private_key: saPrivatePem,
        }),
      };

      // Concurrent invocations share a single OAuth token exchange
      const [t1, t2] = await Promise.all([
        serviceAuth.getAccessToken(env),
        serviceAuth.getAccessToken(env),
      ]);
      assert.equal(t1, "oauth_access_token_1");
      assert.equal(t2, "oauth_access_token_1");
      assert.equal(tokenCallCount, 1);

      // Verify JWT assertion signature and claims with the RSA public key
      const [hB64, pB64, sigB64] = seenAssertions[0].split(".");
      const sigValid = await crypto.subtle.verify(
        "RSASSA-PKCS1-v1_5",
        saKeyPair.publicKey,
        fromBase64Url(sigB64),
        new TextEncoder().encode(`${hB64}.${pB64}`),
      );
      assert.equal(sigValid, true);
      const claims = JSON.parse(new TextDecoder().decode(fromBase64Url(pB64)));
      assert.equal(claims.iss, "worker-sa@findit-campus-f5785.iam.gserviceaccount.com");
      assert.equal(claims.sub, "worker-sa@findit-campus-f5785.iam.gserviceaccount.com");
      assert.equal(claims.aud, "https://oauth2.googleapis.com/token");
      assert.ok(claims.scope.includes("https://www.googleapis.com/auth/datastore"));
      assert.ok(claims.scope.includes("https://www.googleapis.com/auth/firebase.messaging"));

      // Within 3500s cache stays warm -> zero new subrequests
      nowMs += 3_500 * 1000;
      const t3 = await serviceAuth.getAccessToken(env);
      assert.equal(t3, "oauth_access_token_1");
      assert.equal(tokenCallCount, 1);

      // Within final 60s refresh window -> exchanges fresh token
      nowMs += 50 * 1000;
      const t4 = await serviceAuth.getAccessToken(env);
      assert.equal(t4, "oauth_access_token_2");
      assert.equal(tokenCallCount, 2);
    });

    it("supports escaped split env vars, enforces matching project_id, and never exposes secrets in errors", async () => {
      const escapedPem = saPrivatePem.replace(/\n/g, "\\n");
      const splitCfg = resolveServiceAccountConfig(
        {
          FIREBASE_PROJECT_ID: TEST_PROJECT_ID,
          FIREBASE_CLIENT_EMAIL: "split@findit-campus-f5785.iam.gserviceaccount.com",
          FIREBASE_PRIVATE_KEY: escapedPem,
        },
        TEST_PROJECT_ID,
      );
      assert.equal(
        splitCfg.clientEmail,
        "split@findit-campus-f5785.iam.gserviceaccount.com",
      );

      assert.throws(
        () =>
          resolveServiceAccountConfig(
            {
              FIREBASE_PROJECT_ID: TEST_PROJECT_ID,
              FIREBASE_SERVICE_ACCOUNT_JSON: JSON.stringify({
                project_id: "wrong-project-id",
                client_email: "secret-sa@wrong-project-id.iam.gserviceaccount.com",
                private_key: "PRIVATE_KEY_NEVER_LEAK",
              }),
            },
            TEST_PROJECT_ID,
          ),
        (err) => {
          assert.ok(err instanceof ServiceAuthError);
          assert.equal(err.message.includes("PRIVATE_KEY_NEVER_LEAK"), false);
          assert.equal(err.message.includes("secret-sa@"), false);
          return true;
        },
      );

      const errResp = handleWorkflowError(
        new ServiceAuthError(500, "internal detail with key_xyz"),
      );
      const errJson = await errResp.json();
      assert.equal(errResp.status, 500);
      assert.equal(errJson.error.includes("key_xyz"), false);
    });
  });

  describe("Firestore REST Client", () => {
    it("encodes and decodes Firestore REST types accurately", () => {
      const sampleDate = new Date("2026-12-02T07:00:00.000Z");
      const fields = {
        title: encodeFirestoreValue("Blue Wallet"),
        count: encodeFirestoreValue(3),
        similarityScore: encodeFirestoreValue(0.89),
        active: encodeFirestoreValue(true),
        note: encodeFirestoreValue(null),
        createdAt: encodeFirestoreValue(sampleDate),
        participantIds: encodeFirestoreValue(["u1", "u2"]),
        location: encodeFirestoreValue({area: "Library", floor: 2}),
      };

      const decoded = decodeFirestoreFields(fields);
      assert.deepEqual(decoded, {
        title: "Blue Wallet",
        count: 3,
        similarityScore: 0.89,
        active: true,
        note: null,
        createdAt: "2026-12-02T07:00:00.000Z",
        participantIds: ["u1", "u2"],
        location: {area: "Library", floor: 2},
      });
    });

    it("executes batchGetDocuments in one subrequest and runQuery with composite filters", async () => {
      let subrequests = 0;
      const seenRequests = [];

      const firestore = createFirestoreRestClient({
        projectId: TEST_PROJECT_ID,
        getAccessToken: async () => "mock-sa-token",
        onSubrequest: () => {
          subrequests++;
        },
        fetchFn: async (url, init) => {
          seenRequests.push({url, init});
          if (url.endsWith(":batchGet")) {
            return new Response(
              JSON.stringify([
                {
                  found: {
                    name: `projects/${TEST_PROJECT_ID}/databases/(default)/documents/items/i1`,
                    fields: {title: {stringValue: "Calculator"}},
                  },
                },
                {
                  missing: `projects/${TEST_PROJECT_ID}/databases/(default)/documents/items/i_missing`,
                },
              ]),
              {status: 200},
            );
          }
          if (url.endsWith(":runQuery")) {
            return new Response(
              JSON.stringify([
                {
                  document: {
                    name: `projects/${TEST_PROJECT_ID}/databases/(default)/documents/claims/c1`,
                    fields: {status: {stringValue: "PENDING"}},
                  },
                },
                {readTime: "2026-12-02T07:00:00Z"},
              ]),
              {status: 200},
            );
          }
          return new Response("{}", {status: 404});
        },
      });

      const batchMap = await firestore.batchGetDocuments([
        "items/i1",
        "items/i1",
        "items/i_missing",
      ]);
      assert.equal(subrequests, 1);
      assert.equal(batchMap.get("items/i1")?.exists, true);
      assert.equal(batchMap.get("items/i1")?.data?.title, "Calculator");
      assert.equal(batchMap.get("items/i_missing")?.exists, false);

      const claims = await firestore.runQuery("", {
        collectionId: "claims",
        where: [
          {field: "foundItemId", op: "EQUAL", value: "f1"},
          {field: "status", op: "IN", value: ["PENDING", "UNDER_REVIEW"]},
        ],
        limit: 1,
      });
      assert.equal(claims.length, 1);
      assert.equal(claims[0].id, "c1");
      assert.equal(claims[0].data.status, "PENDING");
      const queryBody = JSON.parse(seenRequests[1].init.body);
      assert.equal(queryBody.structuredQuery.where.compositeFilter.op, "AND");
      assert.equal(queryBody.structuredQuery.limit, 1);
    });

    it("supports read-write transactions with ABORTED retry, rollback on errors, and FieldValue transforms", async () => {
      let attemptCount = 0;
      let rollbackCount = 0;
      let commitBody = null;

      const firestore = createFirestoreRestClient({
        projectId: TEST_PROJECT_ID,
        getAccessToken: async () => "mock-sa-token",
        fetchFn: async (url, init) => {
          if (url.endsWith(":beginTransaction")) {
            attemptCount++;
            return new Response(
              JSON.stringify({transaction: `tx_${attemptCount}`}),
              {status: 200},
            );
          }
          if (url.endsWith(":rollback")) {
            rollbackCount++;
            return new Response("{}", {status: 200});
          }
          if (url.includes("/items/f1?")) {
            return new Response(
              JSON.stringify({
                name: `projects/${TEST_PROJECT_ID}/databases/(default)/documents/items/f1`,
                fields: {status: {stringValue: "ACTIVE"}},
              }),
              {status: 200},
            );
          }
          if (url.endsWith(":commit")) {
            commitBody = JSON.parse(init.body);
            if (commitBody.transaction === "tx_1") {
              return new Response(
                JSON.stringify({
                  error: {status: "ABORTED", message: "Contention retry"},
                }),
                {status: 409},
              );
            }
            return new Response(JSON.stringify({writeResults: [{}]}), {
              status: 200,
            });
          }
          return new Response("{}", {status: 404});
        },
      });

      const result = await firestore.runInTransaction(async (tx) => {
        const snap = await tx.get("items/f1");
        assert.equal(snap.data.status, "ACTIVE");
        tx.update("items/f1", {
          status: "CLAIM_PENDING",
          tags: FieldValue.arrayUnion("claimed"),
          staleHint: FieldValue.delete(),
          updatedAt: FieldValue.serverTimestamp(),
        });
        return "committed";
      });

      assert.equal(result, "committed");
      assert.equal(attemptCount, 2);
      assert.equal(rollbackCount, 1);
      assert.equal(commitBody.transaction, "tx_2");
      assert.equal(commitBody.writes[0].updateMask.fieldPaths.includes("staleHint"), true);
      assert.equal(
        commitBody.writes[0].updateTransforms.some(
          (t) => t.fieldPath === "updatedAt" && t.setToServerValue === "REQUEST_TIME",
        ),
        true,
      );

      // Domain error rolls back transaction cleanly without committing
      let rollbackBeforeThrow = rollbackCount;
      await assert.rejects(
        () =>
          firestore.runInTransaction(async () => {
            throw new WorkflowError(403, "Unauthorized domain action");
          }),
        (err) => err instanceof WorkflowError && err.statusCode === 403,
      );
      assert.equal(rollbackCount, rollbackBeforeThrow + 1);
    });
  });

  describe("FCM Notification Dispatcher", () => {
    it("respects preference opt-outs, deduplicates existing alerts, sends FCM v1 push, and prunes stale tokens", async () => {
      assert.equal(preferenceFlagForType("MATCH", {matchesEnabled: false}), false);
      assert.equal(preferenceFlagForType("MODERATION", {claimsEnabled: false}), true);

      const notifId = await createNotificationId("u1", "CLAIM", "claim_123");
      assert.equal(notifId.length, 64);

      const deletedPaths = [];
      const fcmPayloads = [];
      let notificationExists = false;

      const firestore = createFirestoreRestClient({
        projectId: TEST_PROJECT_ID,
        getAccessToken: async () => "mock-sa-token",
        fetchFn: async (url, init) => {
          if (url.includes("/preferences/notifications")) {
            return new Response(
              JSON.stringify({
                name: `projects/${TEST_PROJECT_ID}/databases/(default)/documents/users/u1/preferences/notifications`,
                fields: {claimsEnabled: {booleanValue: true}},
              }),
              {status: 200},
            );
          }
          if (url.endsWith(":commit")) {
            const body = JSON.parse(init.body);
            const firstWrite = body.writes[0];
            if (firstWrite?.delete) {
              deletedPaths.push(firstWrite.delete);
              return new Response("{}", {status: 200});
            }
            if (notificationExists) {
              return new Response(
                JSON.stringify({
                  error: {
                    status: "ALREADY_EXISTS",
                    message: "Document already exists",
                  },
                }),
                {status: 409},
              );
            }
            notificationExists = true;
            return new Response(JSON.stringify({writeResults: [{}]}), {
              status: 200,
            });
          }
          if (url.endsWith("users/u1:runQuery")) {
            return new Response(
              JSON.stringify([
                {
                  document: {
                    name: `projects/${TEST_PROJECT_ID}/databases/(default)/documents/users/u1/fcmTokens/tok_good`,
                    fields: {token: {stringValue: "fcm_token_valid"}},
                  },
                },
                {
                  document: {
                    name: `projects/${TEST_PROJECT_ID}/databases/(default)/documents/users/u1/fcmTokens/tok_stale`,
                    fields: {token: {stringValue: "fcm_token_unregistered"}},
                  },
                },
              ]),
              {status: 200},
            );
          }
          if (url.includes("fcm.googleapis.com/v1/projects/")) {
            const parsed = JSON.parse(init.body);
            fcmPayloads.push(parsed);
            if (parsed.message.token === "fcm_token_unregistered") {
              return new Response(
                JSON.stringify({
                  error: {
                    code: 404,
                    status: "NOT_FOUND",
                    details: [{errorCode: "UNREGISTERED"}],
                  },
                }),
                {status: 404},
              );
            }
            return new Response(JSON.stringify({name: "projects/x/messages/1"}), {
              status: 200,
            });
          }
          return new Response("{}", {status: 404});
        },
      });

      const dispatcher = createFcmDispatcher({
        projectId: TEST_PROJECT_ID,
        firestore,
        getAccessToken: async () => "mock-sa-token",
        fetchFn: async (url, init) => {
          fcmPayloads.push(JSON.parse(init.body));
          if (JSON.parse(init.body).message.token === "fcm_token_unregistered") {
            return new Response(
              JSON.stringify({
                error: {details: [{errorCode: "UNREGISTERED"}]},
              }),
              {status: 404},
            );
          }
          return new Response(JSON.stringify({name: "msg/1"}), {status: 200});
        },
      });

      const sent = await dispatcher.dispatchUserNotification({
        recipientUid: "u1",
        type: "CLAIM",
        dedupKey: "claim_123",
        title: "New Ownership Claim",
        body: "Someone verified your found item.",
        deepLinkRoute: "claim_detail/claim_123",
        targetId: "claim_123",
      });
      assert.equal(sent, true);
      assert.equal(fcmPayloads.length, 2);
      assert.equal(fcmPayloads[0].message.android.notification.channel_id, "findit_campus_alerts");
      assert.equal(deletedPaths.length, 1);
      assert.ok(deletedPaths[0].endsWith("/users/u1/fcmTokens/tok_stale"));

      // Second invocation with identical dedupKey returns false without calling FCM
      const sentAgain = await dispatcher.dispatchUserNotification({
        recipientUid: "u1",
        type: "CLAIM",
        dedupKey: "claim_123",
        title: "New Ownership Claim",
        body: "Duplicate should skip.",
        deepLinkRoute: "claim_detail/claim_123",
        targetId: "claim_123",
      });
      assert.equal(sentAgain, false);
      assert.equal(fcmPayloads.length, 2);
    });
  });

  describe("Auth Guard, Request Validation & Rate Limiting", () => {
    it("enforces Bearer auth, admin custom claim, recent auth_time, JSON body bounds, and fixed-window rate limits", async () => {
      const verifier = createFirebaseTokenVerifier({
        fetchFn: async () =>
          new Response(JSON.stringify({keys: [authUserPublicJwk]}), {
            status: 200,
          }),
      });

      const studentToken = await signTestFirebaseJwt({admin: false});
      const adminToken = await signTestFirebaseJwt({admin: true});
      const staleAuthToken = await signTestFirebaseJwt({
        auth_time: Math.floor(Date.now() / 1000) - 1800,
      });

      const reqStudent = new Request("https://worker.example/api/moderation", {
        method: "POST",
        headers: {
          Authorization: `Bearer ${studentToken}`,
          "Content-Type": "application/json",
        },
        body: JSON.stringify({reportId: "r1"}),
      });

      const caller = await authenticateRequest(
        reqStudent,
        verifier,
        TEST_PROJECT_ID,
      );
      assert.equal(caller.uid, "student_uid_infra_1");
      assert.equal(caller.isAdmin, false);

      await assert.rejects(
        () =>
          authenticateRequest(reqStudent, verifier, TEST_PROJECT_ID, {
            requireAdmin: true,
          }),
        (err) => err instanceof WorkflowError && err.statusCode === 403,
      );

      const reqAdmin = new Request("https://worker.example/api/moderation", {
        method: "POST",
        headers: {Authorization: `Bearer ${adminToken}`},
      });
      const adminCaller = await authenticateRequest(
        reqAdmin,
        verifier,
        TEST_PROJECT_ID,
        {requireAdmin: true},
      );
      assert.equal(adminCaller.isAdmin, true);

      const reqStale = new Request("https://worker.example/api/account/delete", {
        method: "POST",
        headers: {Authorization: `Bearer ${staleAuthToken}`},
      });
      await assert.rejects(
        () =>
          authenticateRequest(reqStale, verifier, TEST_PROJECT_ID, {
            maxAuthAgeSeconds: 900,
          }),
        (err) => err instanceof WorkflowError && err.statusCode === 403,
      );

      const body = await parseJsonObjectBody(reqStudent);
      assert.equal(body.reportId, "r1");

      // In-memory mock Firestore store backing rate-limit transaction
      let rateDoc = null;
      let txSeq = 0;
      const rateFirestore = createFirestoreRestClient({
        projectId: TEST_PROJECT_ID,
        getAccessToken: async () => "mock-sa-token",
        fetchFn: async (url, init) => {
          if (url.endsWith(":beginTransaction")) {
            txSeq++;
            return new Response(JSON.stringify({transaction: `rt_${txSeq}`}), {
              status: 200,
            });
          }
          if (url.endsWith(":rollback")) {
            return new Response("{}", {status: 200});
          }
          if (url.includes("/_rateLimits/")) {
            if (!rateDoc) {
              return new Response("{}", {status: 404});
            }
            return new Response(
              JSON.stringify({
                name: `projects/${TEST_PROJECT_ID}/databases/(default)/documents/_rateLimits/student_uid_infra_1_submitClaim`,
                fields: {
                  windowStartMs: {integerValue: String(rateDoc.windowStartMs)},
                  count: {integerValue: String(rateDoc.count)},
                },
              }),
              {status: 200},
            );
          }
          if (url.endsWith(":commit")) {
            const payload = JSON.parse(init.body);
            const f = payload.writes[0].update.fields;
            rateDoc = {
              windowStartMs: f.windowStartMs
                ? Number(f.windowStartMs.integerValue)
                : rateDoc.windowStartMs,
              count: Number(f.count.integerValue),
            };
            return new Response(JSON.stringify({writeResults: [{}]}), {
              status: 200,
            });
          }
          return new Response("{}", {status: 404});
        },
      });

      const baseMs = 1_700_000_000_000;
      await enforceRateLimit(rateFirestore, "student_uid_infra_1", "submitClaim", 2, {
        nowMs: baseMs,
      });
      await enforceRateLimit(rateFirestore, "student_uid_infra_1", "submitClaim", 2, {
        nowMs: baseMs + 1000,
      });
      await assert.rejects(
        () =>
          enforceRateLimit(rateFirestore, "student_uid_infra_1", "submitClaim", 2, {
            nowMs: baseMs + 2000,
          }),
        (err) => err instanceof WorkflowError && err.statusCode === 429,
      );

      // Next 60s window resets counter cleanly
      await enforceRateLimit(rateFirestore, "student_uid_infra_1", "submitClaim", 2, {
        nowMs: baseMs + 61_000,
      });
      assert.equal(rateDoc.count, 1);
    });
  });
});
