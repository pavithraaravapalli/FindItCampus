import {AuthError, createFirebaseTokenVerifier} from "./firebaseAuth.js";
import {
  processEnsureConversation,
  processMessageSent,
  processToggleConversationBlock,
} from "./chatHandlers.js";
import {
  listMatchesForUser,
  processCleanupDeletedItem,
  processDismissMatch,
  processItemForMatches,
} from "./matchesHandlers.js";
import {
  processDeleteUserAccount,
  processModerateAbuseReport,
  processUpdateHelpDeskConfig,
} from "./moderationAndAccountHandlers.js";
import {
  processCancelClaim,
  processCompleteHandover,
  processRespondToClaimReview,
  processReviewClaim,
  processSubmitClaim,
} from "./claimsHandlers.js";
import {createFcmDispatcher} from "./fcmClient.js";
import {createFirestoreRestClient} from "./firestoreRestClient.js";
import {
  createGoogleServiceAuth,
  resolveServiceAccountConfig,
} from "./googleServiceAuth.js";
import {
  extractAndValidateImageUpload,
  UploadValidationError,
} from "./imageValidation.js";
import {
  deleteOwnedImageFromImageKit,
  ImageKitApiError,
  ImageKitUploadError,
  resolveExpectedDeleteFolder,
  uploadToImageKit,
  validateImageKitFileId,
} from "./imagekitClient.js";
import {
  authenticateRequest,
  enforceRateLimit,
  handleWorkflowError,
  parseJsonObjectBody,
  RECENT_AUTH_WINDOW_SECONDS,
} from "./workflowUtils.js";

const DEFAULT_FIREBASE_PROJECT_ID = "findit-campus-f5785";
const MAX_DELETE_JSON_BYTES = 16 * 1024;

/**
 * Extracts and validates the JSON body (`fileId` and optional `purpose`) for deletion.
 * Ignores any client-supplied ownerId or filePath fields.
 * @param {Request} request Incoming HTTP request.
 * @return {Promise<{fileId: string, purpose: unknown}>} Validated delete payload.
 */
async function extractDeletePayload(request) {
  const contentType = String(request.headers.get("content-type") ?? "");
  const mimeType = contentType.split(";")[0].trim().toLowerCase();
  if (mimeType !== "application/json") {
    throw new ImageKitApiError(400, "Content-Type must be application/json.");
  }

  const rawLength = request.headers.get("content-length");
  if (rawLength !== null) {
    const parsedLength = Number(rawLength);
    if (
      !Number.isFinite(parsedLength) ||
      parsedLength <= 0 ||
      parsedLength > MAX_DELETE_JSON_BYTES
    ) {
      throw new ImageKitApiError(400, "Invalid Content-Length header.");
    }
  }

  let rawBody;
  try {
    rawBody = await request.text();
  } catch {
    throw new ImageKitApiError(400, "Unable to read JSON request body.");
  }

  if (!rawBody || rawBody.length > MAX_DELETE_JSON_BYTES) {
    throw new ImageKitApiError(400, "Invalid JSON request body.");
  }

  let parsed;
  try {
    parsed = JSON.parse(rawBody);
  } catch {
    throw new ImageKitApiError(400, "Invalid JSON request body.");
  }

  if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
    throw new ImageKitApiError(400, "Request body must be a JSON object.");
  }

  const fileId = validateImageKitFileId(parsed.fileId);
  resolveExpectedDeleteFolder(parsed.purpose);
  return {fileId, purpose: parsed.purpose ?? null};
}

/**
 * Builds a JSON HTTP response with strict no-store security headers.
 * @param {number} status HTTP status code.
 * @param {unknown} payload JSON-serializable body.
 * @param {Record<string, string>} [extraHeaders] Optional headers (e.g., Allow).
 * @return {Response} HTTP response.
 */
function jsonResponse(status, payload, extraHeaders = {}) {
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

const AUTHENTICATED_POST_ROUTES = new Map([
  [
    "/api/claims/submit",
    {
      action: "submitClaim",
      rateLimit: 10,
      run: async (deps, uid, body) => ({
        claim: await processSubmitClaim(deps, uid, body),
      }),
    },
  ],
  [
    "/api/claims/review",
    {
      action: "reviewClaim",
      rateLimit: 20,
      run: async (deps, uid, body) => ({
        status: await processReviewClaim(deps, uid, body),
      }),
    },
  ],
  [
    "/api/claims/respond",
    {
      action: "respondToClaimReview",
      rateLimit: 15,
      run: async (deps, uid, body) => ({
        status: await processRespondToClaimReview(deps, uid, body),
      }),
    },
  ],
  [
    "/api/claims/cancel",
    {
      action: "cancelClaim",
      rateLimit: 15,
      run: async (deps, uid, body) => ({
        status: await processCancelClaim(deps, uid, body),
      }),
    },
  ],
  [
    "/api/claims/handover",
    {
      action: "completeHandover",
      rateLimit: 15,
      run: async (deps, uid, body) => ({
        status: await processCompleteHandover(deps, uid, body),
      }),
    },
  ],
  [
    "/api/conversations/ensure",
    {
      action: "ensureConversation",
      rateLimit: 20,
      run: async (deps, uid, body) => ({
        conversation: await processEnsureConversation(deps, uid, body),
      }),
    },
  ],
  [
    "/api/conversations/block",
    {
      action: "toggleConversationBlock",
      rateLimit: 20,
      run: async (deps, uid, body) => ({
        blocked: await processToggleConversationBlock(deps, uid, body),
      }),
    },
  ],
  [
    "/api/conversations/message-sent",
    {
      action: "notifyMessageSent",
      rateLimit: 60,
      run: async (deps, uid, body) => processMessageSent(deps, uid, body),
    },
  ],
  [
    "/api/matches/process",
    {
      action: "processItemMatches",
      rateLimit: 30,
      run: async (deps, uid, body) => processItemForMatches(deps, uid, body),
    },
  ],
  [
    "/api/matches/dismiss",
    {
      action: "dismissMatch",
      rateLimit: 30,
      run: async (deps, uid, body) => ({
        status: await processDismissMatch(deps, uid, body),
      }),
    },
  ],
  [
    "/api/items/cleanup",
    {
      action: "cleanupDeletedItem",
      rateLimit: 20,
      run: async (deps, uid, body) =>
        processCleanupDeletedItem(deps, uid, body),
    },
  ],
  [
    "/api/moderation/report",
    {
      action: "moderateAbuseReport",
      rateLimit: 30,
      authOptions: {requireAdmin: true},
      run: async (deps, uid, body, caller) =>
        processModerateAbuseReport(deps, caller, body),
    },
  ],
  [
    "/api/admin/helpdesk",
    {
      action: "updateHelpDeskConfig",
      rateLimit: 10,
      authOptions: {requireAdmin: true},
      run: async (deps, uid, body, caller) => ({
        config: await processUpdateHelpDeskConfig(deps, caller, body),
      }),
    },
  ],
  [
    "/api/account/delete",
    {
      action: "deleteUserAccount",
      rateLimit: 15,
      authOptions: {maxAuthAgeSeconds: RECENT_AUTH_WINDOW_SECONDS},
      run: async (deps, uid) => processDeleteUserAccount(deps, uid),
    },
  ],
]);

/**
 * Creates a Cloudflare Worker fetch handler with injectable fetch/verifier/serviceAuth dependencies.
 * @param {{
 *   fetchFn?: typeof fetch,
 *   verifier?: {verifyIdToken: Function},
 *   serviceAuth?: {getAccessToken: Function}
 * }} [deps] Dependencies.
 * @return {(request: Request, env: Record<string, string>) => Promise<Response>} Fetch handler.
 */
export function createWorkerHandler(deps = {}) {
  const fetchFn = deps.fetchFn ?? ((...args) => globalThis.fetch(...args));
  const verifier = deps.verifier ?? createFirebaseTokenVerifier({fetchFn});
  const serviceAuth = deps.serviceAuth ?? createGoogleServiceAuth({fetchFn});

  return async function handleRequest(request, env = {}) {
    const url = new URL(request.url);
    const pathname = url.pathname;
    const method = request.method.toUpperCase();

    if (pathname === "/health") {
      if (method !== "GET") {
        return jsonResponse(
          405,
          {error: "Method not allowed."},
          {Allow: "GET"},
        );
      }
      return jsonResponse(200, {status: "ok"});
    }

    if (pathname === "/upload") {
      if (method !== "POST") {
        return jsonResponse(
          405,
          {error: "Method not allowed."},
          {Allow: "POST"},
        );
      }

      const projectId = String(
        env.FIREBASE_PROJECT_ID ?? DEFAULT_FIREBASE_PROJECT_ID,
      ).trim();
      const privateKey = String(env.IMAGEKIT_PRIVATE_KEY ?? "").trim();
      const urlEndpoint = String(env.IMAGEKIT_URL_ENDPOINT ?? "").trim();

      if (!projectId || !privateKey || !urlEndpoint) {
        return jsonResponse(500, {
          error: "Upload service configuration is incomplete.",
        });
      }

      try {
        const verified = await verifier.verifyIdToken(
          request.headers.get("Authorization"),
          {projectId},
        );

        const validatedUpload = await extractAndValidateImageUpload(
          request,
          verified.uid,
        );

        const uploadResult = await uploadToImageKit({
          file: validatedUpload.file,
          fileName: validatedUpload.fileName,
          folder: validatedUpload.folder,
          mimeType: validatedUpload.mimeType,
          size: validatedUpload.size,
          privateKey,
          urlEndpoint,
          fetchFn,
        });

        return jsonResponse(200, uploadResult);
      } catch (error) {
        if (
          error instanceof AuthError ||
          error instanceof UploadValidationError ||
          error instanceof ImageKitUploadError
        ) {
          return jsonResponse(error.status, {error: error.message});
        }
        return jsonResponse(500, {error: "Unexpected upload processing error."});
      }
    }

    if (pathname === "/delete") {
      if (method !== "POST") {
        return jsonResponse(
          405,
          {error: "Method not allowed."},
          {Allow: "POST"},
        );
      }

      const projectId = String(
        env.FIREBASE_PROJECT_ID ?? DEFAULT_FIREBASE_PROJECT_ID,
      ).trim();
      const privateKey = String(env.IMAGEKIT_PRIVATE_KEY ?? "").trim();

      if (!projectId || !privateKey) {
        return jsonResponse(500, {
          error: "Delete service configuration is incomplete.",
        });
      }

      try {
        const verified = await verifier.verifyIdToken(
          request.headers.get("Authorization"),
          {projectId},
        );

        const {fileId, purpose} = await extractDeletePayload(request);
        const deleteResult = await deleteOwnedImageFromImageKit({
          fileId,
          verifiedUid: verified.uid,
          purpose,
          privateKey,
          fetchFn,
        });

        return jsonResponse(200, deleteResult);
      } catch (error) {
        if (
          error instanceof AuthError ||
          error instanceof ImageKitApiError
        ) {
          return jsonResponse(error.status, {error: error.message});
        }
        return jsonResponse(500, {error: "Unexpected delete processing error."});
      }
    }

    if (pathname === "/api/matches") {
      if (method !== "GET") {
        return jsonResponse(
          405,
          {error: "Method not allowed."},
          {Allow: "GET"},
        );
      }

      const projectId = String(
        env.FIREBASE_PROJECT_ID ?? DEFAULT_FIREBASE_PROJECT_ID,
      ).trim();

      try {
        resolveServiceAccountConfig(env, projectId);
        const caller = await authenticateRequest(request, verifier, projectId);
        const getAccessToken = () =>
          serviceAuth.getAccessToken(env, {projectId});
        const firestore = createFirestoreRestClient({
          projectId,
          getAccessToken,
          fetchFn,
          onSubrequest: deps.onSubrequest,
        });
        await enforceRateLimit(firestore, caller.uid, "listMatches", 30);
        const matches = await listMatchesForUser({firestore}, caller.uid, url);
        return jsonResponse(200, {matches});
      } catch (error) {
        return handleWorkflowError(error);
      }
    }

    const apiRoute = AUTHENTICATED_POST_ROUTES.get(pathname);
    if (apiRoute) {
      if (method !== "POST") {
        return jsonResponse(
          405,
          {error: "Method not allowed."},
          {Allow: "POST"},
        );
      }

      const projectId = String(
        env.FIREBASE_PROJECT_ID ?? DEFAULT_FIREBASE_PROJECT_ID,
      ).trim();

      try {
        resolveServiceAccountConfig(env, projectId);
        const caller = await authenticateRequest(
          request,
          verifier,
          projectId,
          apiRoute.authOptions ?? {},
        );
        const body = await parseJsonObjectBody(request);

        let requestSubrequests = 0;
        const trackSubrequest = () => {
          requestSubrequests++;
          deps.onSubrequest?.();
        };
        const getAccessToken = () =>
          serviceAuth.getAccessToken(env, {projectId});
        const firestore = createFirestoreRestClient({
          projectId,
          getAccessToken,
          fetchFn,
          onSubrequest: trackSubrequest,
        });
        const notifications = createFcmDispatcher({
          projectId,
          firestore,
          getAccessToken,
          fetchFn,
        });
        const gemini = {
          apiKey: String(env.GEMINI_API_KEY ?? "").trim(),
          useMockEmbeddings: env.FINDIT_USE_MOCK_EMBEDDINGS === "true",
          fetchFn,
        };

        await enforceRateLimit(
          firestore,
          caller.uid,
          apiRoute.action,
          apiRoute.rateLimit,
        );
        const payload = await apiRoute.run(
          {
            firestore,
            notifications,
            gemini,
            getSubrequestsRemaining: () => Math.max(0, 48 - requestSubrequests),
            moderationPageLimit: deps.moderationPageLimit,
            moderationMaxWritesPerPass: deps.moderationMaxWritesPerPass,
            accountDeleteMaxEffectsPerPass: deps.accountDeleteMaxEffectsPerPass,
          },
          caller.uid,
          body,
          caller,
        );
        return jsonResponse(200, payload);
      } catch (error) {
        return handleWorkflowError(error);
      }
    }

    return jsonResponse(404, {error: "Not found."});
  };
}

const defaultHandler = createWorkerHandler();

export default {
  fetch(request, env) {
    return defaultHandler(request, env);
  },
};
