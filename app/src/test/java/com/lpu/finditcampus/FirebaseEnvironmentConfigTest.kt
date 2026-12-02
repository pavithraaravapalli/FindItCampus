package com.lpu.finditcampus

import com.lpu.finditcampus.BuildConfig
import com.lpu.finditcampus.core.config.FirebaseConfigException
import com.lpu.finditcampus.core.config.FirebaseEnvironmentConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FirebaseEnvironmentConfigTest {

    @Test
    fun shouldUseEmulatorIsAlwaysFalseInReleaseBuilds() {
        assertFalse(FirebaseEnvironmentConfig.shouldUseEmulator(isDebug = false, useEmulatorFlag = true))
        assertFalse(FirebaseEnvironmentConfig.shouldUseEmulator(isDebug = false, useEmulatorFlag = false))
        assertFalse(FirebaseEnvironmentConfig.shouldUseEmulator(isDebug = true, useEmulatorFlag = false))
        assertTrue(FirebaseEnvironmentConfig.shouldUseEmulator(isDebug = true, useEmulatorFlag = true))
    }

    @Test
    fun resolveEmulatorHostNormalizesBlankSchemesAndPorts() {
        assertEquals("10.0.2.2", FirebaseEnvironmentConfig.resolveEmulatorHost(null))
        assertEquals("10.0.2.2", FirebaseEnvironmentConfig.resolveEmulatorHost("   "))
        assertEquals("127.0.0.1", FirebaseEnvironmentConfig.resolveEmulatorHost("http://127.0.0.1:5001/"))
        assertEquals("192.168.1.45", FirebaseEnvironmentConfig.resolveEmulatorHost(" 192.168.1.45 "))
    }

    @Test
    fun placeholderConfigDetectionFlagsStubGoogleServicesValues() {
        assertTrue(
            FirebaseEnvironmentConfig.isPlaceholderConfig(
                projectId = "finditcampus-lpu",
                apiKey = "AIzaSyD-PlaceholderKeyForCompilationOnly",
                projectNumber = "123456789012"
            )
        )
        assertTrue(
            FirebaseEnvironmentConfig.isPlaceholderConfig(
                projectId = "findit-campus-f5785",
                apiKey = ""
            )
        )
        assertFalse(
            FirebaseEnvironmentConfig.isPlaceholderConfig(
                projectId = "findit-campus-f5785",
                apiKey = "AIzaSyRealFirebaseSdkKey123",
                projectNumber = "987654321098"
            )
        )
    }

    @Test
    fun emulatorEndpointNormalizesPlaceholderProjectIdToCanonicalProjectAndUsesCustomHost() {
        val endpoint = FirebaseEnvironmentConfig.buildFunctionEndpoint(
            functionName = "submitClaim",
            region = "asia-south1",
            isDebug = true,
            useEmulatorFlag = true,
            emulatorHost = "192.168.1.50",
            configuredProjectId = "finditcampus-lpu",
            configuredApiKey = "AIzaSyD-PlaceholderKeyForCompilationOnly"
        )

        assertEquals(
            "http://192.168.1.50:5001/findit-campus-f5785/asia-south1/submitClaim",
            endpoint
        )
    }

    @Test(expected = FirebaseConfigException::class)
    fun liveEndpointRejectsPlaceholderConfig() {
        FirebaseEnvironmentConfig.buildFunctionEndpoint(
            functionName = "submitClaim",
            region = "asia-south1",
            isDebug = true,
            useEmulatorFlag = false,
            emulatorHost = "10.0.2.2",
            configuredProjectId = "finditcampus-lpu",
            configuredApiKey = "AIzaSyD-PlaceholderKeyForCompilationOnly",
            configuredProjectNumber = "123456789012"
        )
    }

    @Test(expected = FirebaseConfigException::class)
    fun liveEndpointRejectsWrongFirebaseProject() {
        FirebaseEnvironmentConfig.buildFunctionEndpoint(
            functionName = "submitClaim",
            region = "asia-south1",
            isDebug = false,
            useEmulatorFlag = true,
            emulatorHost = "10.0.2.2",
            configuredProjectId = "other-firebase-project",
            configuredApiKey = "AIzaSyValidLookingKeyValue123"
        )
    }

    @Test
    fun liveEndpointReturnsHttpsProductionUrlWhenConfigIsValid() {
        val endpoint = FirebaseEnvironmentConfig.buildFunctionEndpoint(
            functionName = "submitClaim",
            region = "asia-south1",
            isDebug = false,
            useEmulatorFlag = true, // Ignored in release
            emulatorHost = "10.0.2.2",
            configuredProjectId = "findit-campus-f5785",
            configuredApiKey = "AIzaSyValidLookingKeyValue123",
            configuredProjectNumber = "987654321098"
        )

        assertEquals(
            "https://asia-south1-findit-campus-f5785.cloudfunctions.net/submitClaim",
            endpoint
        )
    }

    @Test
    fun imageKitWorkerUrlEnforcesHttpsInReleaseAndNormalizesLocalhostToEmulatorHostInDebug() {
        // Release requires non-blank HTTPS URL
        assertEquals(
            "https://upload.example.workers.dev",
            FirebaseEnvironmentConfig.resolveImageKitWorkerBaseUrl(
                configuredUrl = "https://upload.example.workers.dev/",
                isDebug = false,
                useEmulatorFlag = false
            )
        )
        assertTrue(
            runCatching {
                FirebaseEnvironmentConfig.resolveImageKitWorkerBaseUrl(
                    configuredUrl = "http://upload.example.workers.dev",
                    isDebug = false,
                    useEmulatorFlag = false
                )
            }.isFailure
        )
        assertTrue(
            runCatching {
                FirebaseEnvironmentConfig.resolveImageKitWorkerBaseUrl(
                    configuredUrl = "",
                    isDebug = false,
                    useEmulatorFlag = true
                )
            }.isFailure
        )

        // Debug emulator defaults blank URL to http://10.0.2.2:8787 and normalizes localhost
        assertEquals(
            "http://10.0.2.2:8787",
            FirebaseEnvironmentConfig.resolveImageKitWorkerBaseUrl(
                configuredUrl = "",
                isDebug = true,
                useEmulatorFlag = true,
                emulatorHost = "10.0.2.2"
            )
        )
        assertEquals(
            "http://10.0.2.2:8787",
            FirebaseEnvironmentConfig.resolveImageKitWorkerBaseUrl(
                configuredUrl = "http://localhost:8787/",
                isDebug = true,
                useEmulatorFlag = false,
                emulatorHost = null
            )
        )
    }

    @Test
    fun buildWorkerApiEndpointTargetsProductionWorkerInReleaseAndEmulatorInDebug() {
        val prodUrl = FirebaseEnvironmentConfig.buildWorkerApiEndpoint(
            apiPath = "/api/claims/submit",
            configuredWorkerBaseUrl = "https://findit-campus-imagekit-upload.aravapallipavithrashetty.workers.dev/",
            isDebug = false,
            useEmulatorFlag = true,
            emulatorHost = "10.0.2.2",
            configuredProjectId = "findit-campus-f5785",
            configuredApiKey = "AIzaSyValidLookingKeyValue123",
            configuredProjectNumber = "987654321098"
        )
        assertEquals(
            "https://findit-campus-imagekit-upload.aravapallipavithrashetty.workers.dev/api/claims/submit",
            prodUrl
        )

        val emulatorUrl = FirebaseEnvironmentConfig.buildWorkerApiEndpoint(
            apiPath = "api/claims/handover",
            configuredWorkerBaseUrl = "",
            isDebug = true,
            useEmulatorFlag = true,
            emulatorHost = "192.168.1.50"
        )
        assertEquals(
            "http://192.168.1.50:8787/api/claims/handover",
            emulatorUrl
        )
    }

    @Test
    fun debugBuildConfigPropagatesDeployedWorkerUrlAndPassesValidation() {
        val resolved = FirebaseEnvironmentConfig.resolveImageKitWorkerBaseUrl(
            configuredUrl = BuildConfig.IMAGEKIT_WORKER_BASE_URL,
            isDebug = BuildConfig.DEBUG,
            useEmulatorFlag = BuildConfig.USE_FIREBASE_EMULATOR,
            emulatorHost = BuildConfig.FIREBASE_EMULATOR_HOST
        )
        assertTrue("Worker base URL must never be blank", resolved.isNotBlank())
        if (!BuildConfig.USE_FIREBASE_EMULATOR) {
            assertEquals(
                "https://findit-campus-imagekit-upload.aravapallipavithrashetty.workers.dev",
                resolved
            )
            // Deployed HTTPS URL must also satisfy release validation
            assertEquals(
                resolved,
                FirebaseEnvironmentConfig.resolveImageKitWorkerBaseUrl(
                    configuredUrl = BuildConfig.IMAGEKIT_WORKER_BASE_URL,
                    isDebug = false,
                    useEmulatorFlag = false
                )
            )
        }
    }
}
