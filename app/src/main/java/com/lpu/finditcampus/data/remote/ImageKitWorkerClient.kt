package com.lpu.finditcampus.data.remote

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.google.firebase.auth.FirebaseAuth
import com.lpu.finditcampus.BuildConfig
import com.lpu.finditcampus.core.common.Constants
import com.lpu.finditcampus.core.config.FirebaseEnvironmentConfig
import com.lpu.finditcampus.domain.model.ItemImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.util.UUID

data class ImageKitHttpResponse(
    val statusCode: Int,
    val body: String
)

fun interface ImageKitHttpTransport {
    @Throws(IOException::class)
    fun execute(
        method: String,
        url: String,
        headers: Map<String, String>,
        body: ByteArray,
        connectTimeoutMs: Int,
        readTimeoutMs: Int
    ): ImageKitHttpResponse
}

class ImageKitException(
    val statusCode: Int?,
    message: String,
    cause: Throwable? = null
) : IOException(message, cause)

data class ImageKitUploadMetadata(
    val fileId: String,
    val name: String,
    val filePath: String,
    val url: String,
    val size: Long,
    val mime: String
)

/**
 * Client for FindIt Campus's Cloudflare Worker ImageKit upload and deletion backend.
 * Uses HttpURLConnection and Firebase ID tokens without bundling private keys or extra HTTP libraries.
 */
open class ImageKitWorkerClient(
    private val auth: FirebaseAuth? = runCatching { FirebaseAuth.getInstance() }.getOrNull(),
    private val tokenProvider: (suspend () -> String)? = null,
    private val transport: ImageKitHttpTransport = DEFAULT_TRANSPORT,
    private val baseUrlProvider: () -> String = {
        FirebaseEnvironmentConfig.resolveImageKitWorkerBaseUrl(BuildConfig.IMAGEKIT_WORKER_BASE_URL)
    }
) {

    open suspend fun uploadImage(
        context: Context,
        imageUri: Uri,
        purpose: String = Constants.WORKER_PURPOSE_ITEM
    ): ItemImage = withContext(Dispatchers.IO) {
        validatePurpose(purpose)

        val contentResolver = context.contentResolver
        val mimeType = contentResolver.getType(imageUri)?.trim()?.lowercase()
            ?: throw IllegalArgumentException("Unsupported image format.")

        val extension = ALLOWED_MIME_EXTENSIONS[mimeType]
            ?: throw IllegalArgumentException("Only JPEG, PNG and WebP are supported.")

        val reportedSize = contentResolver.query(
            imageUri,
            arrayOf(OpenableColumns.SIZE),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else null
        }

        if (reportedSize != null) {
            if (reportedSize <= 0L || reportedSize > Constants.MAX_IMAGE_SIZE_BYTES) {
                throw IllegalArgumentException(
                    "Image must be greater than 0 bytes and must not exceed 5 MB."
                )
            }
        }

        val imageBytes = contentResolver.openInputStream(imageUri)?.use { stream ->
            readBoundedBytes(stream, Constants.MAX_IMAGE_SIZE_BYTES)
        } ?: throw IllegalArgumentException("Unable to read selected image file.")

        if (imageBytes.isEmpty() || imageBytes.size > Constants.MAX_IMAGE_SIZE_BYTES) {
            throw IllegalArgumentException(
                "Image must be greater than 0 bytes and must not exceed 5 MB."
            )
        }

        val fileName = "upload-${UUID.randomUUID()}.$extension"
        uploadImageBytes(
            imageBytes = imageBytes,
            mimeType = mimeType,
            fileName = fileName,
            purpose = purpose
        )
    }

    internal suspend fun uploadImageBytes(
        imageBytes: ByteArray,
        mimeType: String,
        fileName: String,
        purpose: String = Constants.WORKER_PURPOSE_ITEM
    ): ItemImage = withContext(Dispatchers.IO) {
        validatePurpose(purpose)
        val normalizedMime = mimeType.trim().lowercase()
        if (normalizedMime !in ALLOWED_MIME_EXTENSIONS) {
            throw IllegalArgumentException("Only JPEG, PNG and WebP are supported.")
        }
        if (imageBytes.isEmpty() || imageBytes.size > Constants.MAX_IMAGE_SIZE_BYTES) {
            throw IllegalArgumentException(
                "Image must be greater than 0 bytes and must not exceed 5 MB."
            )
        }

        val idToken = requireIdToken()
        val endpoint = "${resolveCleanBaseUrl()}/upload"
        val multipart = buildMultipartBody(
            fieldName = "file",
            fileName = fileName,
            mimeType = normalizedMime,
            fileBytes = imageBytes,
            purpose = purpose
        )

        val response = executeTransport(
            method = "POST",
            url = endpoint,
            headers = mapOf(
                "Authorization" to "Bearer $idToken",
                "Content-Type" to multipart.contentType,
                "Accept" to "application/json"
            ),
            body = multipart.bytes,
            readTimeoutMs = UPLOAD_READ_TIMEOUT_MS,
            failureLabel = "upload image",
            tokenToRedact = idToken
        )

        if (response.statusCode !in 200..299) {
            throw mapHttpFailure(
                statusCode = response.statusCode,
                responseBody = response.body,
                defaultMessage = "Failed to upload image.",
                tokenToRedact = idToken
            )
        }

        val metadata = parseUploadMetadata(response.body)
        ItemImage(
            url = metadata.url,
            storagePath = metadata.filePath,
            fileId = metadata.fileId
        )
    }

    /**
     * Deletes an ImageKit image owned by the current authenticated user through the Worker `/delete` endpoint.
     * Returns true when deleted, or false when the file does not exist (404) and [ignoreNotFound] is true.
     */
    open suspend fun deleteImage(
        fileId: String,
        purpose: String? = null,
        ignoreNotFound: Boolean = false
    ): Boolean = withContext(Dispatchers.IO) {
        val cleanFileId = fileId.trim()
        require(cleanFileId.isNotEmpty() && SAFE_FILE_ID_REGEX.matches(cleanFileId)) {
            "Invalid ImageKit fileId."
        }
        val cleanPurpose = purpose?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        if (cleanPurpose != null) {
            validatePurpose(cleanPurpose)
        }

        val idToken = requireIdToken()
        val endpoint = "${resolveCleanBaseUrl()}/delete"
        val payloadJson = buildDeleteJson(fileId = cleanFileId, purpose = cleanPurpose)

        val response = executeTransport(
            method = "POST",
            url = endpoint,
            headers = mapOf(
                "Authorization" to "Bearer $idToken",
                "Content-Type" to "application/json; charset=UTF-8",
                "Accept" to "application/json"
            ),
            body = payloadJson.toByteArray(Charsets.UTF_8),
            readTimeoutMs = DELETE_READ_TIMEOUT_MS,
            failureLabel = "delete image",
            tokenToRedact = idToken
        )

        if (response.statusCode == 404 && ignoreNotFound) {
            return@withContext false
        }

        if (response.statusCode !in 200..299) {
            throw mapHttpFailure(
                statusCode = response.statusCode,
                responseBody = response.body,
                defaultMessage = "Failed to delete image.",
                tokenToRedact = idToken
            )
        }

        true
    }

    private suspend fun requireIdToken(): String {
        val provided = tokenProvider?.invoke()?.trim()
        if (!provided.isNullOrEmpty()) {
            return provided
        }
        val currentUser = auth?.currentUser
            ?: throw ImageKitException(401, "You must be signed in to manage images.")
        val token = currentUser.getIdToken(false).await().token?.trim()
        if (token.isNullOrEmpty()) {
            throw ImageKitException(401, "Unable to verify session token.")
        }
        return token
    }

    private fun resolveCleanBaseUrl(): String = baseUrlProvider().trim().trimEnd('/')

    private fun executeTransport(
        method: String,
        url: String,
        headers: Map<String, String>,
        body: ByteArray,
        readTimeoutMs: Int,
        failureLabel: String,
        tokenToRedact: String
    ): ImageKitHttpResponse {
        return try {
            transport.execute(
                method = method,
                url = url,
                headers = headers,
                body = body,
                connectTimeoutMs = CONNECT_TIMEOUT_MS,
                readTimeoutMs = readTimeoutMs
            )
        } catch (e: SocketTimeoutException) {
            throw ImageKitException(
                statusCode = null,
                message = "Timed out trying to $failureLabel. Please check your connection and try again.",
                cause = e
            )
        } catch (e: IOException) {
            val safeDetail = redactSensitive(e.message, tokenToRedact)
                .ifBlank { "Network error while attempting to $failureLabel." }
            throw ImageKitException(
                statusCode = null,
                message = "Network error trying to $failureLabel: $safeDetail",
                cause = e
            )
        }
    }

    internal fun parseUploadMetadata(responseBody: String): ImageKitUploadMetadata {
        val fileId = extractJsonString(responseBody, "fileId")?.trim().orEmpty()
        val name = extractJsonString(responseBody, "name")?.trim().orEmpty()
        val filePath = extractJsonString(responseBody, "filePath")?.trim().orEmpty()
        val url = extractJsonString(responseBody, "url")?.trim().orEmpty()
        val mime = extractJsonString(responseBody, "mime")?.trim().orEmpty()
        val size = extractJsonLong(responseBody, "size") ?: 0L

        if (fileId.isBlank() || url.isBlank() || filePath.isBlank()) {
            throw ImageKitException(
                statusCode = 502,
                message = "Image upload response was incomplete."
            )
        }
        return ImageKitUploadMetadata(
            fileId = fileId,
            name = name,
            filePath = filePath,
            url = url,
            size = size,
            mime = mime
        )
    }

    private fun mapHttpFailure(
        statusCode: Int,
        responseBody: String,
        defaultMessage: String,
        tokenToRedact: String
    ): ImageKitException {
        val parsedError = redactSensitive(extractJsonString(responseBody, "error"), tokenToRedact)
        val message = when (statusCode) {
            401 -> "Your session expired. Please sign in again."
            403 -> "You do not have permission to perform this image action."
            404 -> "Image file does not exist."
            413 -> parsedError.ifBlank { "Image exceeds the 5 MB upload limit." }
            415 -> parsedError.ifBlank { "Unsupported image format. Only JPEG, PNG, and WebP are allowed." }
            in 500..599 -> "Image storage service is temporarily unavailable. Please try again."
            else -> parsedError.ifBlank { "$defaultMessage (HTTP $statusCode)" }
        }
        return ImageKitException(statusCode = statusCode, message = message)
    }

    private fun validatePurpose(purpose: String) {
        require(purpose == Constants.WORKER_PURPOSE_ITEM || purpose == Constants.WORKER_PURPOSE_PROFILE) {
            "Unsupported upload purpose: $purpose"
        }
    }

    private data class MultipartPayload(
        val contentType: String,
        val bytes: ByteArray
    )

    private fun buildMultipartBody(
        fieldName: String,
        fileName: String,
        mimeType: String,
        fileBytes: ByteArray,
        purpose: String
    ): MultipartPayload {
        val boundary = "FindItBoundary-${UUID.randomUUID()}"
        val out = ByteArrayOutputStream()

        fun writeAscii(text: String) {
            out.write(text.toByteArray(Charsets.UTF_8))
        }

        // Purpose text field
        writeAscii("--$boundary\r\n")
        writeAscii("Content-Disposition: form-data; name=\"purpose\"\r\n\r\n")
        writeAscii("$purpose\r\n")

        // File binary field
        val safeFileName = fileName.replace("\"", "").replace("\r", "").replace("\n", "")
        writeAscii("--$boundary\r\n")
        writeAscii("Content-Disposition: form-data; name=\"$fieldName\"; filename=\"$safeFileName\"\r\n")
        writeAscii("Content-Type: $mimeType\r\n\r\n")
        out.write(fileBytes)
        writeAscii("\r\n--$boundary--\r\n")

        return MultipartPayload(
            contentType = "multipart/form-data; boundary=$boundary",
            bytes = out.toByteArray()
        )
    }

    private fun buildDeleteJson(fileId: String, purpose: String?): String {
        val escapedId = escapeJsonString(fileId)
        return if (purpose != null) {
            val escapedPurpose = escapeJsonString(purpose)
            """{"fileId":"$escapedId","purpose":"$escapedPurpose"}"""
        } else {
            """{"fileId":"$escapedId"}"""
        }
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val UPLOAD_READ_TIMEOUT_MS = 30_000
        private const val DELETE_READ_TIMEOUT_MS = 20_000

        private val SAFE_FILE_ID_REGEX = Regex("^[A-Za-z0-9_-]{1,128}$")
        private val ALLOWED_MIME_EXTENSIONS = mapOf(
            "image/jpeg" to "jpg",
            "image/png" to "png",
            "image/webp" to "webp"
        )

        internal fun readBoundedBytes(stream: InputStream, maxBytes: Int): ByteArray {
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            val output = ByteArrayOutputStream()
            var totalRead = 0L
            while (true) {
                val read = stream.read(buffer)
                if (read <= 0) break
                totalRead += read
                if (totalRead > maxBytes) {
                    throw IllegalArgumentException(
                        "Image must be greater than 0 bytes and must not exceed 5 MB."
                    )
                }
                output.write(buffer, 0, read)
            }
            return output.toByteArray()
        }

        private fun redactSensitive(raw: String?, tokenToRedact: String): String {
            val text = raw?.trim().orEmpty()
            if (text.isEmpty()) return ""
            return if (tokenToRedact.isNotEmpty()) {
                text.replace(tokenToRedact, "[REDACTED]")
            } else {
                text
            }
        }

        private fun escapeJsonString(value: String): String {
            val sb = StringBuilder(value.length + 8)
            for (ch in value) {
                when (ch) {
                    '\\' -> sb.append("\\\\")
                    '"' -> sb.append("\\\"")
                    '\n' -> sb.append("\\n")
                    '\r' -> sb.append("\\r")
                    '\t' -> sb.append("\\t")
                    else -> sb.append(ch)
                }
            }
            return sb.toString()
        }

        private fun extractJsonString(json: String, fieldName: String): String? {
            val regex = Regex(""""${Regex.escape(fieldName)}"\s*:\s*"((?:\\.|[^"\\])*)"""")
            val raw = regex.find(json)?.groupValues?.getOrNull(1) ?: return null
            return unescapeJsonString(raw)
        }

        private fun extractJsonLong(json: String, fieldName: String): Long? {
            val regex = Regex(""""${Regex.escape(fieldName)}"\s*:\s*(\d+)""")
            return regex.find(json)?.groupValues?.getOrNull(1)?.toLongOrNull()
        }

        private fun unescapeJsonString(value: String): String {
            val sb = StringBuilder(value.length)
            var i = 0
            while (i < value.length) {
                val ch = value[i]
                if (ch == '\\' && i + 1 < value.length) {
                    val next = value[i + 1]
                    when (next) {
                        '\\' -> sb.append('\\')
                        '"' -> sb.append('"')
                        '/' -> sb.append('/')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        else -> sb.append(next)
                    }
                    i += 2
                } else {
                    sb.append(ch)
                    i++
                }
            }
            return sb.toString()
        }

        val DEFAULT_TRANSPORT = ImageKitHttpTransport { method, url, headers, body, connectTimeoutMs, readTimeoutMs ->
            val connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = connectTimeoutMs
                readTimeout = readTimeoutMs
                useCaches = false
                doOutput = true
                setFixedLengthStreamingMode(body.size)
                headers.forEach { (key, value) -> setRequestProperty(key, value) }
            }
            try {
                connection.outputStream.use { out -> out.write(body) }
                val code = connection.responseCode
                val stream = if (code in 200..299) connection.inputStream else connection.errorStream
                val responseText = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
                ImageKitHttpResponse(statusCode = code, body = responseText)
            } finally {
                connection.disconnect()
            }
        }
    }
}
