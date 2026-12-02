export const GOOGLE_SECURE_TOKEN_JWKS_URL =
  "https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com";

const SAFE_UID_REGEX = /^[A-Za-z0-9:_-]{1,128}$/;
const MAX_CLOCK_SKEW_SECONDS = 300;
const DEFAULT_JWKS_TTL_MS = 300_000;

export class AuthError extends Error {
  /**
   * @param {number} status HTTP status code.
   * @param {string} message Safe client-facing error message.
   */
  constructor(status, message) {
    super(message);
    this.name = "AuthError";
    this.status = status;
  }
}

/**
 * Decodes a Base64URL-encoded string into raw bytes.
 * @param {string} segment Base64URL input.
 * @return {Uint8Array} Decoded bytes.
 */
function base64UrlToBytes(segment) {
  if (typeof segment !== "string" || segment.length === 0) {
    throw new AuthError(401, "Malformed token segment.");
  }
  const normalized = segment.replace(/-/g, "+").replace(/_/g, "/");
  const padLength = (4 - (normalized.length % 4)) % 4;
  const padded = normalized + "=".repeat(padLength);
  let binary;
  try {
    binary = atob(padded);
  } catch {
    throw new AuthError(401, "Invalid Base64URL token encoding.");
  }
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) {
    bytes[i] = binary.charCodeAt(i);
  }
  return bytes;
}

/**
 * Parses a Base64URL JSON JWT segment safely.
 * @param {string} segment Base64URL JSON string.
 * @return {Record<string, unknown>} Parsed JSON object.
 */
function parseJwtJsonSegment(segment) {
  const bytes = base64UrlToBytes(segment);
  try {
    const text = new TextDecoder("utf-8", {fatal: true}).decode(bytes);
    const parsed = JSON.parse(text);
    if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
      throw new Error("Invalid JSON object.");
    }
    return parsed;
  } catch {
    throw new AuthError(401, "Malformed token payload.");
  }
}

/**
 * Parses Cache-Control max-age seconds cleanly.
 * @param {string | null} cacheControl Header string.
 * @return {number} Cache TTL in milliseconds.
 */
function parseCacheMaxAgeMs(cacheControl) {
  if (!cacheControl) {
    return DEFAULT_JWKS_TTL_MS;
  }
  const match = /max-age=(\d+)/i.exec(cacheControl);
  if (!match) {
    return DEFAULT_JWKS_TTL_MS;
  }
  const seconds = Number(match[1]);
  if (!Number.isFinite(seconds) || seconds <= 0) {
    return DEFAULT_JWKS_TTL_MS;
  }
  return Math.min(seconds * 1000, 3_600_000);
}

/**
 * Creates a reusable Google Secure Token verifier with in-memory JWK caching.
 * Works identically on Cloudflare Workers Free and Node.js Web Crypto.
 * @param {{fetchFn?: typeof fetch, jwksUrl?: string}} [options] Dependencies.
 * @return {{verifyIdToken: Function, clearCache: Function}} Verifier API.
 */
export function createFirebaseTokenVerifier(options = {}) {
  const fetchFn = options.fetchFn ?? ((...args) => globalThis.fetch(...args));
  const jwksUrl = options.jwksUrl ?? GOOGLE_SECURE_TOKEN_JWKS_URL;

  /** @type {{keysByKid: Map<string, CryptoKey>, expiresAtMs: number} | null} */
  let cachedJwks = null;

  /**
   * Fetches and imports RSA-2048 RS256 public keys from Google's JWK endpoint.
   * @param {boolean} forceRefresh Whether to bypass the cached keyset.
   * @return {Promise<Map<string, CryptoKey>>} Imported CryptoKeys keyed by kid.
   */
  async function getSigningKeys(forceRefresh = false) {
    const nowMs = Date.now();
    if (!forceRefresh && cachedJwks && nowMs < cachedJwks.expiresAtMs) {
      return cachedJwks.keysByKid;
    }

    let response;
    try {
      response = await fetchFn(jwksUrl, {
        method: "GET",
        headers: {Accept: "application/json"},
      });
    } catch {
      throw new AuthError(503, "Unable to retrieve Firebase signing keys.");
    }

    if (!response.ok) {
      throw new AuthError(503, "Unable to retrieve Firebase signing keys.");
    }

    const body = await response.json().catch(() => null);
    const keys = Array.isArray(body?.keys) ? body.keys : [];
    const imported = new Map();

    for (const jwk of keys) {
      if (
        !jwk ||
        typeof jwk.kid !== "string" ||
        !jwk.kid ||
        jwk.kty !== "RSA"
      ) {
        continue;
      }
      try {
        const cryptoKey = await crypto.subtle.importKey(
          "jwk",
          jwk,
          {name: "RSASSA-PKCS1-v1_5", hash: "SHA-256"},
          false,
          ["verify"],
        );
        imported.set(jwk.kid, cryptoKey);
      } catch {
        // Ignore malformed individual key entries if other keys are valid.
      }
    }

    if (imported.size === 0) {
      throw new AuthError(503, "No valid Firebase public signing keys available.");
    }

    const ttlMs = parseCacheMaxAgeMs(response.headers?.get?.("cache-control") ?? null);
    cachedJwks = {
      keysByKid: imported,
      expiresAtMs: nowMs + ttlMs,
    };
    return imported;
  }

  /**
   * Extracts Bearer token and verifies RS256 signature and Firebase claims.
   * @param {string | null} authHeader Raw HTTP Authorization header.
   * @param {{projectId: string, nowSeconds?: number}} config Verification config.
   * @return {Promise<{uid: string, claims: Record<string, unknown>}>} Verified user.
   */
  async function verifyIdToken(authHeader, config) {
    const projectId = String(config?.projectId ?? "").trim();
    if (!projectId) {
      throw new Error("FIREBASE_PROJECT_ID is not configured.");
    }

    if (!authHeader || typeof authHeader !== "string") {
      throw new AuthError(401, "Missing Authorization Bearer token.");
    }

    const match = /^Bearer\s+(\S+)$/i.exec(authHeader.trim());
    if (!match) {
      throw new AuthError(401, "Invalid Authorization header format.");
    }

    const token = match[1];
    const parts = token.split(".");
    if (parts.length !== 3) {
      throw new AuthError(401, "Malformed Firebase ID token.");
    }

    const [headerB64, payloadB64, signatureB64] = parts;
    const header = parseJwtJsonSegment(headerB64);
    const claims = parseJwtJsonSegment(payloadB64);

    if (header.alg !== "RS256") {
      throw new AuthError(401, "Unsupported Firebase token algorithm.");
    }
    if (typeof header.kid !== "string" || header.kid.trim().length === 0) {
      throw new AuthError(401, "Missing Firebase signing key identifier.");
    }

    let keysByKid = await getSigningKeys(false);
    let signingKey = keysByKid.get(header.kid);
    if (!signingKey) {
      // Allow a single key-rotation refresh if kid was missing from cache.
      keysByKid = await getSigningKeys(true);
      signingKey = keysByKid.get(header.kid);
    }

    if (!signingKey) {
      throw new AuthError(401, "Firebase token signed with an unrecognized key.");
    }

    const signingInput = new TextEncoder().encode(`${headerB64}.${payloadB64}`);
    const signatureBytes = base64UrlToBytes(signatureB64);

    let signatureValid = false;
    try {
      signatureValid = await crypto.subtle.verify(
        "RSASSA-PKCS1-v1_5",
        signingKey,
        signatureBytes,
        signingInput,
      );
    } catch {
      signatureValid = false;
    }

    if (!signatureValid) {
      throw new AuthError(401, "Invalid Firebase token signature.");
    }

    const nowSeconds =
      typeof config.nowSeconds === "number"
        ? config.nowSeconds
        : Math.floor(Date.now() / 1000);

    const expectedIssuer = `https://securetoken.google.com/${projectId}`;
    if (claims.iss !== expectedIssuer) {
      throw new AuthError(401, "Invalid Firebase token issuer.");
    }
    if (claims.aud !== projectId) {
      throw new AuthError(401, "Invalid Firebase token audience.");
    }

    if (typeof claims.exp !== "number" || !Number.isFinite(claims.exp)) {
      throw new AuthError(401, "Missing Firebase token expiration.");
    }
    if (claims.exp <= nowSeconds) {
      throw new AuthError(401, "Firebase ID token has expired.");
    }

    if (typeof claims.iat !== "number" || !Number.isFinite(claims.iat)) {
      throw new AuthError(401, "Missing Firebase token issued-at timestamp.");
    }
    if (claims.iat > nowSeconds + MAX_CLOCK_SKEW_SECONDS) {
      throw new AuthError(401, "Firebase token issued-at timestamp is in the future.");
    }

    if (
      claims.auth_time !== undefined &&
      (typeof claims.auth_time !== "number" ||
        !Number.isFinite(claims.auth_time) ||
        claims.auth_time > nowSeconds + MAX_CLOCK_SKEW_SECONDS)
    ) {
      throw new AuthError(401, "Invalid Firebase token auth_time claim.");
    }

    if (
      typeof claims.sub !== "string" ||
      !SAFE_UID_REGEX.test(claims.sub.trim())
    ) {
      throw new AuthError(401, "Invalid Firebase token subject.");
    }

    return {
      uid: claims.sub.trim(),
      claims,
    };
  }

  return {
    verifyIdToken,
    clearCache: () => {
      cachedJwks = null;
    },
  };
}
