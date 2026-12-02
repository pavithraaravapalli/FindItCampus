import java.net.URI
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.google.services)
    alias(libs.plugins.ksp)
}

val localProperties = Properties().apply {
    val localPropertiesFile = rootProject.file("local.properties")
    if (localPropertiesFile.exists()) {
        localPropertiesFile.inputStream().use { load(it) }
    }
}

fun resolveBuildProp(name: String, envVarName: String? = null): String? {
    val cliValue = gradle.startParameter.projectProperties[name]
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
    if (cliValue != null) return cliValue

    val gradleProp = (project.findProperty(name) as? String)
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
    if (gradleProp != null) return gradleProp

    val localProp = localProperties.getProperty(name)
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
    if (localProp != null) return localProp

    return envVarName?.let { System.getenv(it)?.trim()?.takeIf { v -> v.isNotEmpty() } }
}

fun normalizeWorkerUrl(raw: String?): String =
    raw.orEmpty()
        .trim()
        .replace("\"", "")
        .trimEnd('/')

fun escapeForBuildConfigString(value: String): String =
    value.replace("\\", "\\\\").replace("\"", "\\\"")

fun validateReleaseWorkerUrlOrThrow(workerUrl: String) {
    if (workerUrl.isBlank()) {
        throw GradleException(
            "Release builds require a non-empty imagekitWorkerBaseUrl. " +
                "Pass -PimagekitWorkerBaseUrl=https://... or set it in gradle.properties."
        )
    }
    val parsed = runCatching { URI.create(workerUrl) }.getOrNull()
        ?: throw GradleException("Invalid release imagekitWorkerBaseUrl: '$workerUrl'.")
    val host = parsed.host?.lowercase().orEmpty()
    if (!parsed.scheme.equals("https", ignoreCase = true) || host.isBlank()) {
        throw GradleException("Release builds require an HTTPS imagekitWorkerBaseUrl.")
    }
    if (host == "localhost" || host == "127.0.0.1") {
        throw GradleException("Release builds cannot target localhost imagekitWorkerBaseUrl.")
    }
}

val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties().apply {
    if (keystorePropertiesFile.exists()) {
        keystorePropertiesFile.inputStream().use { load(it) }
    }
}

val releaseStoreFilePath: String? =
    System.getenv("FINDIT_KEYSTORE_PATH") ?: keystoreProperties.getProperty("storeFile")
val releaseStorePassword: String? =
    System.getenv("FINDIT_KEYSTORE_PASSWORD") ?: keystoreProperties.getProperty("storePassword")
val releaseKeyAlias: String? =
    System.getenv("FINDIT_KEY_ALIAS") ?: keystoreProperties.getProperty("keyAlias")
val releaseKeyPassword: String? =
    System.getenv("FINDIT_KEY_PASSWORD") ?: keystoreProperties.getProperty("keyPassword")

val hasReleaseSigning = !releaseStoreFilePath.isNullOrBlank() &&
    !releaseStorePassword.isNullOrBlank() &&
    !releaseKeyAlias.isNullOrBlank() &&
    !releaseKeyPassword.isNullOrBlank() &&
    rootProject.file(releaseStoreFilePath).exists()

android {
    namespace = "com.lpu.finditcampus"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.lpu.finditcampus"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"

        val useFirebaseEmulator =
            resolveBuildProp("useFirebaseEmulator", "USE_FIREBASE_EMULATOR")?.toBoolean() ?: false
        val rawEmulatorHost =
            resolveBuildProp("firebaseEmulatorHost", "FIREBASE_EMULATOR_HOST")
                ?.replace("\"", "")
                ?.takeIf { it.isNotEmpty() }
                ?: "10.0.2.2"
        val cliExplicitWorkerUrl = gradle.startParameter.projectProperties["imagekitWorkerBaseUrl"]
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
        val configuredWorkerUrl = normalizeWorkerUrl(
            resolveBuildProp("imagekitWorkerBaseUrl", "IMAGEKIT_WORKER_BASE_URL")
        )
        val debugWorkerUrl = if (useFirebaseEmulator && cliExplicitWorkerUrl == null) {
            "http://$rawEmulatorHost:8787"
        } else {
            configuredWorkerUrl
        }
        if (debugWorkerUrl.isBlank()) {
            throw GradleException(
                "Debug builds require imagekitWorkerBaseUrl (or -PuseFirebaseEmulator=true). " +
                    "Set imagekitWorkerBaseUrl in gradle.properties or pass -PimagekitWorkerBaseUrl=https://..."
            )
        }
        val parsedDebugUrl = runCatching { URI.create(debugWorkerUrl) }.getOrNull()
        if (
            parsedDebugUrl == null ||
            parsedDebugUrl.scheme?.lowercase() !in setOf("http", "https") ||
            parsedDebugUrl.host.isNullOrBlank()
        ) {
            throw GradleException("Invalid debug imagekitWorkerBaseUrl: '$debugWorkerUrl'.")
        }

        buildConfigField("boolean", "USE_FIREBASE_EMULATOR", useFirebaseEmulator.toString())
        buildConfigField(
            "String",
            "FIREBASE_EMULATOR_HOST",
            "\"${escapeForBuildConfigString(rawEmulatorHost)}\""
        )
        buildConfigField(
            "String",
            "IMAGEKIT_WORKER_BASE_URL",
            "\"${escapeForBuildConfigString(configuredWorkerUrl)}\""
        )

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = rootProject.file(releaseStoreFilePath!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        debug {
            applicationIdSuffix = ".debug"
            isDebuggable = true
            val useEmulatorInDebug =
                resolveBuildProp("useFirebaseEmulator", "USE_FIREBASE_EMULATOR")?.toBoolean() ?: false
            val emulatorHostInDebug =
                resolveBuildProp("firebaseEmulatorHost", "FIREBASE_EMULATOR_HOST")
                    ?.replace("\"", "")
                    ?.takeIf { it.isNotEmpty() }
                    ?: "10.0.2.2"
            val cliDebugWorkerUrl = gradle.startParameter.projectProperties["imagekitWorkerBaseUrl"]
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
            if (useEmulatorInDebug && cliDebugWorkerUrl == null) {
                buildConfigField(
                    "String",
                    "IMAGEKIT_WORKER_BASE_URL",
                    "\"${escapeForBuildConfigString("http://$emulatorHostInDebug:8787")}\""
                )
            }
        }
    }

    val releaseWorkerUrlForValidation = normalizeWorkerUrl(
        resolveBuildProp("imagekitWorkerBaseUrl", "IMAGEKIT_WORKER_BASE_URL")
    )
    tasks.matching { it.name.contains("Release") }.configureEach {
        doFirst {
            validateReleaseWorkerUrlOrThrow(releaseWorkerUrlForValidation)
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.play.services)

    // Room
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    // Firebase (BoM)
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.auth)
    implementation(libs.firebase.firestore)
    implementation(libs.firebase.storage)
    implementation(libs.firebase.messaging)

    // Coil Image Loading
    implementation(libs.coil.compose)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)

    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
