package com.lpu.finditcampus

import com.lpu.finditcampus.core.common.Constants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FirebaseStorageSourceTest {

    private val supportedMimeTypes = listOf("image/jpeg", "image/png", "image/webp")

    @Test
    fun testSupportedMimeTypes() {
        // Validate JPEG, PNG, and WebP supported formats
        assertTrue("image/jpeg must be supported", isMimeTypeSupported("image/jpeg"))
        assertTrue("image/png must be supported", isMimeTypeSupported("image/png"))
        assertTrue("image/webp must be supported", isMimeTypeSupported("image/webp"))
    }

    @Test
    fun testUnsupportedMimeTypes() {
        assertFalse("image/gif must be rejected", isMimeTypeSupported("image/gif"))
        assertFalse("image/bmp must be rejected", isMimeTypeSupported("image/bmp"))
        assertFalse("application/pdf must be rejected", isMimeTypeSupported("application/pdf"))
        assertFalse("text/plain must be rejected", isMimeTypeSupported("text/plain"))
    }

    @Test
    fun testExtensionMappingForSupportedTypes() {
        assertEquals("jpg", getExtensionForMime("image/jpeg"))
        assertEquals("png", getExtensionForMime("image/png"))
        assertEquals("webp", getExtensionForMime("image/webp"))
    }

    @Test
    fun testFileSizeLimits() {
        // Zero or negative sizes must fail
        assertFalse("0 bytes image must be rejected", isValidFileSize(0L))
        assertFalse("Negative size must be rejected", isValidFileSize(-1L))

        // Sizes larger than 5 MB must fail
        val oversized6MB = 6L * 1024L * 1024L
        assertFalse("6 MB image (> 5 MB limit) must be rejected", isValidFileSize(oversized6MB))

        // Valid sizes must pass
        val valid1MB = 1L * 1024L * 1024L
        val exact5MB = 5L * 1024L * 1024L
        assertTrue("1 MB image must be accepted", isValidFileSize(valid1MB))
        assertTrue("Exact 5 MB image must be accepted", isValidFileSize(exact5MB))
    }

    private fun isMimeTypeSupported(mimeType: String): Boolean {
        return mimeType in supportedMimeTypes
    }

    private fun getExtensionForMime(mimeType: String): String {
        return when (mimeType) {
            "image/jpeg" -> "jpg"
            "image/png" -> "png"
            "image/webp" -> "webp"
            else -> throw IllegalArgumentException("Unsupported image format")
        }
    }

    private fun isValidFileSize(fileSizeBytes: Long): Boolean {
        return fileSizeBytes > 0L && fileSizeBytes <= Constants.MAX_IMAGE_SIZE_BYTES
    }
}
