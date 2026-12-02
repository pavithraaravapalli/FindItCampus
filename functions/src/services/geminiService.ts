import {createHash} from "node:crypto";
import {GoogleGenAI} from "@google/genai";

/**
 * Creates a deterministic local embedding for emulator testing.
 * This is not a real semantic embedding.
 * @param {string} text Input text.
 * @return {number[]} Mock embedding vector.
 */
function createMockEmbedding(text: string): number[] {
  const vector = new Array<number>(768).fill(0);
  const tokens = text.toLowerCase().match(/[a-z0-9]+/g) ?? [];

  for (const token of tokens) {
    const hash = createHash("sha256").update(token).digest();
    const index = hash.readUInt32BE(0) % 768;
    const sign = hash[4] % 2 === 0 ? 1 : -1;
    vector[index] += sign;
  }

  return vector;
}

/**
 * Generates an embedding for an item.
 * @param {string} apiKey Gemini API key.
 * @param {string} title Item title.
 * @param {string} description Item description.
 * @param {string} category Item category.
 * @return {Promise<number[]>} Embedding vector.
 */
export async function generateItemEmbedding(
  apiKey: string,
  title: string,
  description: string,
  category: string,
): Promise<number[]> {
  const text = [
    `Item: ${title}`,
    `Category: ${category}`,
    `Description: ${description}`,
  ].join("\n");

  if (process.env.FINDIT_USE_MOCK_EMBEDDINGS === "true") {
    return createMockEmbedding(text);
  }

  if (!apiKey.trim()) {
    throw new Error("Gemini API key is missing.");
  }

  const ai = new GoogleGenAI({apiKey});
  const response = await ai.models.embedContent({
    model: "gemini-embedding-001",
    contents: text,
    config: {outputDimensionality: 768},
  });

  const embedding = response.embeddings?.[0]?.values;

  if (!embedding || embedding.length !== 768) {
    throw new Error("Gemini returned an invalid embedding.");
  }

  return embedding;
}

/**
 * Calculates cosine similarity between two embeddings.
 * @param {number[]} first First embedding vector.
 * @param {number[]} second Second embedding vector.
 * @return {number} Cosine similarity score.
 */
export function calculateCosineSimilarity(
  first: number[],
  second: number[],
): number {
  if (first.length === 0 || first.length !== second.length) {
    throw new Error("Embedding dimensions do not match.");
  }

  let dotProduct = 0;
  let firstMagnitude = 0;
  let secondMagnitude = 0;

  for (let i = 0; i < first.length; i++) {
    dotProduct += first[i] * second[i];
    firstMagnitude += first[i] ** 2;
    secondMagnitude += second[i] ** 2;
  }

  const denominator =
    Math.sqrt(firstMagnitude) * Math.sqrt(secondMagnitude);

  if (denominator === 0) return 0;

  return dotProduct / denominator;
}
