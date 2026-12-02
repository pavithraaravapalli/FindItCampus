package com.lpu.finditcampus.domain.ai

/**
 * Abstraction for on-device visual feature extraction and similarity comparison.
 *
 * Text semantic embeddings (Gemini 768-d) remain the primary matching engine.
 * Implementations of this interface provide optional, zero-cost local visual
 * comparison without sending images to paid third-party vision APIs.
 */
interface ImageSimilarityEngine {
    val engineName: String
    val descriptorDimensions: Int

    /**
     * Computes an L2-normalized visual descriptor from flattened ARGB pixels
     * downsampled to [width] x [height].
     */
    fun extractDescriptor(argbPixels: IntArray, width: Int, height: Int): FloatArray

    /**
     * Computes cosine similarity in [0f, 1f] between two equal-length descriptors.
     */
    fun cosineSimilarity(a: FloatArray, b: FloatArray): Float
}
