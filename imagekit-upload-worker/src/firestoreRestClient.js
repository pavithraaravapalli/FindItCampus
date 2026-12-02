const FIRESTORE_API_BASE = "https://firestore.googleapis.com/v1";

export const SERVER_TIMESTAMP = Symbol.for("findit.firestore.serverTimestamp");
export const DELETE_FIELD = Symbol.for("findit.firestore.deleteField");

export class FirestoreArrayTransform {
  /**
   * @param {"appendMissingElements" | "removeAllFromArray"} op Transform kind.
   * @param {unknown[]} elements Raw JS elements.
   */
  constructor(op, elements) {
    this.op = op;
    this.elements = elements;
  }
}

export const FieldValue = {
  serverTimestamp: () => SERVER_TIMESTAMP,
  delete: () => DELETE_FIELD,
  arrayUnion: (...elements) =>
    new FirestoreArrayTransform("appendMissingElements", elements),
  arrayRemove: (...elements) =>
    new FirestoreArrayTransform("removeAllFromArray", elements),
};

export class FirestoreRestError extends Error {
  /**
   * @param {number} status HTTP status code.
   * @param {string} code Canonical Firestore error status (e.g. ALREADY_EXISTS, ABORTED).
   * @param {string} message Safe diagnostic message without credentials.
   */
  constructor(status, code, message) {
    super(message);
    this.name = "FirestoreRestError";
    this.status = status;
    this.code = code;
  }
}

/**
 * Escapes a Firestore field path segment for fieldMasks or fieldTransforms if needed.
 * @param {string} fieldPath Dot-delimited field path.
 * @return {string} Valid Firestore fieldPath.
 */
function formatFieldPath(fieldPath) {
  return String(fieldPath)
    .split(".")
    .map((segment) =>
      /^[A-Za-z_][A-Za-z0-9_]*$/.test(segment)
        ? segment
        : `\`${segment.replace(/`/g, "\\`")}\``,
    )
    .join(".");
}

/**
 * Encodes a JS primitive, Date, array, or plain object into a Firestore REST Value object.
 * @param {unknown} value JS value.
 * @return {Record<string, unknown>} Firestore Value representation.
 */
export function encodeFirestoreValue(value) {
  if (value === null || value === undefined) {
    return {nullValue: null};
  }
  if (typeof value === "boolean") {
    return {booleanValue: value};
  }
  if (typeof value === "number") {
    if (!Number.isFinite(value)) {
      throw new FirestoreRestError(
        400,
        "INVALID_ARGUMENT",
        "Non-finite numeric values cannot be stored in Firestore.",
      );
    }
    if (Number.isInteger(value)) {
      return {integerValue: String(value)};
    }
    return {doubleValue: value};
  }
  if (typeof value === "string") {
    return {stringValue: value};
  }
  if (value instanceof Date) {
    return {timestampValue: value.toISOString()};
  }
  if (Array.isArray(value)) {
    return {
      arrayValue: {
        values: value
          .filter((item) => item !== undefined)
          .map((item) => encodeFirestoreValue(item)),
      },
    };
  }
  if (typeof value === "object") {
    const fields = {};
    for (const [k, v] of Object.entries(value)) {
      if (v === undefined) continue;
      fields[k] = encodeFirestoreValue(v);
    }
    return {mapValue: {fields}};
  }
  throw new FirestoreRestError(
    400,
    "INVALID_ARGUMENT",
    `Unsupported Firestore value type: ${typeof value}.`,
  );
}

/**
 * Decodes a Firestore REST Value object back into native JS primitives/objects.
 * Timestamps are decoded to ISO strings cleanly (or Date via helper) and integers to JS numbers.
 * @param {Record<string, unknown> | undefined} valueObj Firestore REST Value.
 * @return {unknown} Native JS value.
 */
export function decodeFirestoreValue(valueObj) {
  if (!valueObj || typeof valueObj !== "object") {
    return null;
  }
  if ("nullValue" in valueObj) return null;
  if ("booleanValue" in valueObj) return Boolean(valueObj.booleanValue);
  if ("integerValue" in valueObj) return Number(valueObj.integerValue);
  if ("doubleValue" in valueObj) return Number(valueObj.doubleValue);
  if ("stringValue" in valueObj) return String(valueObj.stringValue);
  if ("timestampValue" in valueObj) return String(valueObj.timestampValue);
  if ("referenceValue" in valueObj) return String(valueObj.referenceValue);
  if ("bytesValue" in valueObj) return String(valueObj.bytesValue);
  if ("geoPointValue" in valueObj) return valueObj.geoPointValue;
  if ("arrayValue" in valueObj) {
    const values = Array.isArray(valueObj.arrayValue?.values)
      ? valueObj.arrayValue.values
      : [];
    return values.map((entry) => decodeFirestoreValue(entry));
  }
  if ("mapValue" in valueObj) {
    return decodeFirestoreFields(valueObj.mapValue?.fields ?? {});
  }
  return null;
}

/**
 * Decodes a Firestore REST `fields` map into a plain JS object.
 * @param {Record<string, Record<string, unknown>>} [fields] Raw Firestore fields map.
 * @return {Record<string, unknown>} Plain JS object.
 */
export function decodeFirestoreFields(fields = {}) {
  const result = {};
  for (const [key, val] of Object.entries(fields)) {
    result[key] = decodeFirestoreValue(val);
  }
  return result;
}

/**
 * Splits a plain payload (possibly containing FieldValue sentinels) into Firestore fields + transforms + delete masks.
 * @param {Record<string, unknown>} payload Plain input object.
 * @param {{prefix?: string, documentPath: string}} opts Options.
 * @return {{fields: Record<string, unknown>, fieldMasks: string[], fieldTransforms: Array<Record<string, unknown>>}} Encoded parts.
 */
function prepareWritePayload(payload, opts) {
  const prefix = opts.prefix ? `${opts.prefix}.` : "";
  const fields = {};
  const fieldMasks = [];
  const fieldTransforms = [];

  for (const [key, value] of Object.entries(payload ?? {})) {
    if (value === undefined) continue;
    const rawPath = `${prefix}${key}`;

    if (value === SERVER_TIMESTAMP) {
      fieldTransforms.push({
        fieldPath: formatFieldPath(rawPath),
        setToServerValue: "REQUEST_TIME",
      });
      continue;
    }

    if (value === DELETE_FIELD) {
      fieldMasks.push(formatFieldPath(rawPath));
      continue;
    }

    if (value instanceof FirestoreArrayTransform) {
      fieldTransforms.push({
        fieldPath: formatFieldPath(rawPath),
        [value.op]: {
          values: value.elements.map((el) => encodeFirestoreValue(el)),
        },
      });
      continue;
    }

    fields[key] = encodeFirestoreValue(value);
    fieldMasks.push(formatFieldPath(rawPath));
  }

  return {fields, fieldMasks, fieldTransforms};
}

/**
 * Extracts document ID from a full Firestore resource name.
 * @param {string} name Full Firestore document resource name.
 * @return {string} Trailing document ID.
 */
function extractDocId(name) {
  const clean = String(name ?? "");
  const idx = clean.lastIndexOf("/");
  return idx >= 0 ? clean.slice(idx + 1) : clean;
}

/**
 * Parses a Firestore REST API error JSON response cleanly.
 * @param {Response} response Fetch response.
 * @return {Promise<FirestoreRestError>} Structured FirestoreRestError.
 */
async function parseFirestoreError(response) {
  const payload = await response.json().catch(() => null);
  const err = Array.isArray(payload) ? payload[0]?.error : payload?.error;
  const code = String(err?.status ?? "UNKNOWN").toUpperCase();
  const message = String(
    err?.message ?? `Firestore request failed with status ${response.status}.`,
  );

  // Detect already-exists precondition errors returned as FAILED_PRECONDITION / ALREADY_EXISTS
  const normalizedCode =
    code === "ALREADY_EXISTS" ||
    message.toLowerCase().includes("already exists") ||
    message.toLowerCase().includes("entity already exists")
      ? "ALREADY_EXISTS"
      : code;

  return new FirestoreRestError(response.status, normalizedCode, message);
}

/**
 * Creates a Firestore REST v1 client scoped to a Firebase project and database.
 * Designed for Cloudflare Workers Free limits using `batchGet`, `commit`, and structured transactions.
 * @param {{
 *   projectId: string,
 *   databaseId?: string,
 *   getAccessToken: () => Promise<string>,
 *   fetchFn?: typeof fetch,
 *   onSubrequest?: () => void
 * }} config Client configuration.
 * @return {object} Firestore REST client API.
 */
export function createFirestoreRestClient(config) {
  const projectId = String(config?.projectId ?? "").trim();
  if (!projectId) {
    throw new Error("FirestoreRestClient requires projectId.");
  }
  const databaseId = String(config?.databaseId || "(default)").trim();
  const getAccessToken = config.getAccessToken;
  const fetchFn = config.fetchFn ?? ((...args) => globalThis.fetch(...args));
  const onSubrequest = typeof config.onSubrequest === "function"
    ? config.onSubrequest
    : () => {};

  const databaseRoot = `projects/${projectId}/databases/${databaseId}`;
  const documentsBaseUrl = `${FIRESTORE_API_BASE}/${databaseRoot}/documents`;

  function fullDocumentName(relativeDocPath) {
    const clean = String(relativeDocPath ?? "").replace(/^\/+/, "").trim();
    if (!clean) {
      throw new FirestoreRestError(
        400,
        "INVALID_ARGUMENT",
        "Document path cannot be empty.",
      );
    }
    return `${databaseRoot}/documents/${clean}`;
  }

  function decodeDocumentSnapshot(rawDoc, fallbackPath = "") {
    if (!rawDoc || !rawDoc.name) {
      return {
        exists: false,
        id: extractDocId(fallbackPath),
        path: fallbackPath.replace(/^\/+/, ""),
        name: fallbackPath ? fullDocumentName(fallbackPath) : "",
        data: undefined,
      };
    }
    const prefix = `${databaseRoot}/documents/`;
    const relativePath = rawDoc.name.startsWith(prefix)
      ? rawDoc.name.slice(prefix.length)
      : rawDoc.name;

    return {
      exists: true,
      id: extractDocId(rawDoc.name),
      path: relativePath,
      name: rawDoc.name,
      data: decodeFirestoreFields(rawDoc.fields ?? {}),
      createTime: rawDoc.createTime ?? null,
      updateTime: rawDoc.updateTime ?? null,
    };
  }

  async function authorizedFetch(url, init = {}) {
    const accessToken = await getAccessToken();
    onSubrequest();
    return fetchFn(url, {
      ...init,
      headers: {
        Authorization: `Bearer ${accessToken}`,
        Accept: "application/json",
        ...(init.headers ?? {}),
      },
    });
  }

  /**
   * Reads a single document (optionally inside a transaction). Returns `{ exists: false }` on 404.
   * @param {string} docPath Document path relative to `/documents`, e.g. `items/abc`.
   * @param {{transactionId?: string}} [opts] Options.
   * @return {Promise<object>} Snapshot object.
   */
  async function getDocument(docPath, opts = {}) {
    const cleanPath = String(docPath ?? "").replace(/^\/+/, "").trim();
    const url = new URL(`${documentsBaseUrl}/${cleanPath}`);
    if (opts.transactionId) {
      url.searchParams.set("transaction", opts.transactionId);
    }

    const response = await authorizedFetch(url.toString(), {method: "GET"});
    if (response.status === 404) {
      return {
        exists: false,
        id: extractDocId(cleanPath),
        path: cleanPath,
        name: fullDocumentName(cleanPath),
        data: undefined,
      };
    }
    if (!response.ok) {
      throw await parseFirestoreError(response);
    }
    const rawDoc = await response.json();
    return decodeDocumentSnapshot(rawDoc, cleanPath);
  }

  /**
   * Batch reads up to 100 documents in a single HTTP subrequest.
   * @param {string[]} docPaths Relative document paths.
   * @param {{transactionId?: string}} [opts] Options.
   * @return {Promise<Map<string, object>>} Map keyed by relative docPath.
   */
  async function batchGetDocuments(docPaths, opts = {}) {
    const uniquePaths = Array.from(
      new Set(
        (docPaths ?? [])
          .map((p) => String(p ?? "").replace(/^\/+/, "").trim())
          .filter(Boolean),
      ),
    );
    const result = new Map();
    if (uniquePaths.length === 0) {
      return result;
    }

    for (let i = 0; i < uniquePaths.length; i += 100) {
      const chunk = uniquePaths.slice(i, i + 100);
      const body = {
        documents: chunk.map((p) => fullDocumentName(p)),
      };
      if (opts.transactionId) {
        body.transaction = opts.transactionId;
      }

      const response = await authorizedFetch(`${documentsBaseUrl}:batchGet`, {
        method: "POST",
        headers: {"Content-Type": "application/json"},
        body: JSON.stringify(body),
      });

      if (!response.ok) {
        throw await parseFirestoreError(response);
      }

      const entries = await response.json();
      for (const entry of Array.isArray(entries) ? entries : []) {
        if (entry.found) {
          const snap = decodeDocumentSnapshot(entry.found);
          result.set(snap.path, snap);
        } else if (entry.missing) {
          const prefix = `${databaseRoot}/documents/`;
          const missingRel = entry.missing.startsWith(prefix)
            ? entry.missing.slice(prefix.length)
            : entry.missing;
          result.set(missingRel, {
            exists: false,
            id: extractDocId(missingRel),
            path: missingRel,
            name: entry.missing,
            data: undefined,
          });
        }
      }
    }

    return result;
  }

  /**
   * Runs a Firestore structured query under optional parent path (empty for root collections).
   * @param {string} parentPath Relative parent doc path (`""` for root, `"items/id"` for subcollections).
   * @param {{
   *   collectionId: string,
   *   where?: Array<{field: string, op: string, value: unknown}>,
   *   orderBy?: Array<{field: string, direction?: "ASCENDING" | "DESCENDING"}>,
   *   limit?: number
   * }} querySpec Query definition.
   * @param {{transactionId?: string}} [opts] Options.
   * @return {Promise<Array<object>>} Array of document snapshots.
   */
  async function runQuery(parentPath, querySpec, opts = {}) {
    const cleanParent = String(parentPath ?? "").replace(/^\/+/, "").trim();
    const url = cleanParent
      ? `${documentsBaseUrl}/${cleanParent}:runQuery`
      : `${documentsBaseUrl}:runQuery`;

    const structuredQuery = {
      from: [{collectionId: querySpec.collectionId}],
    };

    const filters = (querySpec.where ?? []).map((clause) => ({
      fieldFilter: {
        field: {fieldPath: formatFieldPath(clause.field)},
        op: clause.op,
        value: encodeFirestoreValue(clause.value),
      },
    }));

    if (filters.length === 1) {
      structuredQuery.where = filters[0];
    } else if (filters.length > 1) {
      structuredQuery.where = {
        compositeFilter: {
          op: "AND",
          filters,
        },
      };
    }

    if (Array.isArray(querySpec.orderBy) && querySpec.orderBy.length > 0) {
      structuredQuery.orderBy = querySpec.orderBy.map((ord) => ({
        field: {fieldPath: formatFieldPath(ord.field)},
        direction: ord.direction ?? "ASCENDING",
      }));
    }

    if (querySpec.startAfterName) {
      const cleanStartName = String(querySpec.startAfterName).trim();
      const fullStartName = cleanStartName.startsWith("projects/")
        ? cleanStartName
        : fullDocumentName(cleanStartName);
      structuredQuery.startAt = {
        before: false,
        values: [{referenceValue: fullStartName}],
      };
    }

    if (typeof querySpec.limit === "number" && querySpec.limit > 0) {
      structuredQuery.limit = querySpec.limit;
    }

    const body = {structuredQuery};
    if (opts.transactionId) {
      body.transaction = opts.transactionId;
    }

    const response = await authorizedFetch(url, {
      method: "POST",
      headers: {"Content-Type": "application/json"},
      body: JSON.stringify(body),
    });

    if (!response.ok) {
      throw await parseFirestoreError(response);
    }

    const rows = await response.json();
    const docs = [];
    for (const row of Array.isArray(rows) ? rows : []) {
      if (row.document) {
        docs.push(decodeDocumentSnapshot(row.document));
      }
    }
    return docs;
  }

  /**
   * Translates a high-level write op (`create`, `set`, `update`, `delete`) into Firestore REST Write + Transform objects.
   * @param {object} op High-level write descriptor.
   * @return {Array<Record<string, unknown>>} Firestore REST Write entries.
   */
  function buildRestWrites(op) {
    const docName = fullDocumentName(op.path);

    if (op.type === "delete") {
      const write = {delete: docName};
      if (op.currentDocument) {
        write.currentDocument = op.currentDocument;
      }
      return [write];
    }

    const {fields, fieldMasks, fieldTransforms} = prepareWritePayload(
      op.data ?? {},
      {documentPath: docName},
    );

    const write = {
      update: {
        name: docName,
        fields,
      },
    };

    if (op.type === "update") {
      write.updateMask = {fieldPaths: fieldMasks};
      write.currentDocument = op.currentDocument ?? {exists: true};
    } else if (op.type === "create") {
      write.currentDocument = op.currentDocument ?? {exists: false};
    } else if (op.type === "set" && op.merge === true) {
      write.updateMask = {fieldPaths: fieldMasks};
      if (op.currentDocument) {
        write.currentDocument = op.currentDocument;
      }
    } else if (op.currentDocument) {
      write.currentDocument = op.currentDocument;
    }

    if (fieldTransforms.length > 0) {
      write.updateTransforms = fieldTransforms;
    }

    return [write];
  }

  /**
   * Commits one or more write descriptors atomically in a single REST request.
   * @param {Array<object>} writeOps Write operations (`create`, `set`, `update`, `delete`).
   * @param {{transactionId?: string}} [opts] Options.
   * @return {Promise<object>} Commit response payload.
   */
  async function commitWrites(writeOps, opts = {}) {
    const writes = [];
    for (const op of writeOps ?? []) {
      writes.push(...buildRestWrites(op));
    }

    if (writes.length === 0 && !opts.transactionId) {
      return {writeResults: []};
    }

    const body = {writes};
    if (opts.transactionId) {
      body.transaction = opts.transactionId;
    }

    const response = await authorizedFetch(`${documentsBaseUrl}:commit`, {
      method: "POST",
      headers: {"Content-Type": "application/json"},
      body: JSON.stringify(body),
    });

    if (!response.ok) {
      throw await parseFirestoreError(response);
    }

    return response.json();
  }

  async function beginTransaction() {
    const response = await authorizedFetch(
      `${documentsBaseUrl}:beginTransaction`,
      {
        method: "POST",
        headers: {"Content-Type": "application/json"},
        body: JSON.stringify({options: {readWrite: {}}}),
      },
    );
    if (!response.ok) {
      throw await parseFirestoreError(response);
    }
    const payload = await response.json();
    const transactionId = String(payload?.transaction ?? "").trim();
    if (!transactionId) {
      throw new FirestoreRestError(
        502,
        "INTERNAL",
        "Firestore beginTransaction did not return a transaction ID.",
      );
    }
    return transactionId;
  }

  async function rollbackTransaction(transactionId) {
    if (!transactionId) return;
    await authorizedFetch(`${documentsBaseUrl}:rollback`, {
      method: "POST",
      headers: {"Content-Type": "application/json"},
      body: JSON.stringify({transaction: transactionId}),
    }).catch(() => undefined);
  }

  /**
   * Executes a read-write atomic transaction matching Admin SDK `db.runTransaction` semantics.
   * Retries transient `ABORTED` conflicts up to `maxAttempts`.
   * @param {(tx: object) => Promise<unknown>} callback Transaction function receiving `tx`.
   * @param {{maxAttempts?: number}} [opts] Options.
   * @return {Promise<unknown>} Callback return value.
   */
  async function runInTransaction(callback, opts = {}) {
    const maxAttempts = opts.maxAttempts ?? 3;
    let lastError;

    for (let attempt = 1; attempt <= maxAttempts; attempt++) {
      const transactionId = await beginTransaction();
      const pendingWrites = [];

      const tx = {
        get: (docPath) => getDocument(docPath, {transactionId}),
        batchGet: (docPaths) => batchGetDocuments(docPaths, {transactionId}),
        query: (parentPath, querySpec) =>
          runQuery(parentPath, querySpec, {transactionId}),
        create: (path, data) => {
          pendingWrites.push({type: "create", path, data});
        },
        set: (path, data, setOpts = {}) => {
          pendingWrites.push({
            type: "set",
            path,
            data,
            merge: Boolean(setOpts.merge),
          });
        },
        update: (path, data) => {
          pendingWrites.push({type: "update", path, data});
        },
        delete: (path) => {
          pendingWrites.push({type: "delete", path});
        },
      };

      try {
        const result = await callback(tx);
        await commitWrites(pendingWrites, {transactionId});
        return result;
      } catch (error) {
        await rollbackTransaction(transactionId);
        lastError = error;
        const isAborted =
          error instanceof FirestoreRestError && error.code === "ABORTED";
        if (!isAborted || attempt >= maxAttempts) {
          throw error;
        }
      }
    }

    throw lastError;
  }

  return {
    getDocument,
    batchGetDocuments,
    runQuery,
    commitWrites,
    runInTransaction,
    createDocument: (path, data) =>
      commitWrites([{type: "create", path, data}]),
    setDocument: (path, data, opts = {}) =>
      commitWrites([{type: "set", path, data, merge: Boolean(opts.merge)}]),
    updateDocument: (path, data) =>
      commitWrites([{type: "update", path, data}]),
    deleteDocument: (path) =>
      commitWrites([{type: "delete", path}]),
  };
}
