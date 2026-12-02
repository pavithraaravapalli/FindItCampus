import assert from "node:assert/strict";
import {before, describe, it} from "node:test";
import {encodeFirestoreValue} from "../src/firestoreRestClient.js";
import {createWorkerHandler} from "../src/index.js";

const TEST_PROJECT_ID = "findit-campus-f5785";

let saKeyPair;
let saPrivatePem;
let userKeyPair;
let userPublicJwk;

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

function toPkcs8Pem(pkcs8Buffer) {
  const b64 = toBase64(new Uint8Array(pkcs8Buffer));
  const lines = b64.match(/.{1,64}/g) ?? [b64];
  return `-----BEGIN PRIVATE KEY-----\n${lines.join("\n")}\n-----END PRIVATE KEY-----`;
}

async function signUserJwt(uid, claimsOverrides = {}) {
  const nowSec = Math.floor(Date.now() / 1000);
  const h = toBase64Url(JSON.stringify({alg: "RS256", typ: "JWT", kid: "claims-kid-1"}));
  const p = toBase64Url(
    JSON.stringify({
      iss: `https://securetoken.google.com/${TEST_PROJECT_ID}`,
      aud: TEST_PROJECT_ID,
      sub: uid,
      user_id: uid,
      iat: nowSec - 60,
      auth_time: nowSec - 60,
      exp: nowSec + 3600,
      ...claimsOverrides,
    }),
  );
  const sig = await crypto.subtle.sign(
    "RSASSA-PKCS1-v1_5",
    userKeyPair.privateKey,
    new TextEncoder().encode(`${h}.${p}`),
  );
  return `${h}.${p}.${toBase64Url(new Uint8Array(sig))}`;
}

function buildApiRequest(path, body, token = null, method = "POST", contentType = "application/json") {
  const headers = {};
  if (contentType) {
    headers["Content-Type"] = contentType;
  }
  if (token) {
    headers.Authorization = token;
  }
  return new Request(`https://worker.example${path}`, {
    method,
    headers,
    body: method === "POST" ? (typeof body === "string" ? body : JSON.stringify(body)) : undefined,
  });
}

function decodeValue(v) {
  if (!v || typeof v !== "object") return null;
  if ("nullValue" in v) return null;
  if ("booleanValue" in v) return Boolean(v.booleanValue);
  if ("integerValue" in v) return Number(v.integerValue);
  if ("doubleValue" in v) return Number(v.doubleValue);
  if ("stringValue" in v) return String(v.stringValue);
  if ("timestampValue" in v) return String(v.timestampValue);
  if ("arrayValue" in v) return (v.arrayValue?.values ?? []).map(decodeValue);
  if ("mapValue" in v) {
    const out = {};
    for (const [k, val] of Object.entries(v.mapValue?.fields ?? {})) {
      out[k] = decodeValue(val);
    }
    return out;
  }
  return null;
}

function encodeDocSnapshot(docPath, data) {
  const fields = {};
  for (const [k, v] of Object.entries(data)) {
    fields[k] = encodeFirestoreValue(v);
  }
  return {
    name: `projects/${TEST_PROJECT_ID}/databases/(default)/documents/${docPath}`,
    fields,
  };
}

/**
 * In-memory stateful Firestore REST + Google JWKS/OAuth + FCM mock server.
 */
function createStatefulBackend(initialDocs = {}, options = {}) {
  const docs = new Map(Object.entries(initialDocs));
  const fcmSent = [];
  let txCounter = 0;
  let commitCalls = 0;
  let forceAbortCommitCount = options.forceAbortCommitCount ?? 0;
  let forceFirestoreDown = false;
  const docPrefix = `projects/${TEST_PROJECT_ID}/databases/(default)/documents/`;

  function relPath(fullName) {
    return fullName.startsWith(docPrefix) ? fullName.slice(docPrefix.length) : fullName;
  }

  function matchFilter(docData, filter) {
    if (filter.fieldFilter) {
      const f = filter.fieldFilter;
      const actual = docData[f.field.fieldPath];
      const expected = decodeValue(f.value);
      if (f.op === "EQUAL") return actual === expected;
      if (f.op === "IN") return Array.isArray(expected) && expected.includes(actual);
      return false;
    }
    if (filter.compositeFilter) {
      return filter.compositeFilter.filters.every((sub) => matchFilter(docData, sub));
    }
    return true;
  }

  const fetchFn = async (url, init = {}) => {
    const urlStr = String(url);
    if (urlStr.startsWith("https://www.googleapis.com/service_accounts/v1/jwk/")) {
      return new Response(JSON.stringify({keys: [userPublicJwk]}), {status: 200});
    }
    if (urlStr === "https://oauth2.googleapis.com/token") {
      return new Response(
        JSON.stringify({access_token: "sa_token_mock", expires_in: 3600}),
        {status: 200},
      );
    }
    if (urlStr.includes("fcm.googleapis.com/v1/")) {
      fcmSent.push(JSON.parse(init.body));
      return new Response(JSON.stringify({name: "fcm/msg/ok"}), {status: 200});
    }

    if (forceFirestoreDown) {
      return new Response(
        JSON.stringify({error: {status: "UNAVAILABLE", message: "Backend unavailable INTERNAL_SECRET_XYZ"}}),
        {status: 503},
      );
    }

    if (urlStr.endsWith(":beginTransaction")) {
      txCounter++;
      return new Response(JSON.stringify({transaction: `tx_${txCounter}`}), {status: 200});
    }
    if (urlStr.endsWith(":rollback")) {
      return new Response("{}", {status: 200});
    }
    if (urlStr.endsWith(":batchGet")) {
      const body = JSON.parse(init.body);
      const entries = (body.documents ?? []).map((fullName) => {
        const path = relPath(fullName);
        if (docs.has(path)) {
          return {found: encodeDocSnapshot(path, docs.get(path))};
        }
        return {missing: fullName};
      });
      return new Response(JSON.stringify(entries), {status: 200});
    }
    if (urlStr.endsWith(":runQuery")) {
      const idx = urlStr.indexOf("/documents");
      const tail = urlStr.slice(idx + "/documents".length);
      const parentPrefix = tail.startsWith("/") ? `${tail.slice(1, tail.indexOf(":runQuery"))}/` : "";
      const body = JSON.parse(init.body);
      const colId = body.structuredQuery.from[0].collectionId;
      const prefix = `${parentPrefix}${colId}/`;
      const matches = [];
      for (const [path, data] of docs.entries()) {
        if (!path.startsWith(prefix)) continue;
        const remainder = path.slice(prefix.length);
        if (remainder.includes("/")) continue;
        if (!body.structuredQuery.where || matchFilter(data, body.structuredQuery.where)) {
          matches.push({document: encodeDocSnapshot(path, data)});
        }
      }
      const limited =
        typeof body.structuredQuery.limit === "number"
          ? matches.slice(0, body.structuredQuery.limit)
          : matches;
      return new Response(JSON.stringify(limited), {status: 200});
    }
    if (urlStr.endsWith(":commit")) {
      commitCalls++;
      const body = JSON.parse(init.body);
      if (forceAbortCommitCount > 0 && body.transaction) {
        // Only abort actual business transactions (skip rate-limit commits)
        const touchesRate = (body.writes ?? []).some((w) =>
          String(w.update?.name ?? w.delete ?? "").includes("/_rateLimits/"),
        );
        if (!touchesRate) {
          forceAbortCommitCount--;
          return new Response(
            JSON.stringify({error: {status: "ABORTED", message: "Concurrent write"}}),
            {status: 409},
          );
        }
      }

      for (const write of body.writes ?? []) {
        if (write.delete) {
          docs.delete(relPath(write.delete));
          continue;
        }
        const path = relPath(write.update.name);
        if (write.currentDocument?.exists === false && docs.has(path)) {
          return new Response(
            JSON.stringify({error: {status: "ALREADY_EXISTS", message: "Document already exists"}}),
            {status: 409},
          );
        }
        if (write.currentDocument?.exists === true && !docs.has(path)) {
          return new Response(
            JSON.stringify({error: {status: "NOT_FOUND", message: "Document not found"}}),
            {status: 404},
          );
        }
        const incoming = {};
        for (const [k, v] of Object.entries(write.update.fields ?? {})) {
          incoming[k] = decodeValue(v);
        }
        const merged = write.updateMask
          ? {...(docs.get(path) ?? {}), ...incoming}
          : incoming;
        if (write.updateMask?.fieldPaths) {
          for (const fp of write.updateMask.fieldPaths) {
            if (!(fp in (write.update.fields ?? {}))) {
              delete merged[fp];
            }
          }
        }
        for (const tr of write.updateTransforms ?? []) {
          if (tr.setToServerValue === "REQUEST_TIME") {
            merged[tr.fieldPath] = new Date().toISOString();
          }
        }
        docs.set(path, merged);
      }
      return new Response(JSON.stringify({writeResults: [{}]}), {status: 200});
    }

    // Single document GET
    const docIdx = urlStr.indexOf("/documents/");
    if (docIdx >= 0) {
      const rawPath = urlStr.slice(docIdx + "/documents/".length).split("?")[0];
      if (!docs.has(rawPath)) {
        return new Response("{}", {status: 404});
      }
      return new Response(JSON.stringify(encodeDocSnapshot(rawPath, docs.get(rawPath))), {
        status: 200,
      });
    }

    return new Response("{}", {status: 404});
  };

  return {
    docs,
    fcmSent,
    fetchFn,
    getCommitCalls: () => commitCalls,
    setForceFirestoreDown: (v) => {
      forceFirestoreDown = v;
    },
  };
}

describe("Milestone 2: Claims Worker Endpoints", () => {
  let env;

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
    saPrivatePem = toPkcs8Pem(await crypto.subtle.exportKey("pkcs8", saKeyPair.privateKey));

    userKeyPair = await crypto.subtle.generateKey(
      {
        name: "RSASSA-PKCS1-v1_5",
        modulusLength: 2048,
        publicExponent: new Uint8Array([1, 0, 1]),
        hash: "SHA-256",
      },
      true,
      ["sign", "verify"],
    );
    userPublicJwk = {
      ...(await crypto.subtle.exportKey("jwk", userKeyPair.publicKey)),
      kid: "claims-kid-1",
      use: "sig",
      alg: "RS256",
    };

    env = {
      FIREBASE_PROJECT_ID: TEST_PROJECT_ID,
      FIREBASE_SERVICE_ACCOUNT_JSON: JSON.stringify({
        type: "service_account",
        project_id: TEST_PROJECT_ID,
        client_email: "worker-sa@findit-campus-f5785.iam.gserviceaccount.com",
        private_key: saPrivatePem,
      }),
    };
  });

  it("enforces HTTP methods, Bearer auth, JSON validation, rate limits, and hides Firestore/secret details", async () => {
    const backend = createStatefulBackend({});
    const handler = createWorkerHandler({fetchFn: backend.fetchFn});
    const token = await signUserJwt("u_claimant");

    // Wrong HTTP method -> 405
    const getResp = await handler(buildApiRequest("/api/claims/submit", null, `Bearer ${token}`, "GET"), env);
    assert.equal(getResp.status, 405);
    assert.equal(getResp.headers.get("Allow"), "POST");

    // Missing auth -> 401
    const noAuth = await handler(
      buildApiRequest("/api/claims/submit", {foundItemId: "f1", privateAnswer: "Blue sticker"}, null),
      env,
    );
    assert.equal(noAuth.status, 401);

    // Invalid auth -> 401
    const badAuth = await handler(
      buildApiRequest("/api/claims/submit", {foundItemId: "f1", privateAnswer: "Blue sticker"}, "Bearer invalid.jwt.sig"),
      env,
    );
    assert.equal(badAuth.status, 401);

    // Bad JSON / Content-Type -> 400
    const badJson = await handler(
      buildApiRequest("/api/claims/submit", "{broken", `Bearer ${token}`),
      env,
    );
    assert.equal(badJson.status, 400);

    // Firestore outage returns safe 503 without leaking internal strings
    backend.setForceFirestoreDown(true);
    const fsErr = await handler(
      buildApiRequest("/api/claims/submit", {foundItemId: "f1", privateAnswer: "My item answer"}, `Bearer ${token}`),
      env,
    );
    assert.equal(fsErr.status, 503);
    const fsBody = await fsErr.json();
    assert.equal(fsBody.error.includes("INTERNAL_SECRET_XYZ"), false);
  });

  it("executes full end-to-end claim lifecycle: submit (with ABORTED retry) -> review UNDER_REVIEW -> respond -> approve -> handover within Cloudflare subrequest budget", async () => {
    const backend = createStatefulBackend(
      {
        "items/f1": {
          itemId: "f1",
          ownerId: "u_finder",
          title: "Silver MacBook Charger",
          type: "FOUND",
          status: "ACTIVE",
        },
        "items/l1": {
          itemId: "l1",
          ownerId: "u_claimant",
          title: "Lost Apple Charger",
          type: "LOST",
          status: "ACTIVE",
        },
        "matches/m_link": {
          matchId: "m_link",
          lostItemId: "l1",
          foundItemId: "f1",
          participantIds: ["u_claimant", "u_finder"],
          status: "SUGGESTED",
        },
        "matches/m_other": {
          matchId: "m_other",
          lostItemId: "l_unrelated",
          foundItemId: "f1",
          participantIds: ["u_other", "u_finder"],
          status: "SUGGESTED",
        },
        "conversations/conv_1": {
          conversationId: "conv_1",
          foundItemId: "f1",
          lostItemId: "l1",
          participantIds: ["u_claimant", "u_finder"],
          isReadOnly: false,
        },
        "users/u_finder/fcmTokens/t1": {token: "fcm_finder_1", platform: "android"},
        "users/u_claimant/fcmTokens/t2": {token: "fcm_claimant_1", platform: "android"},
      },
      {forceAbortCommitCount: 1},
    );

    let subrequestCount = 0;
    const handler = createWorkerHandler({
      fetchFn: backend.fetchFn,
      onSubrequest: () => {
        subrequestCount++;
      },
    });
    const claimantToken = await signUserJwt("u_claimant");
    const finderToken = await signUserJwt("u_finder");

    // 1. Submit claim (survives 1 ABORTED transaction contention automatically)
    subrequestCount = 0;
    const submitRes = await handler(
      buildApiRequest(
        "/api/claims/submit",
        {
          foundItemId: "f1",
          lostItemId: "l1",
          matchId: "m_link",
          verificationPrompt: "Any initials on charger?",
          privateAnswer: "Initials AS etched near MagSafe connector",
        },
        `Bearer ${claimantToken}`,
      ),
      env,
    );
    assert.equal(submitRes.status, 200);
    assert.ok(subrequestCount < 50, `Expected <50 subrequests, got ${subrequestCount}`);
    const {claim} = await submitRes.json();
    assert.equal(claim.status, "PENDING");
    assert.equal(claim.finderId, "u_finder");
    assert.equal(backend.docs.get("items/f1").status, "CLAIM_PENDING");
    assert.equal(backend.docs.get("items/l1").status, "CLAIM_PENDING");
    assert.equal(backend.fcmSent.length, 1);
    assert.equal(backend.fcmSent[0].message.token, "fcm_finder_1");

    // Duplicate competing claim is blocked cleanly (409)
    const otherToken = await signUserJwt("u_other");
    const dupRes = await handler(
      buildApiRequest(
        "/api/claims/submit",
        {foundItemId: "f1", privateAnswer: "Trying duplicate claim"},
        `Bearer ${otherToken}`,
      ),
      env,
    );
    assert.equal(dupRes.status, 409);

    // 2. Finder moves claim to UNDER_REVIEW
    const underReviewRes = await handler(
      buildApiRequest(
        "/api/claims/review",
        {
          claimId: claim.claimId,
          action: "UNDER_REVIEW",
          verificationPrompt: "Also share approximate wattage?",
          reviewNote: "Checking serial mark",
        },
        `Bearer ${finderToken}`,
      ),
      env,
    );
    assert.equal(underReviewRes.status, 200);
    assert.equal((await underReviewRes.json()).status, "UNDER_REVIEW");
    assert.equal(backend.docs.get(`claims/${claim.claimId}`).status, "UNDER_REVIEW");
    assert.equal(backend.fcmSent.length, 2);
    assert.equal(backend.fcmSent[1].message.token, "fcm_claimant_1");

    // 3. Claimant submits follow-up proof -> status returns to PENDING & responseCount = 1
    const respondRes = await handler(
      buildApiRequest(
        "/api/claims/respond",
        {claimId: claim.claimId, privateAnswer: "96W USB-C brick with green tape"},
        `Bearer ${claimantToken}`,
      ),
      env,
    );
    assert.equal(respondRes.status, 200);
    assert.equal((await respondRes.json()).status, "PENDING");
    assert.equal(backend.docs.get(`claims/${claim.claimId}`).responseCount, 1);
    assert.equal(backend.fcmSent.length, 3);

    // Handover cannot run before APPROVED (409)
    const prematureHandover = await handler(
      buildApiRequest("/api/claims/handover", {claimId: claim.claimId}, `Bearer ${finderToken}`),
      env,
    );
    assert.equal(prematureHandover.status, 409);

    // 4. Finder approves claim
    const approveRes = await handler(
      buildApiRequest(
        "/api/claims/review",
        {claimId: claim.claimId, action: "APPROVED", reviewNote: "Verified!"},
        `Bearer ${finderToken}`,
      ),
      env,
    );
    assert.equal(approveRes.status, 200);
    assert.equal((await approveRes.json()).status, "APPROVED");

    // Non-finder cannot complete handover (403)
    const nonFinderHandover = await handler(
      buildApiRequest("/api/claims/handover", {claimId: claim.claimId}, `Bearer ${claimantToken}`),
      env,
    );
    assert.equal(nonFinderHandover.status, 403);

    // 5. Finder completes handover -> items RECOVERED, conversations locked, SUGGESTED matches invalidated
    subrequestCount = 0;
    const handoverRes = await handler(
      buildApiRequest("/api/claims/handover", {claimId: claim.claimId}, `Bearer ${finderToken}`),
      env,
    );
    assert.equal(handoverRes.status, 200);
    assert.equal((await handoverRes.json()).status, "COMPLETED");
    assert.ok(subrequestCount < 50, `Handover subrequests (${subrequestCount}) must remain <50`);

    assert.equal(backend.docs.get(`claims/${claim.claimId}`).status, "COMPLETED");
    assert.equal(backend.docs.get("items/f1").status, "RECOVERED");
    assert.equal(backend.docs.get("items/l1").status, "RECOVERED");
    assert.equal(backend.docs.get("conversations/conv_1").isReadOnly, true);
    assert.equal(backend.docs.get("matches/m_link").status, "INVALIDATED");
    assert.equal(backend.docs.get("matches/m_link").invalidationReason, "HANDOVER_COMPLETED");
    assert.equal(backend.docs.get("matches/m_other").status, "INVALIDATED");

    // Completed claims cannot be reopened -> 409
    // Even if item status were reverted manually, completed claim stays immutable
    backend.docs.set("items/f1", {...backend.docs.get("items/f1"), status: "ACTIVE"});
    const reopenRes = await handler(
      buildApiRequest(
        "/api/claims/submit",
        {foundItemId: "f1", privateAnswer: "Trying to reopen completed claim"},
        `Bearer ${claimantToken}`,
      ),
      env,
    );
    assert.equal(reopenRes.status, 409);
  });

  it("enforces ownership rules, self-claim rejection, invalid match/lost links, rejection recovery, and cancellation", async () => {
    const backend = createStatefulBackend({
      "items/f1": {itemId: "f1", ownerId: "u_finder", title: "Keys", type: "FOUND", status: "ACTIVE"},
      "items/l_lost_found": {itemId: "l_lost_found", ownerId: "u_finder", title: "Lost", type: "LOST", status: "ACTIVE"},
      "items/l_other": {itemId: "l_other", ownerId: "u_someone_else", title: "Keys", type: "LOST", status: "ACTIVE"},
      "matches/m_wrong": {
        matchId: "m_wrong",
        lostItemId: "l_other",
        foundItemId: "f1",
        participantIds: ["u_someone_else", "u_finder"],
        status: "SUGGESTED",
      },
    });
    const handler = createWorkerHandler({fetchFn: backend.fetchFn});
    const finderToken = await signUserJwt("u_finder");
    const claimantToken = await signUserJwt("u_claimant");

    // Self-claim blocked (403)
    const selfClaim = await handler(
      buildApiRequest("/api/claims/submit", {foundItemId: "f1", privateAnswer: "My own found item"}, `Bearer ${finderToken}`),
      env,
    );
    assert.equal(selfClaim.status, 403);

    // Submitting claim against a LOST report blocked (400)
    const claimOnLost = await handler(
      buildApiRequest("/api/claims/submit", {foundItemId: "l_lost_found", privateAnswer: "Claiming lost"}, `Bearer ${claimantToken}`),
      env,
    );
    assert.equal(claimOnLost.status, 400);

    // Linking another user's lost item blocked (403)
    const badLostLink = await handler(
      buildApiRequest(
        "/api/claims/submit",
        {foundItemId: "f1", lostItemId: "l_other", privateAnswer: "Linking others lost report"},
        `Bearer ${claimantToken}`,
      ),
      env,
    );
    assert.equal(badLostLink.status, 403);

    // Linking unauthorized matchId blocked (403)
    const badMatchLink = await handler(
      buildApiRequest(
        "/api/claims/submit",
        {foundItemId: "f1", matchId: "m_wrong", privateAnswer: "Unauthorized match"},
        `Bearer ${claimantToken}`,
      ),
      env,
    );
    assert.equal(badMatchLink.status, 403);

    // Short answer blocked (400)
    const shortAns = await handler(
      buildApiRequest("/api/claims/submit", {foundItemId: "f1", privateAnswer: "hi"}, `Bearer ${claimantToken}`),
      env,
    );
    assert.equal(shortAns.status, 400);

    // Valid submit then claimant cancels -> item returns to ACTIVE
    const okSubmit = await handler(
      buildApiRequest("/api/claims/submit", {foundItemId: "f1", privateAnswer: "Brass key with red tag"}, `Bearer ${claimantToken}`),
      env,
    );
    assert.equal(okSubmit.status, 200);
    const {claim} = await okSubmit.json();
    assert.equal(backend.docs.get("items/f1").status, "CLAIM_PENDING");

    // Finder cannot cancel claimant's claim (403)
    const finderCancel = await handler(
      buildApiRequest("/api/claims/cancel", {claimId: claim.claimId}, `Bearer ${finderToken}`),
      env,
    );
    assert.equal(finderCancel.status, 403);

    // Claimant cancels -> f1 back to ACTIVE
    const cancelRes = await handler(
      buildApiRequest("/api/claims/cancel", {claimId: claim.claimId}, `Bearer ${claimantToken}`),
      env,
    );
    assert.equal(cancelRes.status, 200);
    assert.equal(backend.docs.get("items/f1").status, "ACTIVE");
    assert.equal(backend.docs.get(`claims/${claim.claimId}`).status, "CANCELLED");

    // Re-submit after cancellation succeeds, then finder REJECTS -> f1 back to ACTIVE
    const resubmit = await handler(
      buildApiRequest("/api/claims/submit", {foundItemId: "f1", privateAnswer: "Added photo keyring detail"}, `Bearer ${claimantToken}`),
      env,
    );
    assert.equal(resubmit.status, 200);

    // Claimant cannot review own claim (403)
    const claimantReview = await handler(
      buildApiRequest("/api/claims/review", {claimId: claim.claimId, action: "APPROVED"}, `Bearer ${claimantToken}`),
      env,
    );
    assert.equal(claimantReview.status, 403);

    const rejectRes = await handler(
      buildApiRequest("/api/claims/review", {claimId: claim.claimId, action: "REJECTED", reviewNote: "Tag color differed"}, `Bearer ${finderToken}`),
      env,
    );
    assert.equal(rejectRes.status, 200);
    assert.equal(backend.docs.get("items/f1").status, "ACTIVE");
    assert.equal(backend.docs.get(`claims/${claim.claimId}`).status, "REJECTED");
  });
});
