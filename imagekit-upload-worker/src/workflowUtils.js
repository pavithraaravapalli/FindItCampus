import {AuthError} from "./firebaseAuth.js";
import {FieldValue, FirestoreRestError} from "./firestoreRestClient.js";
import {GeminiApiError} from "./geminiEmbeddings.js";
import {ServiceAuthError} from "./googleServiceAuth.js";

const DEFAULT_MAX_JSON_BYTES = 32 * 1024;
const RECENT_AUTH_WINDOW_SECONDS = 900;

export class WorkflowError extends Error {
  /**
   * @param {number} statusCode HTTP status code.
   * @param {string} message Safe client-facing error message.
   */
  constructor(statusCode, message) {
    super(message);
    this.name = "WorkflowError";
    this.statusCode = statusCode;
  }
}

/**
 * Builds a JSON HTTP response with strict security headers and no caching.
 * @param {number} status HTTP status code.
 * @param {unknown} payload JSON-serializable body.
 * @param {Record<string, string>} [extraHeaders] Optional headers (e.g. Allow).
 * @return {Response} HTTP response.
 */
export function jsonResponse(status, payload, extraHeaders = {}) {
  return new Response(JSON.stringify(payload), {
    status,
    headers: {
      "Content-Type": "application/json; charset=utf-8",
      "Cache-Control": "no-store",
      "X-Content-Type-Options": "nosniff",
      ...extraHeaders,
    },
  });
}

/**
 * Maps known Worker domain/auth errors to safe HTTP JSON responses without leaking secrets or stacks.
 * @param {unknown} error Caught exception.
 * @return {Response} Safe JSON error response.
 */
export function handleWorkflowError(error) {
  if (error instanceof WorkflowError) {
    return jsonResponse(error.statusCode, {error: error.message});
  }
  if (error instanceof AuthError) {
    return jsonResponse(error.status, {error: error.message});
  }
  if (error instanceof ServiceAuthError) {
    return jsonResponse(error.status, {error: "Backend authentication configuration error."});
  }
  if (error instanceof GeminiApiError) {
    return jsonResponse(error.status, {error: error.message});
  }
  if (error instanceof FirestoreRestError) {
    const status = error.code === "ABORTED" ? 409 : error.status >= 400 && error.status < 500 ? 502 : 503;
    return jsonResponse(status, {error: "Database request could not be completed. Please try again."});
  }
  return jsonResponse(500, {error: "Unexpected server processing error."});
}

/**
 * Parses and validates a JSON object request body with bounded payload size.
 * @param {Request} request Incoming HTTP request.
 * @param {number} [maxBytes] Max allowed body length in characters/bytes.
 * @return {Promise<Record<string, unknown>>} Parsed JSON object.
 */
export async function parseJsonObjectBody(
  request,
  maxBytes = DEFAULT_MAX_JSON_BYTES,
) {
  const contentType = String(request.headers.get("content-type") ?? "");
  const mimeType = contentType.split(";")[0].trim().toLowerCase();
  if (mimeType !== "application/json") {
    throw new WorkflowError(400, "Content-Type must be application/json.");
  }

  const rawLength = request.headers.get("content-length");
  if (rawLength !== null) {
    const parsedLength = Number(rawLength);
    if (
      !Number.isFinite(parsedLength) ||
      parsedLength < 0 ||
      parsedLength > maxBytes
    ) {
      throw new WorkflowError(400, "Invalid Content-Length header.");
    }
  }

  let rawBody;
  try {
    rawBody = await request.text();
  } catch {
    throw new WorkflowError(400, "Unable to read JSON request body.");
  }

  if (!rawBody || rawBody.length > maxBytes) {
    throw new WorkflowError(400, "Request body is empty or exceeds maximum size.");
  }

  let parsed;
  try {
    parsed = JSON.parse(rawBody);
  } catch {
    throw new WorkflowError(400, "Invalid JSON request body.");
  }

  if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
    throw new WorkflowError(400, "Request body must be a JSON object.");
  }

  return parsed;
}

/**
 * Verifies the Bearer Firebase ID token and optionally enforces admin custom claims or recent auth.
 * Never accepts a client-supplied UID.
 * @param {Request} request Incoming HTTP request.
 * @param {{verifyIdToken: Function}} verifier Firebase token verifier.
 * @param {string} projectId Expected Firebase project ID.
 * @param {{requireAdmin?: boolean, maxAuthAgeSeconds?: number, nowSeconds?: number}} [opts] Options.
 * @return {Promise<{uid: string, claims: Record<string, unknown>, isAdmin: boolean}>} Verified caller.
 */
export async function authenticateRequest(
  request,
  verifier,
  projectId,
  opts = {},
) {
  const verified = await verifier.verifyIdToken(
    request.headers.get("Authorization"),
    {
      projectId,
      nowSeconds: opts.nowSeconds,
    },
  );

  const isAdmin = verified.claims?.admin === true;
  if (opts.requireAdmin && !isAdmin) {
    throw new WorkflowError(403, "Admin custom claim is required.");
  }

  if (typeof opts.maxAuthAgeSeconds === "number") {
    const authTime = Number(verified.claims?.auth_time ?? 0);
    const nowSeconds =
      typeof opts.nowSeconds === "number"
        ? opts.nowSeconds
        : Math.floor(Date.now() / 1000);
    if (!Number.isFinite(authTime) || authTime <= 0 || nowSeconds - authTime > opts.maxAuthAgeSeconds) {
      throw new WorkflowError(
        403,
        "Recent reauthentication is required before performing this action.",
      );
    }
  }

  return {
    uid: verified.uid,
    claims: verified.claims ?? {},
    isAdmin,
  };
}

export {RECENT_AUTH_WINDOW_SECONDS};

/**
 * Enforces a fixed-window per-user rate limit backed by Firestore transactions (`_rateLimits/{uid}_{action}`).
 * Uses at most one transaction round-trip (beginTransaction + get + commit).
 * @param {object} firestore Firestore REST client.
 * @param {string} uid Verified caller Firebase UID.
 * @param {string} action Logical endpoint action name.
 * @param {number} maxRequests Allowed calls per window.
 * @param {{windowMs?: number, nowMs?: number}} [opts] Options.
 */
export async function enforceRateLimit(
  firestore,
  uid,
  action,
  maxRequests,
  opts = {},
) {
  const cleanUid = String(uid ?? "").trim();
  const cleanAction = String(action ?? "").trim();
  if (!cleanUid) {
    throw new WorkflowError(401, "Authentication is required.");
  }
  if (!cleanAction) {
    throw new WorkflowError(500, "Rate limit action identifier is missing.");
  }

  const windowMs = opts.windowMs ?? 60_000;
  const now = typeof opts.nowMs === "number" ? opts.nowMs : Date.now();
  const bucketPath = `_rateLimits/${cleanUid}_${cleanAction}`;

  await firestore.runInTransaction(async (tx) => {
    const snap = await tx.get(bucketPath);
    const data = snap.data ?? {};
    const windowStart = Number(data.windowStartMs ?? 0);
    const currentCount = Number(data.count ?? 0);

    if (!snap.exists || now - windowStart >= windowMs) {
      tx.set(bucketPath, {
        uid: cleanUid,
        action: cleanAction,
        windowStartMs: now,
        count: 1,
        updatedAt: FieldValue.serverTimestamp(),
      });
      return;
    }

    if (currentCount >= maxRequests) {
      throw new WorkflowError(
        429,
        "Too many requests. Please wait a minute and try again.",
      );
    }

    tx.update(bucketPath, {
      count: currentCount + 1,
      updatedAt: FieldValue.serverTimestamp(),
    });
  });
}
