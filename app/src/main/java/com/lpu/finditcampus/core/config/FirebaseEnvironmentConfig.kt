package com.lpu.finditcampus.core.config

import com.google.firebase.FirebaseApp
import com.lpu.finditcampus.BuildConfig
import com.lpu.finditcampus.core.common.Constants

class FirebaseConfigException(message: String) : IllegalStateException(message)

/**
 * Centralizes emulator vs. live Firebase configuration resolution and placeholder detection
 * so invalid configs fail fast instead of falling back to mock authentication or targeting
 * the wrong Firebase project.
 */
object FirebaseEnvironmentConfig {

    private val placeholderProjectIds = setOf("finditcampus-lpu")

    fun shouldUseEmulator(
        isDebug: Boolean = BuildConfig.DEBUG,
        useEmulatorFlag: Boolean = BuildConfig.USE_FIREBASE_EMULATOR
    ): Boolean = isDebug && useEmulatorFlag

    fun resolveEmulatorHost(configuredHost: String? = BuildConfig.FIREBASE_EMULATOR_HOST): String {
        val cleaned = configuredHost
            ?.trim()
            ?.removePrefix("http://")
            ?.removePrefix("https://")
            ?.substringBefore('/')
            ?.substringBefore(':')
            ?.trim()
            .orEmpty()
        return cleaned.ifBlank { Constants.DEFAULT_EMULATOR_HOST }
    }

    fun isPlaceholderConfig(
        projectId: String?,
        apiKey: String?,
        projectNumber: String? = null
    ): Boolean {
        val trimmedProjectId = projectId?.trim().orEmpty()
        val trimmedApiKey = apiKey?.trim().orEmpty()
        val trimmedProjectNumber = projectNumber?.trim().orEmpty()

        return trimmedProjectId.isEmpty() ||
            trimmedProjectId in placeholderProjectIds ||
            trimmedProjectId.contains("placeholder", ignoreCase = true) ||
            trimmedApiKey.isEmpty() ||
            trimmedApiKey.contains("placeholder", ignoreCase = true) ||
            trimmedProjectNumber == "123456789012"
    }

    fun isInvalidApiKeyMessage(message: String?): Boolean {
        val text = message.orEmpty()
        return text.contains("API key not valid", ignoreCase = true) ||
            text.contains("AIzaSyD-Placeholder", ignoreCase = true) ||
            text.contains("Placeholder", ignoreCase = true) ||
            text.contains("INVALID_KEY", ignoreCase = true)
    }

    fun resolveProjectId(
        configuredProjectId: String?,
        isEmulator: Boolean
    ): String {
        val trimmed = configuredProjectId?.trim().orEmpty()
        if (isEmulator) {
            return if (trimmed.isEmpty() || trimmed in placeholderProjectIds) {
                Constants.FIREBASE_PROJECT_ID
            } else {
                trimmed
            }
        }
        return trimmed.ifEmpty { Constants.FIREBASE_PROJECT_ID }
    }

    fun validateLiveConfigOrThrow(
        projectId: String?,
        apiKey: String?,
        projectNumber: String? = null,
        isEmulator: Boolean = shouldUseEmulator()
    ) {
        if (isEmulator) return

        if (isPlaceholderConfig(projectId = projectId, apiKey = apiKey, projectNumber = projectNumber)) {
            throw FirebaseConfigException(
                "Firebase is configured with placeholder credentials (project '${projectId.orEmpty()}'). " +
                    "Replace app/google-services.json with the real Firebase config for " +
                    "'${Constants.FIREBASE_PROJECT_ID}' or enable emulator mode (-PuseFirebaseEmulator=true)."
            )
        }

        val normalizedProjectId = projectId?.trim().orEmpty()
        if (normalizedProjectId != Constants.FIREBASE_PROJECT_ID) {
            throw FirebaseConfigException(
                "Configured Firebase project '$normalizedProjectId' does not match expected project " +
                    "'${Constants.FIREBASE_PROJECT_ID}'."
            )
        }
    }

    fun validateActiveFirebaseOptionsOrThrow(
        isEmulator: Boolean = shouldUseEmulator()
    ) {
        if (isEmulator) return
        val options = runCatching { FirebaseApp.getInstance().options }.getOrNull() ?: return
        validateLiveConfigOrThrow(
            projectId = options.projectId,
            apiKey = options.apiKey,
            projectNumber = options.gcmSenderId,
            isEmulator = false
        )
    }

    fun buildFunctionEndpoint(
        functionName: String,
        region: String = Constants.FUNCTIONS_REGION,
        isDebug: Boolean = BuildConfig.DEBUG,
        useEmulatorFlag: Boolean = BuildConfig.USE_FIREBASE_EMULATOR,
        emulatorHost: String? = BuildConfig.FIREBASE_EMULATOR_HOST,
        configuredProjectId: String?,
        configuredApiKey: String?,
        configuredProjectNumber: String? = null
    ): String {
        val useEmulator = shouldUseEmulator(isDebug = isDebug, useEmulatorFlag = useEmulatorFlag)
        if (!useEmulator) {
            validateLiveConfigOrThrow(
                projectId = configuredProjectId,
                apiKey = configuredApiKey,
                projectNumber = configuredProjectNumber,
                isEmulator = false
            )
            val projectId = resolveProjectId(configuredProjectId, isEmulator = false)
            return "https://$region-$projectId.cloudfunctions.net/$functionName"
        }

        val host = resolveEmulatorHost(emulatorHost)
        val projectId = resolveProjectId(configuredProjectId, isEmulator = true)
        return "http://$host:${Constants.EMULATOR_FUNCTIONS_PORT}/$projectId/$region/$functionName"
    }

    fun buildWorkerApiEndpoint(
        apiPath: String,
        configuredWorkerBaseUrl: String? = BuildConfig.IMAGEKIT_WORKER_BASE_URL,
        isDebug: Boolean = BuildConfig.DEBUG,
        useEmulatorFlag: Boolean = BuildConfig.USE_FIREBASE_EMULATOR,
        emulatorHost: String? = BuildConfig.FIREBASE_EMULATOR_HOST,
        configuredProjectId: String? = null,
        configuredApiKey: String? = null,
        configuredProjectNumber: String? = null
    ): String {
        val useEmulator = shouldUseEmulator(isDebug = isDebug, useEmulatorFlag = useEmulatorFlag)
        if (!useEmulator && (configuredProjectId != null || configuredApiKey != null)) {
            validateLiveConfigOrThrow(
                projectId = configuredProjectId,
                apiKey = configuredApiKey,
                projectNumber = configuredProjectNumber,
                isEmulator = false
            )
        }
        val baseUrl = resolveImageKitWorkerBaseUrl(
            configuredUrl = configuredWorkerBaseUrl,
            isDebug = isDebug,
            useEmulatorFlag = useEmulatorFlag,
            emulatorHost = emulatorHost
        )
        val normalizedPath = "/" + apiPath.trim().trimStart('/')
        return "$baseUrl$normalizedPath"
    }

    fun resolveImageKitWorkerBaseUrl(
        configuredUrl: String?,
        isDebug: Boolean = BuildConfig.DEBUG,
        useEmulatorFlag: Boolean = BuildConfig.USE_FIREBASE_EMULATOR,
        emulatorHost: String? = BuildConfig.FIREBASE_EMULATOR_HOST
    ): String {
        val raw = configuredUrl?.trim()?.trimEnd('/').orEmpty()
        val useEmulator = shouldUseEmulator(isDebug = isDebug, useEmulatorFlag = useEmulatorFlag)

        if (!isDebug) {
            if (raw.isEmpty()) {
                throw IllegalStateException(
                    "ImageKit Worker URL is not configured for release builds. Pass -PimagekitWorkerBaseUrl=https://..."
                )
            }
            val parsed = java.net.URI.create(raw)
            if (!parsed.scheme.equals("https", ignoreCase = true) || parsed.host.isNullOrBlank()) {
                throw IllegalStateException("Release builds require an HTTPS IMAGEKIT_WORKER_BASE_URL.")
            }
            val lowerHost = parsed.host.lowercase()
            if (lowerHost == "localhost" || lowerHost == "127.0.0.1") {
                throw IllegalStateException("Release builds cannot target localhost ImageKit Worker URLs.")
            }
            return raw
        }

        if (raw.isEmpty()) {
            if (useEmulator) {
                val host = resolveEmulatorHost(emulatorHost)
                return "http://$host:${Constants.EMULATOR_WORKER_PORT}"
            }
            throw IllegalStateException(
                "ImageKit Worker URL is not configured. Pass -PimagekitWorkerBaseUrl=... or enable emulator mode (-PuseFirebaseEmulator=true)."
            )
        }

        val parsed = runCatching { java.net.URI.create(raw) }.getOrNull()
            ?: throw IllegalStateException("Invalid IMAGEKIT_WORKER_BASE_URL.")
        val scheme = parsed.scheme?.lowercase().orEmpty()
        if (scheme !in setOf("http", "https") || parsed.host.isNullOrBlank()) {
            throw IllegalStateException("IMAGEKIT_WORKER_BASE_URL must be an HTTP or HTTPS URL.")
        }

        // Android emulator cannot reach host machine via localhost/127.0.0.1; rewrite to emulator host (10.0.2.2 by default).
        val hostLower = parsed.host.lowercase()
        return if (hostLower == "localhost" || hostLower == "127.0.0.1") {
            val targetHost = resolveEmulatorHost(emulatorHost)
            val portSegment = if (parsed.port != -1) ":${parsed.port}" else ""
            val pathSegment = parsed.rawPath?.trimEnd('/').orEmpty()
            "$scheme://$targetHost$portSegment$pathSegment"
        } else {
            raw
        }
    }
}
