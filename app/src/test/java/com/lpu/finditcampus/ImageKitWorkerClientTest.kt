package com.lpu.finditcampus

import com.lpu.finditcampus.core.common.Constants
import com.lpu.finditcampus.data.remote.ImageKitException
import com.lpu.finditcampus.data.remote.ImageKitHttpResponse
import com.lpu.finditcampus.data.remote.ImageKitHttpTransport
import com.lpu.finditcampus.data.remote.ImageKitWorkerClient
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.net.SocketTimeoutException

class ImageKitWorkerClientTest {

    @Test
    fun uploadImageBytesSendsMultipartWithBearerTokenAndParsesMetadata() = runBlocking {
        var capturedMethod = ""
        var capturedUrl = ""
        var capturedHeaders = emptyMap<String, String>()
        var capturedBody = ByteArray(0)

        val transport = ImageKitHttpTransport { method, url, headers, body, _, _ ->
            capturedMethod = method
            capturedUrl = url
            capturedHeaders = headers
            capturedBody = body
            ImageKitHttpResponse(
                statusCode = 200,
                body = """
                    {
                      "fileId": "ik_file_987",
                      "name": "abc.jpg",
                      "filePath": "/item_images/uid_1/abc.jpg",
                      "url": "https://ik.imagekit.io/campus/item_images/uid_1/abc.jpg",
                      "size": 128,
                      "mime": "image/jpeg"
                    }
                """.trimIndent()
            )
        }

        val client = ImageKitWorkerClient(
            auth = null,
            tokenProvider = { "firebase-id-token-secret" },
            transport = transport,
            baseUrlProvider = { "https://worker.example.workers.dev/" }
        )

        val payload = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
        val image = client.uploadImageBytes(
            imageBytes = payload,
            mimeType = "image/jpeg",
            fileName = "photo.jpg",
            purpose = Constants.WORKER_PURPOSE_ITEM
        )

        assertEquals("POST", capturedMethod)
        assertEquals("https://worker.example.workers.dev/upload", capturedUrl)
        assertEquals("Bearer firebase-id-token-secret", capturedHeaders["Authorization"])
        val contentType = capturedHeaders["Content-Type"].orEmpty()
        assertTrue(contentType.startsWith("multipart/form-data; boundary=FindItBoundary-"))
        val boundary = contentType.substringAfter("boundary=")

        val bodyText = capturedBody.toString(Charsets.UTF_8)
        assertTrue(bodyText.contains("--$boundary\r\n"))
        assertTrue(bodyText.contains("name=\"purpose\"\r\n\r\nitem\r\n"))
        assertTrue(bodyText.contains("name=\"file\"; filename=\"photo.jpg\""))
        assertTrue(bodyText.contains("Content-Type: image/jpeg"))
        assertTrue(bodyText.endsWith("--$boundary--\r\n"))

        assertEquals("https://ik.imagekit.io/campus/item_images/uid_1/abc.jpg", image.url)
        assertEquals("/item_images/uid_1/abc.jpg", image.storagePath)
        assertEquals("ik_file_987", image.fileId)
    }

    @Test
    fun uploadRejectsUnsupportedMimeAndOversizedPayloadsClientSide() = runBlocking {
        var transportCalled = false
        val client = ImageKitWorkerClient(
            auth = null,
            tokenProvider = { "tok" },
            transport = { _, _, _, _, _, _ ->
                transportCalled = true
                ImageKitHttpResponse(200, "{}")
            },
            baseUrlProvider = { "https://worker.example.workers.dev" }
        )

        val badMime = runCatching {
            client.uploadImageBytes(
                imageBytes = byteArrayOf(1, 2, 3),
                mimeType = "image/gif",
                fileName = "anim.gif"
            )
        }.exceptionOrNull()
        assertTrue(badMime is IllegalArgumentException)

        val emptyBytes = runCatching {
            client.uploadImageBytes(
                imageBytes = ByteArray(0),
                mimeType = "image/png",
                fileName = "empty.png"
            )
        }.exceptionOrNull()
        assertTrue(emptyBytes is IllegalArgumentException)

        val oversizedStream = runCatching {
            ImageKitWorkerClient.readBoundedBytes(
                ByteArrayInputStream(ByteArray(Constants.MAX_IMAGE_SIZE_BYTES + 1)),
                Constants.MAX_IMAGE_SIZE_BYTES
            )
        }.exceptionOrNull()
        assertTrue(oversizedStream is IllegalArgumentException)
        assertFalse(transportCalled)
    }

    @Test
    fun uploadHandlesTimeouts401AndRedactsTokenFromNetworkErrors() = runBlocking {
        val secretToken = "eyJhbGciOiJSUzI1NiJ9.secret_token_never_leak"
        val timeoutClient = ImageKitWorkerClient(
            auth = null,
            tokenProvider = { secretToken },
            transport = { _, _, _, _, _, _ -> throw SocketTimeoutException("read timed out") },
            baseUrlProvider = { "https://worker.example.workers.dev" }
        )

        val timeoutErr = runCatching {
            timeoutClient.uploadImageBytes(byteArrayOf(1, 2, 3), "image/png", "p.png")
        }.exceptionOrNull() as? ImageKitException
        assertEquals(null, timeoutErr?.statusCode)
        assertFalse(timeoutErr?.message.orEmpty().contains(secretToken))

        val authErrClient = ImageKitWorkerClient(
            auth = null,
            tokenProvider = { secretToken },
            transport = { _, _, _, _, _, _ ->
                ImageKitHttpResponse(401, """{"error":"Expired token $secretToken"}""")
            },
            baseUrlProvider = { "https://worker.example.workers.dev" }
        )
        val authErr = runCatching {
            authErrClient.uploadImageBytes(byteArrayOf(1, 2, 3), "image/png", "p.png")
        }.exceptionOrNull() as? ImageKitException
        assertEquals(401, authErr?.statusCode)
        assertFalse(authErr?.message.orEmpty().contains(secretToken))
    }

    @Test
    fun deleteImageSendsJsonHandles403And502AndTreats404Cleanly() = runBlocking {
        var capturedUrl = ""
        var capturedBody = ""
        var nextStatus = 200
        var nextBody = """{"deleted":true,"fileId":"ik_123"}"""

        val client = ImageKitWorkerClient(
            auth = null,
            tokenProvider = { "token_delete_1" },
            transport = { _, url, _, body, _, _ ->
                capturedUrl = url
                capturedBody = body.toString(Charsets.UTF_8)
                ImageKitHttpResponse(nextStatus, nextBody)
            },
            baseUrlProvider = { "https://worker.example.workers.dev" }
        )

        val deleted = client.deleteImage("ik_123", purpose = Constants.WORKER_PURPOSE_PROFILE)
        assertTrue(deleted)
        assertEquals("https://worker.example.workers.dev/delete", capturedUrl)
        assertEquals("""{"fileId":"ik_123","purpose":"profile"}""", capturedBody)

        nextStatus = 404
        nextBody = """{"error":"Image file not found."}"""
        assertFalse(client.deleteImage("ik_123", ignoreNotFound = true))

        val strict404 = runCatching {
            client.deleteImage("ik_123", ignoreNotFound = false)
        }.exceptionOrNull() as? ImageKitException
        assertEquals(404, strict404?.statusCode)

        nextStatus = 403
        nextBody = """{"error":"Forbidden"}"""
        val err403 = runCatching { client.deleteImage("ik_123") }.exceptionOrNull() as? ImageKitException
        assertEquals(403, err403?.statusCode)

        nextStatus = 502
        nextBody = """{"error":"Bad gateway"}"""
        val err502 = runCatching { client.deleteImage("ik_123") }.exceptionOrNull() as? ImageKitException
        assertEquals(502, err502?.statusCode)
    }
}
