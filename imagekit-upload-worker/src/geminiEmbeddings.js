import {sha256Hex} from "./googleServiceAuth.js";

export const GEMINI_EMBEDDING_MODEL = "gemini-embedding-001";
export const GEMINI_EMBEDDING_DIMENSIONS = 768;
export const GEMINI_EMBED_CONTENT_URL =
  "https://generativelanguage.googleapis.com/v1beta/models/gemini-embedding-001:embedContent";
const MAX_EMBEDDING_INPUT_CHARS = 6000;

function redactSensitiveText(raw, keysToRedact = []) {
  let out = String(raw ?? "").trim();
  if (!out) return "";
  for (const k of keysToRedact) {
    if (k) {
      out = out.split(k).join("[REDACTED]");
    }
  }
  out = out.replace(/AIza[A-Za-z0-9_-]{16,}/g, "[REDACTED]");
  out = out.replace(/Bearer\s+[A-Za-z0-9._-]+/gi, "Bearer [REDACTED]");
  return out;
}

function sanitizeEmbeddingField(value) {
  return String(value ?? "")
    .replace(/[\u0000-\u0008\u000B\u000C\u000E-\u001F\u007F]/g, " ")
    .trim();
}

async function extractGoogleErrorDiagnostic(response, keysToRedact = []) {
  const rawText = await response.text().catch(() => "");
  let parsed = null;
  if (rawText) {
    try {
      parsed = JSON.parse(rawText);
    } catch {
      parsed = null;
    }
  }
  const errObj = parsed?.error && typeof parsed.error === "object" ? parsed.error : null;
  const details = Array.isArray(errObj?.details) ? errObj.details : [];
  const reason = details
    .map((d) => String(d?.reason ?? "").trim())
    .find(Boolean) || String(errObj?.status ?? "").trim();
  const rawMessage = String(errObj?.message ?? rawText ?? "").trim();
  const safeMessage = redactSensitiveText(rawMessage, keysToRedact).slice(0, 200);
  const safeReason = redactSensitiveText(reason, keysToRedact).slice(0, 64);

  return {
    reason: safeReason,
    message: safeMessage,
    rawCombined: `${safeReason} ${safeMessage}`.toLowerCase(),
  };
}

export class GeminiApiError extends Error {
  /**
   * @param {number} status HTTP status code.
   * @param {string} message Safe diagnostic message without API key or raw secrets.
   */
  constructor(status, message) {
    super(message);
    this.name = "GeminiApiError";
    this.status = status;
  }
}

/**
 * Computes deterministic SHA-256 fingerprint for matching-relevant item content.
 * Matches Cloud Functions `createContentHash` normalization (`title\ndescription\ncategory`).
 * @param {string} title Item title.
 * @param {string} description Item description.
 * @param {string} category Item category.
 * @return {Promise<string>} SHA-256 hex digest.
 */
export async function createContentHash(title, description, category) {
  const normalized = [
    String(title ?? "").trim(),
    String(description ?? "").trim(),
    String(category ?? "").trim(),
  ].join("\n");
  return sha256Hex(normalized);
}

/**
 * Deterministic 768-dim test-only vector generator (mirrors geminiService.ts mock mode).
 * Used ONLY when env.FINDIT_USE_MOCK_EMBEDDINGS === "true".
 * @param {string} text Formatted item text.
 * @return {Promise<number[]>} Deterministic 768-dim numeric array.
 */
async function createMockEmbedding(text) {
  const vector = new Array(GEMINI_EMBEDDING_DIMENSIONS).fill(0);
  const tokens = String(text).toLowerCase().match(/[a-z0-9]+/g) ?? [];

  for (const token of tokens) {
    const digest = await crypto.subtle.digest(
      "SHA-256",
      new TextEncoder().encode(token),
    );
    const view = new DataView(digest);
    const index = view.getUint32(0, false) % GEMINI_EMBEDDING_DIMENSIONS;
    const sign = new Uint8Array(digest)[4] % 2 === 0 ? 1 : -1;
    vector[index] += sign;
  }

  return vector;
}

/**
 * Generates a 768-dimensional semantic embedding via Gemini REST API (`gemini-embedding-001`).
 * Never passes the API key in URL query parameters or exposes it in error messages.
 * @param {{
 *   apiKey: string,
 *   title: string,
 *   description: string,
 *   category: string,
 *   useMockEmbeddings?: boolean,
 *   fetchFn?: typeof fetch,
 *   embedUrl?: string
 * }} params Embedding generation parameters.
 * @return {Promise<number[]>} 768-dimensional embedding vector.
 */
export async function generateItemEmbedding(params) {
  const title = sanitizeEmbeddingField(params?.title);
  const description = sanitizeEmbeddingField(params?.description);
  const category = sanitizeEmbeddingField(params?.category || "OTHER") || "OTHER";
  const rawApiKey = String(params?.apiKey ?? "").trim();
  const apiKey = rawApiKey.replace(/^['"]+|['"]+$/g, "").trim();
  const useMockEmbeddings = params?.useMockEmbeddings === true;
  const fetchFn = params?.fetchFn ?? ((...args) => globalThis.fetch(...args));
  const embedUrl = String(params?.embedUrl || GEMINI_EMBED_CONTENT_URL);

  if (!title && !description) {
    throw new GeminiApiError(400, "Item title or description is required for embedding generation.");
  }

  const text = [
    `Item: ${title}`,
    `Category: ${category}`,
    `Description: ${description}`,
  ]
    .join("\n")
    .slice(0, MAX_EMBEDDING_INPUT_CHARS);

  if (useMockEmbeddings) {
    return createMockEmbedding(text);
  }

  if (!apiKey) {
    throw new GeminiApiError(500, "Gemini API key is missing.");
  }

  const callEmbedApi = async (bodyPayload) => {
    try {
      return await fetchFn(embedUrl, {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          "x-goog-api-key": apiKey,
          Accept: "application/json",
        },
        body: JSON.stringify(bodyPayload),
      });
    } catch {
      throw new GeminiApiError(502, "Unable to reach Gemini AI embedding service.");
    }
  };

  let response = await callEmbedApi({
    model: `models/${GEMINI_EMBEDDING_MODEL}`,
    content: {
      parts: [{text}],
    },
    outputDimensionality: GEMINI_EMBEDDING_DIMENSIONS,
  });

  if (!response.ok) {
    const redactKeys = [rawApiKey, apiKey].filter(Boolean);
    let diagnostic = await extractGoogleErrorDiagnostic(response, redactKeys);

    // If Google's v1beta endpoint rejects deprecated top-level `outputDimensionality` with 400,
    // automatically fall back to `embedContentConfig.outputDimensionality` preserving 768 dims.
    if (
      response.status === 400 &&
      (diagnostic.rawCombined.includes("outputdimensionality") ||
        diagnostic.rawCombined.includes("output_dimensionality") ||
        diagnostic.rawCombined.includes("embedcontentconfig"))
    ) {
      response = await callEmbedApi({
        model: `models/${GEMINI_EMBEDDING_MODEL}`,
        content: {
          parts: [{text}],
        },
        embedContentConfig: {
          outputDimensionality: GEMINI_EMBEDDING_DIMENSIONS,
        },
      });
      if (!response.ok) {
        diagnostic = await extractGoogleErrorDiagnostic(response, redactKeys);
      }
    }

    if (!response.ok) {
      const status = response.status === 429 ? 503 : 502;
      const reasonSuffix = diagnostic.reason ? ` (${diagnostic.reason})` : "";
      const detailSuffix = diagnostic.message ? `: ${diagnostic.message}` : ".";
      throw new GeminiApiError(
        status,
        `Gemini AI embedding request failed with status ${response.status}${reasonSuffix}${detailSuffix}`,
      );
    }
  }

  const payload = await response.json().catch(() => null);
  const values = Array.isArray(payload?.embedding?.values)
    ? payload.embedding.values
    : Array.isArray(payload?.embeddings?.[0]?.values)
      ? payload.embeddings[0].values
      : null;

  if (
    !Array.isArray(values) ||
    values.length !== GEMINI_EMBEDDING_DIMENSIONS ||
    !values.every((v) => typeof v === "number" && Number.isFinite(v))
  ) {
    throw new GeminiApiError(502, "Gemini returned an invalid embedding vector.");
  }

  return values;
}

/**
 * Calculates cosine similarity between two equal-length embedding vectors.
 * @param {number[]} first First embedding vector.
 * @param {number[]} second Second embedding vector.
 * @return {number} Cosine similarity score in [-1, 1] (0 for zero vectors).
 */
export function calculateCosineSimilarity(first, second) {
  if (
    !Array.isArray(first) ||
    !Array.isArray(second) ||
    first.length === 0 ||
    first.length !== second.length
  ) {
    throw new GeminiApiError(500, "Embedding dimensions do not match.");
  }

  let dotProduct = 0;
  let firstMagnitude = 0;
  let secondMagnitude = 0;

  for (let i = 0; i < first.length; i++) {
    dotProduct += first[i] * second[i];
    firstMagnitude += first[i] * first[i];
    secondMagnitude += second[i] * second[i];
  }

  const denominator = Math.sqrt(firstMagnitude) * Math.sqrt(secondMagnitude);
  if (denominator === 0) {
    return 0;
  }

  return dotProduct / denominator;
}
