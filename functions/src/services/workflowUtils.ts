import {getApps, initializeApp} from "firebase-admin/app";
import {getAppCheck} from "firebase-admin/app-check";
import {getAuth} from "firebase-admin/auth";
import type {DecodedIdToken} from "firebase-admin/auth";
import {FieldValue, getFirestore} from "firebase-admin/firestore";
import type {Request, Response} from "firebase-functions/v2/https";

if (getApps().length === 0) {
  initializeApp();
}

const db = getFirestore();

/**
 * Custom domain error carrying an HTTP status code for HTTPS triggers.
 */
export class WorkflowError extends Error {
  readonly statusCode: number;

  /**
   * Creates a workflow error with an HTTP status code.
   * @param {number} statusCode HTTP status code.
   * @param {string} message Error description.
   */
  constructor(statusCode: number, message: string) {
    super(message);
    this.statusCode = statusCode;
  }
}

/**
 * Verifies Firebase App Check header when ENFORCE_APP_CHECK=true is enabled.
 * Left optional when disabled so local emulators and pre-rollout debug builds
 * continue operating until App Check is enabled in Firebase Console.
 * @param {Request} req Express-style Firebase HTTP request.
 */
export async function verifyAppCheckIfEnforced(req: Request): Promise<void> {
  if (process.env.ENFORCE_APP_CHECK !== "true") {
    return;
  }
  const appCheckToken = String(req.headers["x-firebase-appcheck"] ?? "").trim();
  if (!appCheckToken) {
    throw new WorkflowError(401, "Missing Firebase App Check token.");
  }
  try {
    await getAppCheck().verifyToken(appCheckToken);
  } catch {
    throw new WorkflowError(401, "Invalid Firebase App Check token.");
  }
}

/**
 * Enforces a fixed-window per-user rate limit backed by Firestore.
 * @param {string} uid Authenticated user ID.
 * @param {string} action Endpoint/action identifier.
 * @param {number} maxRequests Maximum allowed calls per window.
 * @param {number} windowMs Window duration in milliseconds.
 */
export async function enforceRateLimit(
  uid: string,
  action: string,
  maxRequests: number,
  windowMs = 60_000,
): Promise<void> {
  const cleanUid = uid.trim();
  if (!cleanUid) {
    throw new WorkflowError(401, "Authentication is required.");
  }
  const bucketRef = db.collection("_rateLimits").doc(`${cleanUid}_${action}`);
  const now = Date.now();

  await db.runTransaction(async (tx) => {
    const snap = await tx.get(bucketRef);
    const data = snap.data();
    const windowStart = Number(data?.windowStartMs ?? 0);
    const currentCount = Number(data?.count ?? 0);

    if (!snap.exists || now - windowStart >= windowMs) {
      tx.set(bucketRef, {
        uid: cleanUid,
        action,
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

    tx.update(bucketRef, {
      count: currentCount + 1,
      updatedAt: FieldValue.serverTimestamp(),
    });
  });
}

/**
 * Verifies a Firebase Auth Bearer token and returns the decoded ID token.
 * @param {Request} req Express-style Firebase HTTP request.
 * @return {Promise<DecodedIdToken>} Verified decoded token including claims.
 */
export async function verifyBearerTokenClaims(
  req: Request,
): Promise<DecodedIdToken> {
  const authHeader = req.headers.authorization ?? "";
  if (!authHeader.startsWith("Bearer ")) {
    throw new WorkflowError(401, "Missing Bearer authorization token.");
  }

  const token = authHeader.slice("Bearer ".length).trim();
  if (!token) {
    throw new WorkflowError(401, "Empty authorization token.");
  }

  return getAuth().verifyIdToken(token);
}

/**
 * Verifies a Firebase Auth Bearer token and returns the authenticated UID.
 * @param {Request} req Express-style Firebase HTTP request.
 * @return {Promise<string>} Verified Firebase UID.
 */
export async function verifyBearerUser(req: Request): Promise<string> {
  const decoded = await verifyBearerTokenClaims(req);
  return decoded.uid;
}

/**
 * Sends a structured JSON error response for HTTPS workflow endpoints.
 * @param {Response} res HTTP response.
 * @param {unknown} error Caught error.
 */
export function handleWorkflowHttpError(res: Response, error: unknown): void {
  if (error instanceof WorkflowError) {
    res.status(error.statusCode).json({error: error.message});
    return;
  }

  const message =
    error instanceof Error ? error.message : "Unexpected server error.";
  res.status(500).json({error: message});
}
