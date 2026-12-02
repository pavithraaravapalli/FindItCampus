import assert from "node:assert/strict";
import {before, describe, it} from "node:test";
import {createConversationId} from "../src/chatHandlers.js";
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

async function signUserJwt(uid) {
  const nowSec = Math.floor(Date.now() / 1000);
  const h = toBase64Url(JSON.stringify({alg: "RS256", typ: "JWT", kid: "chat-kid-1"}));
  const p = toBase64Url(
    JSON.stringify({
      iss: `https://securetoken.google.com/${TEST_PROJECT_ID}`,
      aud: TEST_PROJECT_ID,
      sub: uid,
      user_id: uid,
      iat: nowSec - 60,
      auth_time: nowSec - 60,
      exp: nowSec + 3600,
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
    body: method === "POST" ? JSON.stringify(body) : undefined,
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

function createStatefulChatBackend(initialDocs = {}) {
  const docs = new Map(Object.entries(initialDocs));
  const fcmSent = [];
  let txSeq = 0;
  let failPrefReads = false;
  let failFcmOnce = false;
  let simulateRaceCreate = false;
  const docPrefix = `projects/${TEST_PROJECT_ID}/databases/(default)/documents/`;

  function relPath(fullName) {
    return fullName.startsWith(docPrefix) ? fullName.slice(docPrefix.length) : fullName;
  }

  const fetchFn = async (url, init = {}) => {
    const urlStr = String(url);
    if (urlStr.startsWith("https://www.googleapis.com/service_accounts/v1/jwk/")) {
      return new Response(JSON.stringify({keys: [userPublicJwk]}), {status: 200});
    }
    if (urlStr === "https://oauth2.googleapis.com/token") {
      return new Response(
        JSON.stringify({access_token: "sa_chat_token", expires_in: 3600}),
        {status: 200},
      );
    }
    if (urlStr.includes("fcm.googleapis.com/v1/")) {
      if (failFcmOnce) {
        failFcmOnce = false;
        return new Response(JSON.stringify({error: {status: "UNAVAILABLE"}}), {status: 503});
      }
      fcmSent.push(JSON.parse(init.body));
      return new Response(JSON.stringify({name: "fcm/chat/ok"}), {status: 200});
    }
    if (urlStr.includes("/preferences/notifications") && failPrefReads) {
      return new Response(JSON.stringify({error: {status: "UNAVAILABLE"}}), {status: 503});
    }
    if (urlStr.endsWith(":beginTransaction")) {
      txSeq++;
      return new Response(JSON.stringify({transaction: `ctx_${txSeq}`}), {status: 200});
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
        out.push({document: encodeDocSnapshot(path, data)});
      }
      return new Response(JSON.stringify(out), {status: 200});
    }
    if (urlStr.endsWith(":commit")) {
      const body = JSON.parse(init.body);
      for (const write of body.writes ?? []) {
        if (write.delete) {
          docs.delete(relPath(write.delete));
          continue;
        }
        const path = relPath(write.update.name);
        if (
          simulateRaceCreate &&
          write.currentDocument?.exists === false &&
          path.startsWith("conversations/") &&
          !path.includes("/messages/")
        ) {
          simulateRaceCreate = false;
          // Another request created the conversation right before this commit
          docs.set(path, {
            conversationId: path.split("/")[1],
            participantIds: ["u_claimant", "u_finder"],
            blockedBy: [],
            isReadOnly: false,
            lastMessage: "",
            lastMessageSenderId: "",
          });
          return new Response(
            JSON.stringify({error: {status: "ALREADY_EXISTS", message: "Document already exists"}}),
            {status: 409},
          );
        }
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

  return {
    docs,
    fcmSent,
    fetchFn,
    setFailPrefReads: (v) => {
      failPrefReads = v;
    },
    setFailFcmOnce: (v) => {
      failFcmOnce = v;
    },
    setSimulateRaceCreate: (v) => {
      simulateRaceCreate = v;
    },
  };
}

describe("Milestone 3: Chat Worker Endpoints", () => {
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
      kid: "chat-kid-1",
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

  it("preserves deterministic IDs, creates/returns conversations idempotently, handles race ALREADY_EXISTS, and rejects unauthorized callers", async () => {
    assert.equal(await createConversationId("m1", "c1", "f1", "l1"), "m1");
    assert.equal(await createConversationId(null, "c1", "f1", "l1"), "l1__f1");
    assert.equal(await createConversationId(null, "c1", "f1", null), "claim_c1");
    assert.equal((await createConversationId(null, null, "f1", null)).length, 64);

    const backend = createStatefulChatBackend({
      "items/f1": {itemId: "f1", ownerId: "u_finder", title: "Blue Keyring", status: "ACTIVE"},
      "items/l1": {itemId: "l1", ownerId: "u_claimant", title: "Lost Keys", status: "ACTIVE"},
      "matches/m_pair": {
        matchId: "m_pair",
        foundItemId: "f1",
        lostItemId: "l1",
        participantIds: ["u_claimant", "u_finder"],
      },
    });
    let subrequests = 0;
    const handler = createWorkerHandler({
      fetchFn: backend.fetchFn,
      onSubrequest: () => {
        subrequests++;
      },
    });

    const claimantToken = await signUserJwt("u_claimant");
    const outsiderToken = await signUserJwt("u_outsider");
    const finderToken = await signUserJwt("u_finder");

    // Unauthorized caller cannot ensure conversation (403)
    const outsiderRes = await handler(
      buildApiRequest("/api/conversations/ensure", {foundItemId: "f1", matchId: "m_pair"}, `Bearer ${outsiderToken}`),
      env,
    );
    assert.equal(outsiderRes.status, 403);

    // Self-chat blocked (409) even if somehow single participant
    backend.docs.set("items/l_self", {itemId: "l_self", ownerId: "u_finder", title: "Own"});
    const selfChatRes = await handler(
      buildApiRequest("/api/conversations/ensure", {foundItemId: "f1", lostItemId: "l_self"}, `Bearer ${finderToken}`),
      env,
    );
    assert.equal(selfChatRes.status, 409);

    // Concurrent race creation ALREADY_EXISTS recovers seamlessly and returns 200
    backend.setSimulateRaceCreate(true);
    subrequests = 0;
    const racedRes = await handler(
      buildApiRequest(
        "/api/conversations/ensure",
        {foundItemId: "f1", lostItemId: "l1", matchId: "m_pair"},
        `Bearer ${claimantToken}`,
      ),
      env,
    );
    assert.equal(racedRes.status, 200);
    assert.ok(subrequests < 50);
    const {conversation} = await racedRes.json();
    assert.equal(conversation.conversationId, "m_pair");
    assert.deepEqual(conversation.participantIds, ["u_claimant", "u_finder"]);

    // Subsequent duplicate request returns existing conversation idempotently
    const secondRes = await handler(
      buildApiRequest(
        "/api/conversations/ensure",
        {foundItemId: "f1", lostItemId: "l1", matchId: "m_pair"},
        `Bearer ${finderToken}`,
      ),
      env,
    );
    assert.equal(secondRes.status, 200);
    assert.equal((await secondRes.json()).conversation.conversationId, "m_pair");
  });

  it("enforces block restrictions, message ownership, monotonic preview updates, notification prefs, dedup, and partial failure recovery", async () => {
    const backend = createStatefulChatBackend({
      "conversations/c_chat": {
        conversationId: "c_chat",
        foundItemId: "f1",
        itemTitle: "Silver Watch",
        participantIds: ["u_sender", "u_recipient"],
        blockedBy: [],
        isReadOnly: false,
        lastMessage: "",
        lastMessageSenderId: "",
      },
      "conversations/c_chat/messages/msg_old": {
        messageId: "msg_old",
        senderId: "u_sender",
        text: "Earlier message",
        sentAt: "2026-12-02T07:00:00.000Z",
      },
      "conversations/c_chat/messages/msg_new": {
        messageId: "msg_new",
        senderId: "u_sender",
        text: "Newer follow-up at Gate 2",
        sentAt: "2026-12-02T07:05:00.000Z",
      },
      "users/u_recipient/preferences/notifications": {chatEnabled: true},
      "users/u_recipient/fcmTokens/tok1": {token: "fcm_rec_1", platform: "android"},
    });

    const handler = createWorkerHandler({fetchFn: backend.fetchFn});
    const senderToken = await signUserJwt("u_sender");
    const recipientToken = await signUserJwt("u_recipient");
    const outsiderToken = await signUserJwt("u_outsider");

    // 1. Non-participant and spoofed message sender are rejected (403)
    assert.equal(
      (
        await handler(
          buildApiRequest(
            "/api/conversations/message-sent",
            {conversationId: "c_chat", messageId: "msg_new"},
            `Bearer ${outsiderToken}`,
          ),
          env,
        )
      ).status,
      403,
    );
    assert.equal(
      (
        await handler(
          buildApiRequest(
            "/api/conversations/message-sent",
            {conversationId: "c_chat", messageId: "msg_new"},
            `Bearer ${recipientToken}`,
          ),
          env,
        )
      ).status,
      403,
    );

    // 2. Partial failure recovery: notification pref read fails -> preview still updates!
    backend.setFailPrefReads(true);
    const partialRes = await handler(
      buildApiRequest(
        "/api/conversations/message-sent",
        {conversationId: "c_chat", messageId: "msg_new"},
        `Bearer ${senderToken}`,
      ),
      env,
    );
    assert.equal(partialRes.status, 200);
    const partialBody = await partialRes.json();
    assert.equal(partialBody.updated, true);
    assert.equal(partialBody.notificationRetryNeeded, true);
    assert.equal(backend.docs.get("conversations/c_chat").lastMessage, "Newer follow-up at Gate 2");
    assert.equal(backend.fcmSent.length, 0);

    // 3. Retry after outage recovers the missing notification idempotently without re-updating preview
    backend.setFailPrefReads(false);
    const retryRes = await handler(
      buildApiRequest(
        "/api/conversations/message-sent",
        {conversationId: "c_chat", messageId: "msg_new"},
        `Bearer ${senderToken}`,
      ),
      env,
    );
    assert.equal(retryRes.status, 200);
    const retryBody = await retryRes.json();
    assert.equal(retryBody.updated, false);
    assert.equal(retryBody.previewStatus, "ALREADY_PROCESSED");
    assert.equal(retryBody.notificationRetryNeeded, false);
    assert.deepEqual(retryBody.notifiedUids, ["u_recipient"]);
    assert.equal(backend.fcmSent.length, 1);

    // 4. Duplicate retry of msg_new suppresses duplicate FCM push
    const dupRetry = await handler(
      buildApiRequest(
        "/api/conversations/message-sent",
        {conversationId: "c_chat", messageId: "msg_new"},
        `Bearer ${senderToken}`,
      ),
      env,
    );
    assert.equal(dupRetry.status, 200);
    assert.deepEqual((await dupRetry.json()).notifiedUids, []);
    assert.equal(backend.fcmSent.length, 1);

    // 5. Out-of-order retry of msg_old does NOT overwrite newer preview, while sending missed notification
    const outOfOrder = await handler(
      buildApiRequest(
        "/api/conversations/message-sent",
        {conversationId: "c_chat", messageId: "msg_old"},
        `Bearer ${senderToken}`,
      ),
      env,
    );
    assert.equal(outOfOrder.status, 200);
    const outOfOrderBody = await outOfOrder.json();
    assert.equal(outOfOrderBody.previewStatus, "NEWER_MESSAGE_PRESENT");
    assert.equal(backend.docs.get("conversations/c_chat").lastMessage, "Newer follow-up at Gate 2");
    assert.deepEqual(outOfOrderBody.notifiedUids, ["u_recipient"]);
    assert.equal(backend.fcmSent.length, 2);

    // 6. Blocking enforces participant ownership, updates blockedBy, blocks message-sent, and unblocking restores
    assert.equal(
      (
        await handler(
          buildApiRequest(
            "/api/conversations/block",
            {conversationId: "c_chat", block: true},
            `Bearer ${outsiderToken}`,
          ),
          env,
        )
      ).status,
      403,
    );

    const blockRes = await handler(
      buildApiRequest(
        "/api/conversations/block",
        {conversationId: "c_chat", block: true},
        `Bearer ${recipientToken}`,
      ),
      env,
    );
    assert.equal(blockRes.status, 200);
    assert.equal((await blockRes.json()).blocked, true);
    assert.deepEqual(backend.docs.get("conversations/c_chat").blockedBy, ["u_recipient"]);

    // Blocked conversation rejects message-sent notifications (403)
    const blockedMsgRes = await handler(
      buildApiRequest(
        "/api/conversations/message-sent",
        {conversationId: "c_chat", messageId: "msg_new"},
        `Bearer ${senderToken}`,
      ),
      env,
    );
    assert.equal(blockedMsgRes.status, 403);

    const unblockRes = await handler(
      buildApiRequest(
        "/api/conversations/block",
        {conversationId: "c_chat", block: false},
        `Bearer ${recipientToken}`,
      ),
      env,
    );
    assert.equal(unblockRes.status, 200);
    assert.equal((await unblockRes.json()).blocked, false);
    assert.deepEqual(backend.docs.get("conversations/c_chat").blockedBy, []);
  });

  it("respects chatEnabled = false preference without failing message preview update", async () => {
    const backend = createStatefulChatBackend({
      "conversations/c_muted": {
        conversationId: "c_muted",
        foundItemId: "f1",
        itemTitle: "Backpack",
        participantIds: ["u_a", "u_b"],
        blockedBy: [],
        isReadOnly: false,
      },
      "conversations/c_muted/messages/m1": {
        messageId: "m1",
        senderId: "u_a",
        text: "Muted alert check",
        sentAt: "2026-12-02T08:00:00.000Z",
      },
      "users/u_b/preferences/notifications": {chatEnabled: false},
      "users/u_b/fcmTokens/tok": {token: "fcm_muted", platform: "android"},
    });

    const handler = createWorkerHandler({fetchFn: backend.fetchFn});
    const tokenA = await signUserJwt("u_a");

    const res = await handler(
      buildApiRequest(
        "/api/conversations/message-sent",
        {conversationId: "c_muted", messageId: "m1"},
        `Bearer ${tokenA}`,
      ),
      env,
    );
    assert.equal(res.status, 200);
    const body = await res.json();
    assert.equal(body.updated, true);
    assert.deepEqual(body.notifiedUids, []);
    assert.equal(backend.fcmSent.length, 0);
    assert.equal(backend.docs.get("conversations/c_muted").lastMessage, "Muted alert check");
  });
});
