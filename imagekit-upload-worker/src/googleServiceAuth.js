const DEFAULT_TOKEN_URI = "https://oauth2.googleapis.com/token";
const DEFAULT_SCOPES = [
  "https://www.googleapis.com/auth/datastore",
  "https://www.googleapis.com/auth/firebase.messaging",
];
const TOKEN_REFRESH_MARGIN_MS = 60_000;
const ASSERTION_LIFETIME_SECONDS = 3600;

export class ServiceAuthError extends Error {
  /**
   * @param {number} status HTTP status code.
   * @param {string} message Safe internal/diagnostic error message without credentials.
   */
  constructor(status, message) {
    super(message);
    this.name = "ServiceAuthError";
    this.status = status;
  }
}

/**
 * Encodes bytes or UTF-8 string into unpadded Base64URL.
 * @param {string | Uint8Array} input Input text or bytes.
 * @return {string} Base64URL string.
 */
function toBase64Url(input) {
  const bytes =
    typeof input === "string" ? new TextEncoder().encode(input) : input;
  let binary = "";
  for (let i = 0; i < bytes.length; i++) {
    binary += String.fromCharCode(bytes[i]);
  }
  return btoa(binary)
    .replace(/\+/g, "-")
    .replace(/\//g, "_")
    .replace(/=+$/g, "");
}

/**
 * Parses a PKCS#8 PEM private key into DER bytes.
 * @param {string} pemText Raw or escaped PEM private key string.
 * @return {Uint8Array} PKCS#8 DER bytes.
 */
function pemToPkcs8Bytes(pemText) {
  const normalized = String(pemText ?? "")
    .replace(/\\n/g, "\n")
    .trim();
  const match =
    /-----BEGIN PRIVATE KEY-----([\s\S]+?)-----END PRIVATE KEY-----/.exec(
      normalized,
    );
  if (!match) {
    throw new ServiceAuthError(
      500,
      "Service account private key format is invalid.",
    );
  }
  const base64Body = match[1].replace(/\s+/g, "");
  let binary;
  try {
    binary = atob(base64Body);
  } catch {
    throw new ServiceAuthError(
      500,
      "Service account private key Base64 decoding failed.",
    );
  }
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) {
    bytes[i] = binary.charCodeAt(i);
  }
  return bytes;
}

/**
 * Computes a short hex fingerprint using Web Crypto so keys can be indexed without storing raw secrets.
 * @param {string} value Secret text to fingerprint.
 * @return {Promise<string>} Hex SHA-256 fingerprint.
 */
export async function sha256Hex(value) {
  const digest = await crypto.subtle.digest(
    "SHA-256",
    new TextEncoder().encode(String(value)),
  );
  return Array.from(new Uint8Array(digest))
    .map((b) => b.toString(16).padStart(2, "0"))
    .join("");
}

/**
 * Extracts and validates Google service-account configuration from Worker env bindings.
 * Supports either FIREBASE_SERVICE_ACCOUNT_JSON or split FIREBASE_CLIENT_EMAIL + FIREBASE_PRIVATE_KEY.
 * @param {Record<string, string | undefined>} env Worker environment bindings.
 * @param {string} [expectedProjectId] Optional Firebase project ID to enforce matching JSON project_id.
 * @return {{clientEmail: string, privateKey: string, tokenUri: string, projectId: string}} Config.
 */
export function resolveServiceAccountConfig(env, expectedProjectId = "") {
  const expectedProject = String(
    expectedProjectId || env?.FIREBASE_PROJECT_ID || "",
  ).trim();
  const rawJson = String(env?.FIREBASE_SERVICE_ACCOUNT_JSON ?? "").trim();

  if (rawJson) {
    let parsed;
    try {
      parsed = JSON.parse(rawJson);
    } catch {
      throw new ServiceAuthError(
        500,
        "FIREBASE_SERVICE_ACCOUNT_JSON is not valid JSON.",
      );
    }

    if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
      throw new ServiceAuthError(
        500,
        "FIREBASE_SERVICE_ACCOUNT_JSON must be a JSON object.",
      );
    }

    const clientEmail = String(parsed.client_email ?? "").trim();
    const privateKey = String(parsed.private_key ?? "").trim();
    const tokenUri = String(parsed.token_uri ?? DEFAULT_TOKEN_URI).trim();
    const jsonProjectId = String(parsed.project_id ?? "").trim();

    if (!clientEmail || !privateKey) {
      throw new ServiceAuthError(
        500,
        "Service account JSON is missing client_email or private_key.",
      );
    }
    if (
      expectedProject &&
      jsonProjectId &&
      jsonProjectId !== expectedProject
    ) {
      throw new ServiceAuthError(
        500,
        "Service account project_id does not match configured FIREBASE_PROJECT_ID.",
      );
    }

    return {
      clientEmail,
      privateKey,
      tokenUri: tokenUri || DEFAULT_TOKEN_URI,
      projectId: jsonProjectId || expectedProject,
    };
  }

  const clientEmail = String(env?.FIREBASE_CLIENT_EMAIL ?? "").trim();
  const privateKey = String(env?.FIREBASE_PRIVATE_KEY ?? "").trim();
  if (!clientEmail || !privateKey) {
    throw new ServiceAuthError(
      500,
      "Service account credentials are not configured.",
    );
  }

  return {
    clientEmail,
    privateKey,
    tokenUri: DEFAULT_TOKEN_URI,
    projectId: expectedProject,
  };
}

/**
 * Creates a Google OAuth 2.0 access-token provider using Web Crypto RS256 JWT assertions.
 * Caches imported signing keys and access tokens safely in isolate memory.
 * @param {{fetchFn?: typeof fetch, nowMsFn?: () => number, scopes?: string[]}} [options] Dependencies.
 * @return {{getAccessToken: Function, clearCache: Function}} Token provider API.
 */
export function createGoogleServiceAuth(options = {}) {
  const fetchFn = options.fetchFn ?? ((...args) => globalThis.fetch(...args));
  const nowMsFn = options.nowMsFn ?? (() => Date.now());
  const defaultScopes = options.scopes ?? DEFAULT_SCOPES;

  /** @type {Map<string, CryptoKey>} */
  const signingKeyCache = new Map();
  /** @type {Map<string, {accessToken: string, expiresAtMs: number}>} */
  const tokenCache = new Map();
  /** @type {Map<string, Promise<string>>} */
  const inFlightRequests = new Map();

  /**
   * Imports or retrieves cached RS256 signing CryptoKey.
   * @param {string} clientEmail Service account email.
   * @param {string} privateKeyPem PKCS#8 PEM key.
   * @return {Promise<{key: CryptoKey, keyFingerprint: string}>} Imported key & fingerprint.
   */
  async function getSigningKey(clientEmail, privateKeyPem) {
    const keyFingerprint = await sha256Hex(`${clientEmail}:${privateKeyPem}`);
    const existing = signingKeyCache.get(keyFingerprint);
    if (existing) {
      return {key: existing, keyFingerprint};
    }

    const pkcs8Bytes = pemToPkcs8Bytes(privateKeyPem);
    let cryptoKey;
    try {
      cryptoKey = await crypto.subtle.importKey(
        "pkcs8",
        pkcs8Bytes,
        {name: "RSASSA-PKCS1-v1_5", hash: "SHA-256"},
        false,
        ["sign"],
      );
    } catch {
      throw new ServiceAuthError(
        500,
        "Unable to import service account PKCS#8 private key.",
      );
    }

    signingKeyCache.set(keyFingerprint, cryptoKey);
    return {key: cryptoKey, keyFingerprint};
  }

  /**
   * Signs an RS256 OAuth 2.0 JWT assertion and exchanges it for a Google Bearer access token.
   * @param {{clientEmail: string, privateKey: string, tokenUri: string}} account Service account.
   * @param {string[]} scopes Requested OAuth scopes.
   * @return {Promise<{accessToken: string, expiresAtMs: number}>} Token payload.
   */
  async function fetchFreshAccessToken(account, scopes) {
    const nowSeconds = Math.floor(nowMsFn() / 1000);
    const header = {alg: "RS256", typ: "JWT"};
    const claims = {
      iss: account.clientEmail,
      sub: account.clientEmail,
      aud: account.tokenUri,
      scope: scopes.join(" "),
      iat: nowSeconds,
      exp: nowSeconds + ASSERTION_LIFETIME_SECONDS,
    };

    const encodedHeader = toBase64Url(JSON.stringify(header));
    const encodedClaims = toBase64Url(JSON.stringify(claims));
    const signingInput = new TextEncoder().encode(
      `${encodedHeader}.${encodedClaims}`,
    );

    const {key} = await getSigningKey(account.clientEmail, account.privateKey);
    const signatureBuffer = await crypto.subtle.sign(
      "RSASSA-PKCS1-v1_5",
      key,
      signingInput,
    );
    const assertion = `${encodedHeader}.${encodedClaims}.${toBase64Url(
      new Uint8Array(signatureBuffer),
    )}`;

    const formBody = new URLSearchParams({
      grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer",
      assertion,
    });

    let response;
    try {
      response = await fetchFn(account.tokenUri, {
        method: "POST",
        headers: {
          "Content-Type": "application/x-www-form-urlencoded",
          Accept: "application/json",
        },
        body: formBody.toString(),
      });
    } catch {
      throw new ServiceAuthError(
        503,
        "Unable to reach Google OAuth token endpoint.",
      );
    }

    if (!response.ok) {
      throw new ServiceAuthError(
        502,
        `Google OAuth token exchange failed with status ${response.status}.`,
      );
    }

    const payload = await response.json().catch(() => null);
    const accessToken = String(payload?.access_token ?? "").trim();
    const expiresInSec = Number(payload?.expires_in ?? 3600);
    if (!accessToken) {
      throw new ServiceAuthError(
        502,
        "Google OAuth response did not contain an access token.",
      );
    }

    const ttlMs =
      Number.isFinite(expiresInSec) && expiresInSec > 60
        ? expiresInSec * 1000
        : 3600_000;

    return {
      accessToken,
      expiresAtMs: nowMsFn() + ttlMs,
    };
  }

  /**
   * Returns a cached or freshly exchanged Google OAuth2 Bearer token for the configured service account.
   * @param {Record<string, string | undefined>} env Worker environment bindings.
   * @param {{scopes?: string[], projectId?: string, forceRefresh?: boolean}} [opts] Options.
   * @return {Promise<string>} Valid Google OAuth2 access token.
   */
  async function getAccessToken(env, opts = {}) {
    const account = resolveServiceAccountConfig(env, opts.projectId);
    const scopes = Array.isArray(opts.scopes) && opts.scopes.length > 0
      ? opts.scopes
      : defaultScopes;
    const cacheKey = `${account.clientEmail}:${scopes.join(",")}:${account.tokenUri}`;
    const nowMs = nowMsFn();

    if (!opts.forceRefresh) {
      const cached = tokenCache.get(cacheKey);
      if (cached && nowMs < cached.expiresAtMs - TOKEN_REFRESH_MARGIN_MS) {
        return cached.accessToken;
      }
    }

    const pending = inFlightRequests.get(cacheKey);
    if (pending) {
      return pending;
    }

    const promise = (async () => {
      try {
        const fresh = await fetchFreshAccessToken(account, scopes);
        tokenCache.set(cacheKey, fresh);
        return fresh.accessToken;
      } finally {
        inFlightRequests.delete(cacheKey);
      }
    })();

    inFlightRequests.set(cacheKey, promise);
    return promise;
  }

  return {
    getAccessToken,
    clearCache: () => {
      signingKeyCache.clear();
      tokenCache.clear();
      inFlightRequests.clear();
    },
  };
}
