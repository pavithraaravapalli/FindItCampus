import assert from "node:assert/strict";
import {readFile} from "node:fs/promises";
import {before, describe, it} from "node:test";
import {encodeFirestoreValue} from "../src/firestoreRestClient.js";
import {
  calculateCosineSimilarity,
  createContentHash,
  GEMINI_EMBED_CONTENT_URL,
  GEMINI_EMBEDDING_DIMENSIONS,
  GeminiApiError,
  generateItemEmbedding,
} from "../src/geminiEmbeddings.js";
import {createWorkerHandler} from "../src/index.js";
import {createMatchId, MIN_SIMILARITY} from "../src/matchesHandlers.js";

const TEST_PROJECT_ID = "findit-campus-f5785";

let saKeyPair;
let saPrivatePem;
let userKeyPair;
let userPublicJwk;

function makeUnitVector(axisIndex, secondAxisWeight = 0) {
  const vec = new Array(GEMINI_EMBEDDING_DIMENSIONS).fill(0);
  vec[axisIndex] = 1;
  if (secondAxisWeight !== 0) {
    vec[(axisIndex + 1) % GEMINI_EMBEDDING_DIMENSIONS] = secondAxisWeight;
  }
  const mag = Math.sqrt(vec.reduce((acc, v) => acc + v * v, 0));
  return vec.map((v) => v / mag);
}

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
  const h = toBase64Url(JSON.stringify({alg: "RS256", typ: "JWT", kid: "match-kid-1"}));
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
  const headers = {};
  if (method === "POST") {
    headers["Content-Type"] = "application/json";
  }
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

function createStatefulMatchBackend(initialDocs = {}, geminiVectorByTextFn = null) {
  const docs = new Map(Object.entries(initialDocs));
  const fcmSent = [];
  let geminiCallCount = 0;
  let failGemini = false;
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
        JSON.stringify({access_token: "sa_match_token", expires_in: 3600}),
        {status: 200},
      );
    }
    if (urlStr === GEMINI_EMBED_CONTENT_URL) {
      geminiCallCount++;
      if (failGemini) {
        return new Response(
          JSON.stringify({error: {code: 500, message: "GEMINI_BACKEND_FAILURE_NEVER_LEAK"}}),
          {status: 500},
        );
      }
      const reqBody = JSON.parse(init.body);
      const text = reqBody?.content?.parts?.[0]?.text ?? "";
      const vec = geminiVectorByTextFn ? geminiVectorByTextFn(text) : makeUnitVector(0);
      return new Response(JSON.stringify({embedding: {values: vec}}), {status: 200});
    }
    if (urlStr.includes("fcm.googleapis.com/v1/")) {
      fcmSent.push(JSON.parse(init.body));
      return new Response(JSON.stringify({name: "fcm/match/ok"}), {status: 200});
    }
    if (urlStr.endsWith(":beginTransaction")) {
      txSeq++;
      return new Response(JSON.stringify({transaction: `mtx_${txSeq}`}), {status: 200});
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
          out.push({document: encodeDocSnapshot(path, data)});
        }
      }
      const limited =
        typeof body.structuredQuery.limit === "number"
          ? out.slice(0, body.structuredQuery.limit)
          : out;
      return new Response(JSON.stringify(limited), {status: 200});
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
        const merged = write.updateMask ? {...(docs.get(path) ?? {}), ...incoming} : incoming;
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
    getGeminiCalls: () => geminiCallCount,
    setFailGemini: (v) => {
      failGemini = v;
    },
  };
}

describe("Milestone 4: Gemini Embeddings, AI Matching, Dismissal & Item Cleanup", () => {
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
      kid: "match-kid-1",
      use: "sig",
      alg: "RS256",
    };

    env = {
      FIREBASE_PROJECT_ID: TEST_PROJECT_ID,
      GEMINI_API_KEY: "gemini_secret_never_leak_key",
      FIREBASE_SERVICE_ACCOUNT_JSON: JSON.stringify({
        type: "service_account",
        project_id: TEST_PROJECT_ID,
        client_email: "worker-sa@findit-campus-f5785.iam.gserviceaccount.com",
        private_key: saPrivatePem,
      }),
    };
  });

  it("calls gemini-embedding-001 with x-goog-api-key header, validates 768 dims, and hides key on failure", async () => {
    let seenHeaders;
    let seenBody;
    const expectedVec = makeUnitVector(3, 0.25);
    const vec = await generateItemEmbedding({
      apiKey: "gemini_secret_never_leak_key",
      title: "HP Charger",
      description: "65W blue tip",
      category: "ELECTRONICS",
      fetchFn: async (url, init) => {
        assert.equal(url, GEMINI_EMBED_CONTENT_URL);
        seenHeaders = init.headers;
        seenBody = JSON.parse(init.body);
        return new Response(JSON.stringify({embedding: {values: expectedVec}}), {status: 200});
      },
    });
    assert.equal(seenHeaders["x-goog-api-key"], "gemini_secret_never_leak_key");
    assert.equal(seenBody.model, "models/gemini-embedding-001");
    assert.equal(seenBody.outputDimensionality, 768);
    assert.equal(vec.length, 768);
    assert.ok(calculateCosineSimilarity(vec, expectedVec) > 0.999);

    // Invalid dimension count rejected cleanly without exposing key
    await assert.rejects(
      () =>
        generateItemEmbedding({
          apiKey: "gemini_secret_never_leak_key",
          title: "HP",
          description: "Charger",
          category: "ELECTRONICS",
          fetchFn: async () =>
            new Response(JSON.stringify({embedding: {values: [1, 2, 3]}}), {status: 200}),
        }),
      (err) => {
        assert.ok(err instanceof GeminiApiError);
        assert.equal(err.message.includes("gemini_secret_never_leak_key"), false);
        return true;
      },
    );
  });

  it("processes active item matches via Gemini embeddings, caches contentHash, respects DISMISSED & 0.78 threshold, lists GET /api/matches, and stays under 50 subrequests", async () => {
    const similarVecA = makeUnitVector(0);
    const similarVecB = makeUnitVector(0, 0.35); // cosine similarity ~0.94 >= 0.78
    const unrelatedVecC = makeUnitVector(5); // similarity = 0 < 0.78

    const backend = createStatefulMatchBackend(
      {
        "items/lost_1": {
          itemId: "lost_1",
          ownerId: "u_lost",
          title: "Sony WH-1000XM5 Headphones",
          description: "Black matte headphones in gray case",
          category: "ELECTRONICS",
          type: "LOST",
          status: "ACTIVE",
        },
        "items/found_match": {
          itemId: "found_match",
          ownerId: "u_found",
          title: "Sony Headphones Black",
          description: "Found Sony XM5 headphones inside fabric pouch",
          category: "ELECTRONICS",
          type: "FOUND",
          status: "ACTIVE",
        },
        "items/found_self": {
          itemId: "found_self",
          ownerId: "u_lost", // Same owner -> must be ignored
          title: "Sony WH-1000XM5 Duplicate",
          description: "Black headphones",
          category: "ELECTRONICS",
          type: "FOUND",
          status: "ACTIVE",
        },
        "items/found_low": {
          itemId: "found_low",
          ownerId: "u_other",
          title: "Casio Calculator",
          description: "Scientific calculator",
          category: "ELECTRONICS",
          type: "FOUND",
          status: "ACTIVE",
        },
        "users/u_lost/fcmTokens/t1": {token: "fcm_lost_1", platform: "android"},
        "users/u_found/fcmTokens/t2": {token: "fcm_found_1", platform: "android"},
      },
      (text) => {
        if (text.includes("Calculator")) return unrelatedVecC;
        if (text.includes("Found Sony XM5")) return similarVecB;
        return similarVecA;
      },
    );

    let subrequests = 0;
    const handler = createWorkerHandler({
      fetchFn: backend.fetchFn,
      onSubrequest: () => {
        subrequests++;
      },
    });
    const lostToken = await signUserJwt("u_lost");
    const foundToken = await signUserJwt("u_found");
    const outsiderToken = await signUserJwt("u_outsider");

    // Non-owner cannot trigger /api/matches/process -> 403
    assert.equal(
      (
        await handler(
          buildApiRequest("/api/matches/process", {itemId: "lost_1", event: "CREATED"}, `Bearer ${outsiderToken}`),
          env,
        )
      ).status,
      403,
    );

    // Process newly created LOST item
    subrequests = 0;
    const procRes = await handler(
      buildApiRequest("/api/matches/process", {itemId: "lost_1", event: "CREATED"}, `Bearer ${lostToken}`),
      env,
    );
    assert.equal(procRes.status, 200);
    assert.ok(subrequests < 50, `Expected <50 subrequests, got ${subrequests}`);
    const procBody = await procRes.json();
    assert.equal(procBody.processed, true);
    assert.equal(procBody.newMatchesCreated, 1);

    const expectedMatchId = await createMatchId("lost_1", "found_match");
    const matchDoc = backend.docs.get(`matches/${expectedMatchId}`);
    assert.ok(matchDoc);
    assert.equal(matchDoc.status, "SUGGESTED");
    assert.ok(matchDoc.similarityScore >= MIN_SIMILARITY);
    assert.equal(backend.fcmSent.length, 2);

    // Retry / reconcile with unchanged content reuses contentHash cache (0 new Gemini calls & 0 duplicate notifications)
    const callsAfterFirst = backend.getGeminiCalls();
    const retryRes = await handler(
      buildApiRequest("/api/matches/process", {itemId: "lost_1", event: "RECONCILE"}, `Bearer ${lostToken}`),
      env,
    );
    assert.equal(retryRes.status, 200);
    assert.equal(backend.getGeminiCalls(), callsAfterFirst);
    assert.equal(backend.fcmSent.length, 2);

    // GET /api/matches returns suggested matches for participant, sorted descending
    const listRes = await handler(
      buildApiRequest("/api/matches", null, `Bearer ${lostToken}`, "GET"),
      env,
    );
    assert.equal(listRes.status, 200);
    const listBody = await listRes.json();
    assert.equal(listBody.matches.length, 1);
    assert.equal(listBody.matches[0].matchId, expectedMatchId);

    // Non-participant cannot dismiss match (403)
    assert.equal(
      (
        await handler(
          buildApiRequest("/api/matches/dismiss", {matchId: expectedMatchId}, `Bearer ${outsiderToken}`),
          env,
        )
      ).status,
      403,
    );

    // Participant dismisses match -> permanently DISMISSED, even after reprocessing
    const dismissRes = await handler(
      buildApiRequest("/api/matches/dismiss", {matchId: expectedMatchId}, `Bearer ${foundToken}`),
      env,
    );
    assert.equal(dismissRes.status, 200);
    assert.equal(backend.docs.get(`matches/${expectedMatchId}`).status, "DISMISSED");
    assert.equal(backend.docs.get(`matches/${expectedMatchId}`).dismissedBy, "u_found");

    // Re-processing after edit does NOT resurrect DISMISSED match
    const contentHashBefore = await createContentHash("Sony WH-1000XM5 Headphones", "Black matte headphones in gray case", "ELECTRONICS");
    assert.equal(backend.docs.get("itemEmbeddings/lost_1").contentHash, contentHashBefore);
    await handler(
      buildApiRequest("/api/matches/process", {itemId: "lost_1", event: "UPDATED"}, `Bearer ${lostToken}`),
      env,
    );
    assert.equal(backend.docs.get(`matches/${expectedMatchId}`).status, "DISMISSED");

    // Gemini outage during embedding generation returns safe 502 without leaking secret key
    backend.docs.set("items/lost_1", {
      ...backend.docs.get("items/lost_1"),
      title: "Sony WH-1000XM5 Updated Title",
    });
    backend.setFailGemini(true);
    const geminiErrRes = await handler(
      buildApiRequest("/api/matches/process", {itemId: "lost_1", event: "UPDATED"}, `Bearer ${lostToken}`),
      env,
    );
    assert.equal(geminiErrRes.status, 502);
    const geminiErrBody = await geminiErrRes.json();
    assert.equal(geminiErrBody.error.includes("gemini_secret_never_leak_key"), false);
  });

  it("revalidates edited matches below threshold, handles RECOVERED status, and cleans up deleted items safely", async () => {
    const backend = createStatefulMatchBackend(
      {
        "items/lost_a": {
          itemId: "lost_a",
          ownerId: "u_lost",
          title: "Blue Bottle",
          description: "Metal thermos",
          category: "OTHER",
          type: "LOST",
          status: "ACTIVE",
        },
        "items/found_b": {
          itemId: "found_b",
          ownerId: "u_found",
          title: "Green Umbrella",
          description: "Foldable umbrella",
          category: "OTHER",
          type: "FOUND",
          status: "ACTIVE",
        },
        "conversations/conv_ab": {
          conversationId: "conv_ab",
          lostItemId: "lost_a",
          foundItemId: "found_b",
          participantIds: ["u_lost", "u_found"],
          isReadOnly: false,
        },
        "claims/claim_ab": {
          claimId: "claim_ab",
          lostItemId: "lost_a",
          foundItemId: "found_b",
          participantIds: ["u_lost", "u_found"],
          status: "CANCELLED",
        },
      },
      (text) => (text.includes("Umbrella") ? makeUnitVector(4) : makeUnitVector(0)),
    );

    const matchId = await createMatchId("lost_a", "found_b");
    backend.docs.set(`matches/${matchId}`, {
      lostItemId: "lost_a",
      foundItemId: "found_b",
      participantIds: ["u_lost", "u_found"],
      category: "OTHER",
      similarityScore: 0.9,
      status: "SUGGESTED",
    });

    const handler = createWorkerHandler({fetchFn: backend.fetchFn});
    const lostToken = await signUserJwt("u_lost");
    const outsiderToken = await signUserJwt("u_outsider");

    // Revalidating edited item where similarity dropped < 0.78 invalidates SUGGESTED match
    const editRes = await handler(
      buildApiRequest("/api/matches/process", {itemId: "lost_a", event: "UPDATED"}, `Bearer ${lostToken}`),
      env,
    );
    assert.equal(editRes.status, 200);
    const editBody = await editRes.json();
    assert.equal(editBody.invalidatedCount, 1);
    assert.equal(backend.docs.get(`matches/${matchId}`).status, "INVALIDATED");
    assert.equal(backend.docs.get(`matches/${matchId}`).invalidationReason, "SIMILARITY_BELOW_THRESHOLD");

    // Reset match to SUGGESTED and mark item RECOVERED -> invalidates match & locks conversation
    backend.docs.set(`matches/${matchId}`, {
      ...backend.docs.get(`matches/${matchId}`),
      status: "SUGGESTED",
    });
    backend.docs.set("items/lost_a", {
      ...backend.docs.get("items/lost_a"),
      status: "RECOVERED",
    });
    const recRes = await handler(
      buildApiRequest("/api/matches/process", {itemId: "lost_a", event: "STATUS_CHANGED"}, `Bearer ${lostToken}`),
      env,
    );
    assert.equal(recRes.status, 200);
    assert.equal(backend.docs.get(`matches/${matchId}`).invalidationReason, "ITEM_RECOVERED");
    assert.equal(backend.docs.get("conversations/conv_ab").isReadOnly, true);

    // Non-owner cannot delete/cleanup item (403)
    assert.equal(
      (
        await handler(
          buildApiRequest("/api/items/cleanup", {itemId: "lost_a"}, `Bearer ${outsiderToken}`),
          env,
        )
      ).status,
      403,
    );

    // Owner cleans up item -> removes item, embedding, matches, claims, recoveryEvents cleanly
    const cleanRes = await handler(
      buildApiRequest("/api/items/cleanup", {itemId: "lost_a"}, `Bearer ${lostToken}`),
      env,
    );
    assert.equal(cleanRes.status, 200);
    const cleanBody = await cleanRes.json();
    assert.equal(cleanBody.cleaned, true);
    assert.equal(cleanBody.summary.deletedItem, true);
    assert.equal(cleanBody.summary.deletedMatches, 1);
    assert.equal(cleanBody.summary.deletedClaims, 1);
    assert.equal(backend.docs.has("items/lost_a"), false);
    assert.equal(backend.docs.has("itemEmbeddings/lost_a"), false);
    assert.equal(backend.docs.has(`matches/${matchId}`), false);
    assert.equal(backend.docs.has("claims/claim_ab"), false);

    // Retry of cleanup after deletion is idempotent and safe
    const retryClean = await handler(
      buildApiRequest("/api/items/cleanup", {itemId: "lost_a"}, `Bearer ${lostToken}`),
      env,
    );
    assert.equal(retryClean.status, 200);
    assert.equal((await retryClean.json()).summary.deletedItem, false);
  });

  it("keeps processItemForMatches within Cloudflare subrequest budget with multiple matches and verifies firestore.indexes.json", async () => {
    const indexesRaw = await readFile(
      new URL("../../firestore.indexes.json", import.meta.url),
      "utf8",
    );
    const parsedIndexes = JSON.parse(indexesRaw);
    const hasIndex = (group, expectedFields) =>
      parsedIndexes.indexes.some(
        (idx) =>
          idx.collectionGroup === group &&
          idx.fields.length === expectedFields.length &&
          idx.fields.every(
            (f, i) =>
              f.fieldPath === expectedFields[i].fieldPath &&
              (f.order ?? f.arrayConfig) === expectedFields[i].mode,
          ),
      );

    assert.equal(
      hasIndex("conversations", [
        {fieldPath: "participantIds", mode: "CONTAINS"},
        {fieldPath: "updatedAt", mode: "DESCENDING"},
      ]),
      true,
    );
    assert.equal(
      hasIndex("items", [
        {fieldPath: "ownerId", mode: "ASCENDING"},
        {fieldPath: "reportedDate", mode: "DESCENDING"},
      ]),
      true,
    );
    assert.equal(
      hasIndex("items", [
        {fieldPath: "type", mode: "ASCENDING"},
        {fieldPath: "category", mode: "ASCENDING"},
        {fieldPath: "status", mode: "ASCENDING"},
      ]),
      true,
    );

    const vec = makeUnitVector(10);
    const initialDocs = {
      "items/lost_burst": {
        itemId: "lost_burst",
        ownerId: "u_lost",
        title: "Silver Keychain",
        description: "Hostel keys",
        category: "KEYS",
        type: "LOST",
        status: "ACTIVE",
      },
    };
    for (let i = 1; i <= 5; i++) {
      initialDocs[`items/found_b_${i}`] = {
        itemId: `found_b_${i}`,
        ownerId: `u_found_${i}`,
        title: `Silver Keychain ${i}`,
        description: "Found hostel keys",
        category: "KEYS",
        type: "FOUND",
        status: "ACTIVE",
      };
      initialDocs[`users/u_found_${i}/fcmTokens/t_${i}`] = {token: `fcm_${i}`};
    }

    const backend = createStatefulMatchBackend(initialDocs, () => vec);
    let subrequests = 0;
    const handler = createWorkerHandler({
      fetchFn: backend.fetchFn,
      onSubrequest: () => {
        subrequests++;
      },
    });
    const lostToken = await signUserJwt("u_lost");

    const res = await handler(
      buildApiRequest("/api/matches/process", {itemId: "lost_burst", event: "CREATED"}, `Bearer ${lostToken}`),
      env,
    );
    assert.equal(res.status, 200);
    assert.ok(subrequests < 50, `Subrequests (${subrequests}) must stay strictly < 50`);
    const body = await res.json();
    assert.equal(body.newMatchesCreated, 5);
  });

  it("handles quoted GEMINI_API_KEY, surfaces redacted Google 400 errors, validates text, and falls back to embedContentConfig if top-level outputDimensionality is rejected", async () => {
    const expectedVec = makeUnitVector(2, 0.15);

    // 1. Wrapping quotes around secret key are stripped before sending x-goog-api-key header
    let capturedHeaderKey = "";
    const okVec = await generateItemEmbedding({
      apiKey: '  "AIzaFakeWrappedSecretValue12345"  ',
      title: "  MacBook Pro  ",
      description: "  Space grey laptop  ",
      category: "ELECTRONICS",
      fetchFn: async (_url, init) => {
        capturedHeaderKey = init.headers["x-goog-api-key"];
        const reqBody = JSON.parse(init.body);
        assert.equal(reqBody.model, "models/gemini-embedding-001");
        assert.equal(reqBody.outputDimensionality, 768);
        assert.equal(reqBody.content.parts[0].text, "Item: MacBook Pro\nCategory: ELECTRONICS\nDescription: Space grey laptop");
        return new Response(JSON.stringify({embedding: {values: expectedVec}}), {status: 200});
      },
    });
    assert.equal(capturedHeaderKey, "AIzaFakeWrappedSecretValue12345");
    assert.equal(okVec.length, 768);

    // 2. Empty item title & description rejected cleanly without calling Gemini
    let emptyCalled = false;
    await assert.rejects(
      () =>
        generateItemEmbedding({
          apiKey: "gemini_secret_never_leak_key",
          title: "   ",
          description: "\u0000 ",
          category: "OTHER",
          fetchFn: async () => {
            emptyCalled = true;
            return new Response("{}", {status: 200});
          },
        }),
      (err) => err instanceof GeminiApiError && err.status === 400 && !emptyCalled,
    );

    // 3. Google 400 API_KEY_INVALID error message is captured safely with secret redaction
    await assert.rejects(
      () =>
        generateItemEmbedding({
          apiKey: "AIzaSecretLeakCheckValue987654",
          title: "Keys",
          description: "Black keychain",
          category: "KEYS",
          fetchFn: async () =>
            new Response(
              JSON.stringify({
                error: {
                  code: 400,
                  message: "API key not valid (AIzaSecretLeakCheckValue987654). Please pass a valid API key.",
                  status: "INVALID_ARGUMENT",
                  details: [{reason: "API_KEY_INVALID"}],
                },
              }),
              {status: 400},
            ),
        }),
      (err) => {
        assert.ok(err instanceof GeminiApiError);
        assert.equal(err.status, 502);
        assert.ok(err.message.includes("status 400"));
        assert.ok(err.message.includes("API_KEY_INVALID"));
        assert.ok(err.message.includes("API key not valid"));
        assert.equal(err.message.includes("AIzaSecretLeakCheckValue987654"), false);
        assert.ok(err.message.includes("[REDACTED]"));
        return true;
      },
    );

    // 4. Google 400 rejecting deprecated top-level outputDimensionality retries with embedContentConfig preserving 768 dims
    const attempts = [];
    const fallbackVec = await generateItemEmbedding({
      apiKey: "gemini_secret_never_leak_key",
      title: "Student ID Card",
      description: "LPU ID",
      category: "ID_CARDS",
      fetchFn: async (_url, init) => {
        const parsed = JSON.parse(init.body);
        attempts.push(parsed);
        if (attempts.length === 1) {
          return new Response(
            JSON.stringify({
              error: {
                code: 400,
                message: "Invalid JSON payload received. Unknown name \"outputDimensionality\" at 'embed_content_request'.",
                status: "INVALID_ARGUMENT",
              },
            }),
            {status: 400},
          );
        }
        return new Response(JSON.stringify({embedding: {values: expectedVec}}), {status: 200});
      },
    });
    assert.equal(attempts.length, 2);
    assert.equal(attempts[0].outputDimensionality, 768);
    assert.equal(attempts[1].outputDimensionality, undefined);
    assert.equal(attempts[1].embedContentConfig.outputDimensionality, 768);
    assert.equal(fallbackVec.length, 768);
  });
});
