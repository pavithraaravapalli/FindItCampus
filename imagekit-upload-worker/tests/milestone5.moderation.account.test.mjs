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
  const h = toBase64Url(JSON.stringify({alg: "RS256", typ: "JWT", kid: "mod-kid-1"}));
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

function buildApiRequest(path, body, token = null, method = "POST") {
  const headers = {"Content-Type": "application/json"};
  if (token) {
    headers.Authorization = token;
  }
  return new Request(`https://worker.example${path}`, {
    method,
    headers,
    body: JSON.stringify(body),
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

function createStatefulModerationAccountBackend(initialDocs = {}) {
  const docs = new Map(Object.entries(initialDocs));
  const fcmSent = [];
  let txSeq = 0;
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
      if (f.op === "ARRAY_CONTAINS") return Array.isArray(actual) && actual.includes(expected);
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
        JSON.stringify({access_token: "sa_mod_token", expires_in: 3600}),
        {status: 200},
      );
    }
    if (urlStr.includes("fcm.googleapis.com/v1/")) {
      fcmSent.push(JSON.parse(init.body));
      return new Response(JSON.stringify({name: "fcm/mod/ok"}), {status: 200});
    }
    if (urlStr.endsWith(":beginTransaction")) {
      txSeq++;
      return new Response(JSON.stringify({transaction: `m5tx_${txSeq}`}), {status: 200});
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
      const out = [];
      for (const [path, data] of docs.entries()) {
        if (!path.startsWith(prefix)) continue;
        if (path.slice(prefix.length).includes("/")) continue;
        if (!body.structuredQuery.where || matchFilter(data, body.structuredQuery.where)) {
          out.push({path, doc: encodeDocSnapshot(path, data)});
        }
      }
      const orderBy = body.structuredQuery.orderBy ?? [];
      if (orderBy.some((o) => o?.field?.fieldPath === "__name__")) {
        out.sort((a, b) => a.path.localeCompare(b.path));
      }
      let sliced = out;
      const startRef = body.structuredQuery.startAt?.values?.[0]?.referenceValue;
      if (startRef) {
        const startRel = relPath(startRef);
        const before = body.structuredQuery.startAt?.before === true;
        sliced = out.filter((entry) => (before ? entry.path >= startRel : entry.path > startRel));
      }
      const limited =
        typeof body.structuredQuery.limit === "number"
          ? sliced.slice(0, body.structuredQuery.limit)
          : sliced;
      return new Response(
        JSON.stringify(limited.map((entry) => ({document: entry.doc}))),
        {status: 200},
      );
    }
    if (urlStr.endsWith(":commit")) {
      const body = JSON.parse(init.body);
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
        const incoming = {};
        for (const [k, v] of Object.entries(write.update.fields ?? {})) {
          incoming[k] = decodeValue(v);
        }
        const merged = write.updateMask ? {...(docs.get(path) ?? {}), ...incoming} : incoming;
        if (Array.isArray(write.updateMask?.fieldPaths)) {
          for (const maskedField of write.updateMask.fieldPaths) {
            if (
              !(maskedField in incoming) &&
              !write.updateTransforms?.some((t) => t.fieldPath === maskedField)
            ) {
              delete merged[maskedField];
            }
          }
        }
        for (const tr of write.updateTransforms ?? []) {
          if (tr.setToServerValue === "REQUEST_TIME") {
            merged[tr.fieldPath] = new Date().toISOString();
          } else if (tr.appendMissingElements) {
            const arr = Array.isArray(merged[tr.fieldPath]) ? [...merged[tr.fieldPath]] : [];
            for (const el of tr.appendMissingElements.values ?? []) {
              const decoded = decodeValue(el);
              if (!arr.includes(decoded)) arr.push(decoded);
            }
            merged[tr.fieldPath] = arr;
          } else if (tr.removeAllFromArray) {
            const toRemove = new Set((tr.removeAllFromArray.values ?? []).map(decodeValue));
            const arr = Array.isArray(merged[tr.fieldPath]) ? merged[tr.fieldPath] : [];
            merged[tr.fieldPath] = arr.filter((el) => !toRemove.has(el));
          }
        }
        docs.set(path, merged);
      }
      return new Response(JSON.stringify({writeResults: [{}]}), {status: 200});
    }

    const docIdx = urlStr.indexOf("/documents/");
    if (docIdx >= 0) {
      const rawPath = urlStr.slice(docIdx + "/documents/".length).split("?")[0];
      if (!docs.has(rawPath)) {
        return new Response("{}", {status: 404});
      }
      return new Response(JSON.stringify(encodeDocSnapshot(rawPath, docs.get(rawPath))), {status: 200});
    }
    return new Response("{}", {status: 404});
  };

  return {docs, fcmSent, fetchFn};
}

describe("Milestone 5: Moderation, Help Desk & Account Deletion Worker Endpoints", () => {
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
      kid: "mod-kid-1",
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

  it("enforces admin custom claim on POST /api/moderation/report and handles DISMISS, HIDE_ITEM & RESTRICT_CHAT", async () => {
    const backend = createStatefulModerationAccountBackend({
      "items/bad_item": {itemId: "bad_item", ownerId: "u_bad", title: "Scam", status: "ACTIVE"},
      "matches/m_bad": {
        matchId: "m_bad",
        lostItemId: "bad_item",
        foundItemId: "other",
        participantIds: ["u_bad", "u_good"],
        status: "SUGGESTED",
      },
      "conversations/conv_bad": {
        conversationId: "conv_bad",
        lostItemId: "bad_item",
        participantIds: ["u_bad", "u_good"],
        isReadOnly: false,
      },
      "conversations/conv_harass": {
        conversationId: "conv_harass",
        participantIds: ["u_bad", "u_good"],
        isReadOnly: false,
      },
      "abuseReports/rep_item": {
        reportId: "rep_item",
        reporterId: "u_reporter",
        targetType: "ITEM",
        targetId: "bad_item",
        status: "OPEN",
      },
      "abuseReports/rep_chat": {
        reportId: "rep_chat",
        reporterId: "u_reporter",
        targetType: "CHAT",
        targetId: "conv_harass",
        status: "OPEN",
      },
      "abuseReports/rep_dismiss": {
        reportId: "rep_dismiss",
        reporterId: "u_reporter",
        targetType: "CLAIM",
        targetId: "c1",
        status: "OPEN",
      },
      "users/u_reporter/fcmTokens/t1": {token: "fcm_rep_1"},
    });

    const handler = createWorkerHandler({fetchFn: backend.fetchFn});
    const studentToken = await signUserJwt("u_student", {admin: false});
    const adminToken = await signUserJwt("u_admin", {admin: true});

    // Ordinary student rejected -> 403
    assert.equal(
      (
        await handler(
          buildApiRequest("/api/moderation/report", {reportId: "rep_item", action: "HIDE_ITEM"}, `Bearer ${studentToken}`),
          env,
        )
      ).status,
      403,
    );

    // Invalid action -> 400
    assert.equal(
      (
        await handler(
          buildApiRequest("/api/moderation/report", {reportId: "rep_item", action: "DELETE_EVERYTHING"}, `Bearer ${adminToken}`),
          env,
        )
      ).status,
      400,
    );

    // HIDE_ITEM archives item, invalidates SUGGESTED match, locks conversation, marks RESOLVED, notifies reporter
    const hideRes = await handler(
      buildApiRequest(
        "/api/moderation/report",
        {reportId: "rep_item", action: "HIDE_ITEM", moderatorNote: "Confirmed phishing"},
        `Bearer ${adminToken}`,
      ),
      env,
    );
    assert.equal(hideRes.status, 200);
    assert.equal((await hideRes.json()).status, "RESOLVED");
    assert.equal(backend.docs.get("items/bad_item").status, "ARCHIVED");
    assert.equal(backend.docs.get("matches/m_bad").status, "INVALIDATED");
    assert.equal(backend.docs.get("matches/m_bad").invalidationReason, "MODERATED");
    assert.equal(backend.docs.get("conversations/conv_bad").isReadOnly, true);
    assert.equal(backend.docs.get("abuseReports/rep_item").moderatedBy, "u_admin");

    // RESTRICT_CHAT locks target chat
    const restrictRes = await handler(
      buildApiRequest(
        "/api/moderation/report",
        {reportId: "rep_chat", action: "RESTRICT_CHAT"},
        `Bearer ${adminToken}`,
      ),
      env,
    );
    assert.equal(restrictRes.status, 200);
    assert.equal(backend.docs.get("conversations/conv_harass").isReadOnly, true);
    assert.equal(backend.docs.get("abuseReports/rep_chat").status, "RESOLVED");

    // DISMISS marks report DISMISSED
    const dismissRes = await handler(
      buildApiRequest(
        "/api/moderation/report",
        {reportId: "rep_dismiss", action: "DISMISS"},
        `Bearer ${adminToken}`,
      ),
      env,
    );
    assert.equal(dismissRes.status, 200);
    assert.equal((await dismissRes.json()).status, "DISMISSED");
    assert.equal(backend.fcmSent.length, 3);
  });

  it("enforces admin claim and non-placeholder validation on POST /api/admin/helpdesk", async () => {
    const backend = createStatefulModerationAccountBackend({});
    const handler = createWorkerHandler({fetchFn: backend.fetchFn});
    const studentToken = await signUserJwt("u_student", {admin: false});
    const adminToken = await signUserJwt("u_admin", {admin: true});

    const validConfig = {
      officeName: "LPU Central Lost & Found Desk",
      officeLocation: "Block 32 Ground Floor, Room 104",
      officeHours: "Mon-Sat 9:00 AM - 5:30 PM",
      supportEmail: "lostfound@lpu.co.in",
      supportPhone: "+91 1824 517000",
    };

    // Non-admin -> 403
    assert.equal(
      (await handler(buildApiRequest("/api/admin/helpdesk", validConfig, `Bearer ${studentToken}`), env)).status,
      403,
    );

    // Placeholders rejected -> 400
    for (const placeholder of ["TBD", "N/A", "Not configured yet", "placeholder"]) {
      const badRes = await handler(
        buildApiRequest("/api/admin/helpdesk", {...validConfig, officeLocation: placeholder}, `Bearer ${adminToken}`),
        env,
      );
      assert.equal(badRes.status, 400);
    }

    // Invalid email/phone rejected -> 400
    assert.equal(
      (
        await handler(
          buildApiRequest("/api/admin/helpdesk", {...validConfig, supportEmail: "not-an-email"}, `Bearer ${adminToken}`),
          env,
        )
      ).status,
      400,
    );
    assert.equal(
      (
        await handler(
          buildApiRequest("/api/admin/helpdesk", {...validConfig, supportPhone: "123"}, `Bearer ${adminToken}`),
          env,
        )
      ).status,
      400,
    );

    // Valid admin save writes campusHelpDesk/config cleanly
    const okRes = await handler(
      buildApiRequest("/api/admin/helpdesk", validConfig, `Bearer ${adminToken}`),
      env,
    );
    assert.equal(okRes.status, 200);
    const saved = backend.docs.get("campusHelpDesk/config");
    assert.equal(saved.officeName, validConfig.officeName);
    assert.equal(saved.updatedBy, "u_admin");
  });

  it("enforces recent auth_time on POST /api/account/delete, restores partner items, supports bounded multi-pass resumption, and protects other users' data", async () => {
    const initialDocs = {
      "users/u_del": {uid: "u_del", fullName: "Deleting User", email: "del@lpu.in"},
      "users/u_del/fcmTokens/tok1": {token: "fcm_del"},
      "users/u_del/preferences/notifications": {claimsEnabled: true},
      "users/u_del/notifications/n1": {notificationId: "n1", title: "Hi"},
      "items/own_item_1": {itemId: "own_item_1", ownerId: "u_del", title: "Owned Watch"},
      "items/own_item_1/recoveryEvents/e1": {eventId: "e1", itemId: "own_item_1"},
      "itemEmbeddings/own_item_1": {itemId: "own_item_1", ownerId: "u_del"},
      // Partner's item that u_del had an active claim on -> must revert to ACTIVE and stay intact
      "items/partner_found": {itemId: "partner_found", ownerId: "u_partner", title: "Partner Keys", status: "CLAIM_PENDING"},
      "items/other_unrelated": {itemId: "other_unrelated", ownerId: "u_other", title: "Untouched"},
      "claims/c_by_del": {
        claimId: "c_by_del",
        foundItemId: "partner_found",
        claimantId: "u_del",
        finderId: "u_partner",
        status: "PENDING",
      },
      "matches/m_del": {
        matchId: "m_del",
        lostItemId: "own_item_1",
        foundItemId: "partner_found",
        participantIds: ["u_del", "u_partner"],
        status: "SUGGESTED",
      },
      // Multi-participant conv -> locked & uid removed
      "conversations/conv_shared": {
        conversationId: "conv_shared",
        participantIds: ["u_del", "u_partner"],
        isReadOnly: false,
      },
      // Single-participant conv -> deleted with messages
      "conversations/conv_solo": {
        conversationId: "conv_solo",
        participantIds: ["u_del"],
        isReadOnly: false,
      },
      "conversations/conv_solo/messages/msg1": {messageId: "msg1", text: "note"},
      "abuseReports/rep_by_del": {reportId: "rep_by_del", reporterId: "u_del", targetId: "x"},
      "abuseReports/rep_by_other": {reportId: "rep_by_other", reporterId: "u_other", targetId: "y"},
      "users/u_partner/fcmTokens/tp": {token: "fcm_partner"},
    };

    // Add 90 notifications so total > ACCOUNT_DELETE_MAX_BATCH_DOCS (40) -> triggers multi-pass bounded batching!
    for (let i = 2; i <= 90; i++) {
      initialDocs[`users/u_del/notifications/n_${i}`] = {notificationId: `n_${i}`, title: `Alert ${i}`};
    }

    const backend = createStatefulModerationAccountBackend(initialDocs);
    let subrequests = 0;
    const handler = createWorkerHandler({
      fetchFn: backend.fetchFn,
      onSubrequest: () => {
        subrequests++;
      },
    });

    // Stale auth_time (>900s) rejected -> 403
    const staleToken = await signUserJwt("u_del", {
      auth_time: Math.floor(Date.now() / 1000) - 1800,
    });
    assert.equal(
      (await handler(buildApiRequest("/api/account/delete", {}, `Bearer ${staleToken}`), env)).status,
      403,
    );

    const freshToken = await signUserJwt("u_del");

    // Pass 1: deletes first bounded batch cleanly (<50 subrequests), restores partner item, leaves users/u_del intact because hasMore = true
    subrequests = 0;
    const pass1 = await handler(
      buildApiRequest("/api/account/delete", {}, `Bearer ${freshToken}`),
      env,
    );
    assert.equal(pass1.status, 200);
    assert.ok(subrequests < 50, `Pass 1 subrequests (${subrequests}) must stay < 50`);
    const body1 = await pass1.json();
    assert.equal(body1.deleted, false);
    assert.equal(body1.hasMore, true);
    assert.equal(backend.docs.has("users/u_del"), true);
    assert.equal(backend.docs.get("items/partner_found").status, "ACTIVE");
    assert.equal(backend.docs.has("items/other_unrelated"), true);
    assert.equal(backend.docs.has("abuseReports/rep_by_other"), true);
    assert.equal(backend.docs.get("conversations/conv_shared").isReadOnly, true);
    assert.deepEqual(backend.docs.get("conversations/conv_shared").participantIds, ["u_partner"]);
    assert.equal(backend.docs.has("conversations/conv_solo"), false);

    // Loop until deleted === true (multi-pass resumable cleanup)
    let passCount = 1;
    let finalBody = body1;
    while (!finalBody.deleted && passCount < 6) {
      subrequests = 0;
      const nextRes = await handler(
        buildApiRequest("/api/account/delete", {}, `Bearer ${freshToken}`),
        env,
      );
      assert.equal(nextRes.status, 200);
      assert.ok(subrequests < 50, `Pass ${passCount + 1} subrequests (${subrequests}) must stay < 50`);
      finalBody = await nextRes.json();
      passCount++;
    }

    assert.equal(finalBody.deleted, true);
    assert.equal(finalBody.hasMore, false);
    assert.equal(backend.docs.has("users/u_del"), false);
    assert.equal(backend.docs.has("items/own_item_1"), false);
    assert.equal(backend.docs.has("itemEmbeddings/own_item_1"), false);
    assert.equal(backend.docs.has("claims/c_by_del"), false);
    assert.equal(backend.docs.has("matches/m_del"), false);
    assert.equal(backend.docs.has("abuseReports/rep_by_del"), false);

    // Other user's data remains untouched
    assert.equal(backend.docs.has("items/other_unrelated"), true);
    assert.equal(backend.docs.has("items/partner_found"), true);
    assert.equal(backend.docs.has("abuseReports/rep_by_other"), true);

    // Idempotent retry when already deleted returns cleanly with deleted: true
    const retryRes = await handler(
      buildApiRequest("/api/account/delete", {}, `Bearer ${freshToken}`),
      env,
    );
    assert.equal(retryRes.status, 200);
    assert.equal((await retryRes.json()).deleted, true);
  });

  it("persists and completes all partner claim recovery events and notifications beyond 4 without duplicates on retry", async () => {
    const initialDocs = {
      "users/u_del_many": {uid: "u_del_many", fullName: "Heavy Claimant"},
    };
    for (let i = 1; i <= 6; i++) {
      initialDocs[`items/partner_item_${i}`] = {
        itemId: `partner_item_${i}`,
        ownerId: `u_partner_${i}`,
        title: `Partner Item ${i}`,
        status: "CLAIM_PENDING",
      };
      initialDocs[`claims/claim_${i}`] = {
        claimId: `claim_${i}`,
        foundItemId: `partner_item_${i}`,
        claimantId: "u_del_many",
        finderId: `u_partner_${i}`,
        status: "PENDING",
      };
      initialDocs[`users/u_partner_${i}/fcmTokens/t_${i}`] = {token: `fcm_partner_${i}`};
    }

    const backend = createStatefulModerationAccountBackend(initialDocs);
    let failSecondEffectNotificationOnce = true;
    const wrappedFetch = async (url, init = {}) => {
      const urlStr = String(url);
      // Inject transient Firestore 503 on notification write for partner_2 during Pass 1
      if (
        failSecondEffectNotificationOnce &&
        urlStr.endsWith(":commit") &&
        typeof init.body === "string" &&
        init.body.includes("users/u_partner_2/notifications/")
      ) {
        failSecondEffectNotificationOnce = false;
        return new Response(
          JSON.stringify({error: {status: "UNAVAILABLE", message: "Transient Firestore error"}}),
          {status: 503},
        );
      }
      return backend.fetchFn(url, init);
    };

    let subrequests = 0;
    const handler = createWorkerHandler({
      fetchFn: wrappedFetch,
      onSubrequest: () => {
        subrequests++;
      },
    });
    const token = await signUserJwt("u_del_many");

    // Attempt 1 fails mid-way on effect #2 notification after restoring all 6 partner items & storing all 6 effects durably
    const failedPass = await handler(
      buildApiRequest("/api/account/delete", {}, `Bearer ${token}`),
      env,
    );
    assert.equal(failedPass.status, 503);
    assert.equal(backend.docs.has("users/u_del_many"), true);
    for (let i = 1; i <= 6; i++) {
      assert.equal(backend.docs.get(`items/partner_item_${i}`).status, "ACTIVE");
      assert.equal(backend.docs.has(`claims/claim_${i}`), false);
    }
    // Effect #1 was cleared from pending queue; #2..#6 remain durable
    const pendingAfterFail = Array.from(backend.docs.keys()).filter((k) =>
      k.startsWith("users/u_del_many/_pendingDeletionEffects/"),
    );
    assert.equal(pendingAfterFail.length, 5);

    // Retry loops cleanly across bounded passes within < 50 subrequests until deleted=true
    let finalBody = {deleted: false, hasMore: true};
    let attempts = 0;
    while (!finalBody.deleted && attempts < 5) {
      subrequests = 0;
      const res = await handler(
        buildApiRequest("/api/account/delete", {}, `Bearer ${token}`),
        env,
      );
      assert.equal(res.status, 200);
      assert.ok(subrequests < 50, `Pass subrequests (${subrequests}) must stay < 50`);
      finalBody = await res.json();
      attempts++;
    }

    assert.equal(finalBody.deleted, true);
    assert.equal(finalBody.hasMore, false);
    assert.equal(backend.docs.has("users/u_del_many"), false);

    // Every single one of the 6 partner items got exactly 1 recovery event & each partner got exactly 1 notification (no duplicates)
    for (let i = 1; i <= 6; i++) {
      const itemEvents = Array.from(backend.docs.keys()).filter((k) =>
        k.startsWith(`items/partner_item_${i}/recoveryEvents/`),
      );
      const partnerNotifs = Array.from(backend.docs.keys()).filter((k) =>
        k.startsWith(`users/u_partner_${i}/notifications/`),
      );
      assert.equal(itemEvents.length, 1, `partner_item_${i} must have exactly 1 recovery event`);
      assert.equal(partnerNotifs.length, 1, `u_partner_${i} must have exactly 1 notification`);
    }
    assert.equal(backend.fcmSent.length, 6);
  });

  it("rejects empty moderation targetId for HIDE_ITEM/RESTRICT_CHAT and handles bounded multi-pass item cleanup", async () => {
    const initialDocs = {
      "abuseReports/rep_empty_item": {
        reportId: "rep_empty_item",
        reporterId: "u_rep",
        targetType: "ITEM",
        targetId: "",
        status: "OPEN",
      },
      "abuseReports/rep_empty_chat": {
        reportId: "rep_empty_chat",
        reporterId: "u_rep",
        targetType: "CHAT",
        targetId: "   ",
        status: "OPEN",
      },
      "items/big_bad_item": {
        itemId: "big_bad_item",
        ownerId: "u_bad",
        title: "Spam Blast",
        status: "ACTIVE",
      },
      "abuseReports/rep_big_item": {
        reportId: "rep_big_item",
        reporterId: "u_rep",
        targetType: "ITEM",
        targetId: "big_bad_item",
        status: "OPEN",
      },
      "users/u_rep/fcmTokens/t_rep": {token: "fcm_rep"},
    };
    for (let i = 1; i <= 12; i++) {
      const num = String(i).padStart(2, "0");
      initialDocs[`matches/m_big_${num}`] = {
        matchId: `m_big_${num}`,
        lostItemId: "big_bad_item",
        foundItemId: `other_${num}`,
        participantIds: ["u_bad", `u_v_${num}`],
        status: "SUGGESTED",
      };
    }
    for (let i = 1; i <= 8; i++) {
      const num = String(i).padStart(2, "0");
      initialDocs[`conversations/c_big_${num}`] = {
        conversationId: `c_big_${num}`,
        foundItemId: "big_bad_item",
        participantIds: ["u_bad", `u_c_${num}`],
        isReadOnly: false,
      };
    }

    const backend = createStatefulModerationAccountBackend(initialDocs);
    let subrequests = 0;
    const handler = createWorkerHandler({
      fetchFn: backend.fetchFn,
      onSubrequest: () => {
        subrequests++;
      },
      moderationPageLimit: 4,
      moderationMaxWritesPerPass: 6,
    });
    const adminToken = await signUserJwt("u_admin", {admin: true});

    // Empty targetId rejected with 400
    assert.equal(
      (
        await handler(
          buildApiRequest("/api/moderation/report", {reportId: "rep_empty_item", action: "HIDE_ITEM"}, `Bearer ${adminToken}`),
          env,
        )
      ).status,
      400,
    );
    assert.equal(
      (
        await handler(
          buildApiRequest("/api/moderation/report", {reportId: "rep_empty_chat", action: "RESTRICT_CHAT"}, `Bearer ${adminToken}`),
          env,
        )
      ).status,
      400,
    );
    assert.equal(backend.docs.get("abuseReports/rep_empty_item").status, "OPEN");
    assert.equal(backend.docs.get("abuseReports/rep_empty_chat").status, "OPEN");

    // Large item cleanup executes bounded passes across 12 matches + 8 conversations until hasMore=false
    subrequests = 0;
    const pass1 = await handler(
      buildApiRequest(
        "/api/moderation/report",
        {reportId: "rep_big_item", action: "HIDE_ITEM", moderatorNote: "Spam campaign"},
        `Bearer ${adminToken}`,
      ),
      env,
    );
    assert.equal(pass1.status, 200);
    assert.ok(subrequests < 50);
    const body1 = await pass1.json();
    assert.equal(body1.hasMore, true);
    assert.equal(backend.docs.get("items/big_bad_item").status, "ARCHIVED");
    assert.equal(backend.docs.get("abuseReports/rep_big_item").status, "OPEN");
    assert.equal(backend.fcmSent.length, 0);

    let lastBody = body1;
    let passes = 1;
    while (lastBody.hasMore && passes < 10) {
      subrequests = 0;
      const nextRes = await handler(
        buildApiRequest(
          "/api/moderation/report",
          {reportId: "rep_big_item", action: "HIDE_ITEM", moderatorNote: "Spam campaign"},
          `Bearer ${adminToken}`,
        ),
        env,
      );
      assert.equal(nextRes.status, 200);
      assert.ok(subrequests < 50, `Moderation pass ${passes + 1} subrequests (${subrequests}) must stay < 50`);
      lastBody = await nextRes.json();
      passes++;
    }

    assert.equal(lastBody.hasMore, false);
    assert.equal(lastBody.status, "RESOLVED");
    assert.equal(backend.docs.get("abuseReports/rep_big_item").status, "RESOLVED");
    assert.equal(backend.docs.get("abuseReports/rep_big_item").cleanupCursors, undefined);

    for (let i = 1; i <= 12; i++) {
      const num = String(i).padStart(2, "0");
      assert.equal(backend.docs.get(`matches/m_big_${num}`).status, "INVALIDATED");
      assert.equal(backend.docs.get(`matches/m_big_${num}`).invalidationReason, "MODERATED");
    }
    for (let i = 1; i <= 8; i++) {
      const num = String(i).padStart(2, "0");
      assert.equal(backend.docs.get(`conversations/c_big_${num}`).isReadOnly, true);
    }

    // Single archival recovery event & single reporter notification despite multiple passes
    const archiveEvents = Array.from(backend.docs.keys()).filter((k) =>
      k.startsWith("items/big_bad_item/recoveryEvents/"),
    );
    const repNotifs = Array.from(backend.docs.keys()).filter((k) =>
      k.startsWith("users/u_rep/notifications/"),
    );
    assert.equal(archiveEvents.length, 1);
    assert.equal(repNotifs.length, 1);
    assert.equal(backend.fcmSent.length, 1);
  });
});
