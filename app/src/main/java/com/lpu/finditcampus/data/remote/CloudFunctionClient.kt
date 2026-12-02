package com.lpu.finditcampus.data.remote

import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.lpu.finditcampus.BuildConfig
import com.lpu.finditcampus.core.common.Constants
import com.lpu.finditcampus.core.config.FirebaseEnvironmentConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

open class CloudFunctionClient(
    private val auth: FirebaseAuth? = runCatching { FirebaseAuth.getInstance() }.getOrNull()
) {
    open suspend fun getMap(
        functionName: String,
        queryParams: Map<String, String> = emptyMap()
    ): Map<String, Any?> = withContext(Dispatchers.IO) {
        val currentUser = auth?.currentUser
            ?: throw IllegalStateException("You must be signed in to perform this action.")

        val idToken = currentUser.getIdToken(false).await().token
            ?: throw IllegalStateException("Unable to verify session token.")

        val baseEndpoint = resolveEndpoint(functionName)
        val endpoint = if (queryParams.isEmpty()) {
            baseEndpoint
        } else {
            val encoded = queryParams.entries
                .filter { it.value.isNotBlank() }
                .joinToString("&") { (k, v) ->
                    "${URLEncoder.encode(k, Charsets.UTF_8.name())}=${URLEncoder.encode(v, Charsets.UTF_8.name())}"
                }
            if (encoded.isEmpty()) baseEndpoint else "$baseEndpoint?$encoded"
        }

        val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 15000
            readTimeout = 20000
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Authorization", "Bearer $idToken")
        }

        try {
            val code = connection.responseCode
            val stream = if (code in 200..299) {
                connection.inputStream
            } else {
                connection.errorStream
            }
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()

            if (code !in 200..299) {
                throw IllegalStateException(
                    mapHttpErrorMessage(
                        statusCode = code,
                        responseBody = body,
                        functionName = functionName
                    )
                )
            }
            val json = runCatching { JSONObject(body) }.getOrNull() ?: JSONObject()
            jsonObjectToMap(json)
        } finally {
            connection.disconnect()
        }
    }

    open suspend fun postMap(
        functionName: String,
        payload: Map<String, Any?>
    ): Map<String, Any?> {
        val jsonPayload = JSONObject()
        payload.forEach { (key, value) ->
            if (value != null) {
                jsonPayload.put(key, value)
            }
        }
        val response = postJson(functionName, jsonPayload)
        return jsonObjectToMap(response)
    }

    open suspend fun postJson(
        functionName: String,
        payload: JSONObject
    ): JSONObject = withContext(Dispatchers.IO) {
        val currentUser = auth?.currentUser
            ?: throw IllegalStateException("You must be signed in to perform this action.")

        val idToken = currentUser.getIdToken(false).await().token
            ?: throw IllegalStateException("Unable to verify session token.")

        val endpoint = resolveEndpoint(functionName)

        val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15000
            readTimeout = 20000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            setRequestProperty("Authorization", "Bearer $idToken")
        }

        try {
            connection.outputStream.use { out ->
                out.write(payload.toString().toByteArray(Charsets.UTF_8))
            }

            val code = connection.responseCode
            val stream = if (code in 200..299) {
                connection.inputStream
            } else {
                connection.errorStream
            }
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()

            if (code !in 200..299) {
                throw IllegalStateException(
                    mapHttpErrorMessage(
                        statusCode = code,
                        responseBody = body,
                        functionName = functionName
                    )
                )
            }
            runCatching { JSONObject(body) }.getOrNull() ?: JSONObject()
        } finally {
            connection.disconnect()
        }
    }

    open fun resolveEndpoint(functionName: String): String {
        val trimmed = functionName.trim()
        val options = runCatching { FirebaseApp.getInstance().options }.getOrNull()
        val normalizedRoute = trimmed.trimStart('/')
        if (normalizedRoute.startsWith("api/")) {
            return FirebaseEnvironmentConfig.buildWorkerApiEndpoint(
                apiPath = "/$normalizedRoute",
                configuredWorkerBaseUrl = BuildConfig.IMAGEKIT_WORKER_BASE_URL,
                isDebug = BuildConfig.DEBUG,
                useEmulatorFlag = BuildConfig.USE_FIREBASE_EMULATOR,
                emulatorHost = BuildConfig.FIREBASE_EMULATOR_HOST,
                configuredProjectId = options?.projectId,
                configuredApiKey = options?.apiKey,
                configuredProjectNumber = options?.gcmSenderId
            )
        }
        return FirebaseEnvironmentConfig.buildFunctionEndpoint(
            functionName = trimmed,
            region = Constants.FUNCTIONS_REGION,
            isDebug = BuildConfig.DEBUG,
            useEmulatorFlag = BuildConfig.USE_FIREBASE_EMULATOR,
            emulatorHost = BuildConfig.FIREBASE_EMULATOR_HOST,
            configuredProjectId = options?.projectId,
            configuredApiKey = options?.apiKey,
            configuredProjectNumber = options?.gcmSenderId
        )
    }

    private fun jsonObjectToMap(json: JSONObject): Map<String, Any?> {
        val result = mutableMapOf<String, Any?>()
        val keys = json.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val value = json.opt(key)
            result[key] = when (value) {
                is JSONObject -> jsonObjectToMap(value)
                JSONObject.NULL -> null
                else -> value
            }
        }
        return result
    }

    companion object {
        private val ERROR_FIELD_REGEX = Regex(""""error"\s*:\s*"((?:\\.|[^"\\])*)"""")

        internal fun mapHttpErrorMessage(
            statusCode: Int,
            responseBody: String,
            functionName: String
        ): String {
            val serverError = ERROR_FIELD_REGEX.find(responseBody)
                ?.groupValues
                ?.getOrNull(1)
                ?.replace("\\\"", "\"")
                ?.replace("\\\\", "\\")
                ?.trim()
                .orEmpty()

            if (serverError.isNotBlank()) {
                return serverError
            }

            val isWorkerRoute = functionName.trim().trimStart('/').startsWith("api/")
            return when (statusCode) {
                404 -> if (isWorkerRoute) {
                    "Worker endpoint '/${functionName.trim().trimStart('/')}' returned 404 Not Found. Deploy the updated Cloudflare Worker."
                } else {
                    "Backend service '$functionName' returned 404 Not Found. Deploy Firebase Cloud Functions to '${Constants.FUNCTIONS_REGION}' for project '${Constants.FIREBASE_PROJECT_ID}'."
                }
                401 -> "Your session expired or could not be verified. Please sign in again."
                403 -> "You do not have permission to perform this action."
                429 -> "Too many requests. Please wait a minute and try again."
                502, 503 -> "Backend service is temporarily unavailable. Please try again."
                else -> "Request failed with status $statusCode."
            }
        }
    }
}
