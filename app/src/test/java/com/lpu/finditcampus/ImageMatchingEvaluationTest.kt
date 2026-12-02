package com.lpu.finditcampus

import com.lpu.finditcampus.data.local.image.ColorLayoutImageSimilarity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageMatchingEvaluationTest {

    @Test
    fun testIdenticalAndContrastingVisualDescriptors() {
        val engine = ColorLayoutImageSimilarity()
        assertEquals(36, engine.descriptorDimensions)

        val redImage = IntArray(9 * 9) { 0xFFFF1111.toInt() }
        val redSimilar = IntArray(9 * 9) { 0xFFEB2020.toInt() }
        val blueImage = IntArray(9 * 9) { 0xFF1030EE.toInt() }

        val dRed = engine.extractDescriptor(redImage, 9, 9)
        val dRed2 = engine.extractDescriptor(redSimilar, 9, 9)
        val dBlue = engine.extractDescriptor(blueImage, 9, 9)

        val selfSim = engine.cosineSimilarity(dRed, dRed)
        val sameColorSim = engine.cosineSimilarity(dRed, dRed2)
        val diffColorSim = engine.cosineSimilarity(dRed, dBlue)

        assertEquals(1.0f, selfSim, 0.001f)
        assertTrue("Similar colors should score higher than contrasting colors", sameColorSim > diffColorSim)
        assertEquals(0f, engine.cosineSimilarity(FloatArray(36), dRed), 0.001f)
    }

    @Test(expected = IllegalArgumentException::class)
    fun testRejectsInvalidDimensions() {
        val engine = ColorLayoutImageSimilarity()
        engine.extractDescriptor(IntArray(4), 0, 2)
    }
}
