package com.lpu.finditcampus.data.local.image

import com.lpu.finditcampus.domain.ai.ImageSimilarityEngine
import kotlin.math.sqrt

/**
 * Zero-dependency, zero-cost on-device visual descriptor combining:
 * - Coarse 24-bin quantized RGB color histogram (2x2x6 levels -> 24 bins? uses 3x3x3 = 27 bins)
 * - 3x3 spatial luminance grid (9 bins)
 *
 * Intended strictly as a supplementary visual hint; never replaces Gemini
 * semantic text matching and never proves ownership.
 */
class ColorLayoutImageSimilarity : ImageSimilarityEngine {

    override val engineName: String = "CoarseColorAndSpatialGrid-v1"
    override val descriptorDimensions: Int = COLOR_BINS + SPATIAL_BINS

    override fun extractDescriptor(argbPixels: IntArray, width: Int, height: Int): FloatArray {
        require(width > 0 && height > 0) { "Image dimensions must be positive." }
        require(argbPixels.size >= width * height) { "Pixel array smaller than width * height." }

        val vector = FloatArray(descriptorDimensions)
        val totalPixels = (width * height).toFloat()

        for (y in 0 until height) {
            val gy = (y * GRID_SIDE) / height
            for (x in 0 until width) {
                val gx = (x * GRID_SIDE) / width
                val argb = argbPixels[y * width + x]
                val r = (argb ushr 16) and 0xFF
                val g = (argb ushr 8) and 0xFF
                val b = argb and 0xFF

                val rBin = (r * LEVEL_BUCKETS) / 256
                val gBin = (g * LEVEL_BUCKETS) / 256
                val bBin = (b * LEVEL_BUCKETS) / 256
                val colorIndex = (rBin * LEVEL_BUCKETS * LEVEL_BUCKETS) + (gBin * LEVEL_BUCKETS) + bBin
                vector[colorIndex] += 1f / totalPixels

                val luma = (0.299f * r + 0.587f * g + 0.114f * b) / 255f
                val cellIndex = COLOR_BINS + (gy * GRID_SIDE + gx)
                vector[cellIndex] += luma
            }
        }

        val cellCountApprox = (totalPixels / SPATIAL_BINS).coerceAtLeast(1f)
        for (i in COLOR_BINS until descriptorDimensions) {
            vector[i] /= cellCountApprox
        }

        return l2Normalize(vector)
    }

    override fun cosineSimilarity(a: FloatArray, b: FloatArray): Float {
        if (a.size != b.size || a.isEmpty()) return 0f
        var dot = 0.0
        var normA = 0.0
        var normB = 0.0
        for (i in a.indices) {
            val av = a[i].toDouble()
            val bv = b[i].toDouble()
            dot += av * bv
            normA += av * av
            normB += bv * bv
        }
        val denom = sqrt(normA) * sqrt(normB)
        if (denom <= 0.0) return 0f
        return (dot / denom).toFloat().coerceIn(0f, 1f)
    }

    private fun l2Normalize(vec: FloatArray): FloatArray {
        var sumSq = 0.0
        for (v in vec) sumSq += v.toDouble() * v.toDouble()
        val norm = sqrt(sumSq).toFloat()
        if (norm <= 0f) return vec
        return FloatArray(vec.size) { idx -> vec[idx] / norm }
    }

    private companion object {
        const val LEVEL_BUCKETS = 3
        const val COLOR_BINS = LEVEL_BUCKETS * LEVEL_BUCKETS * LEVEL_BUCKETS // 27
        const val GRID_SIDE = 3
        const val SPATIAL_BINS = GRID_SIDE * GRID_SIDE // 9
    }
}
