package com.lpu.finditcampus.data.repository

import android.content.Context
import android.net.Uri
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.FirebaseAuthInvalidCredentialsException
import com.google.firebase.auth.FirebaseAuthInvalidUserException
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import com.lpu.finditcampus.core.common.Constants
import com.lpu.finditcampus.core.common.Resource
import com.lpu.finditcampus.core.config.FirebaseConfigException
import com.lpu.finditcampus.core.config.FirebaseEnvironmentConfig
import com.lpu.finditcampus.data.remote.CloudFunctionClient
import com.lpu.finditcampus.data.remote.FirebaseAuthSource
import com.lpu.finditcampus.data.remote.FirebaseStorageSource
import com.lpu.finditcampus.data.remote.ImageKitWorkerClient
import com.lpu.finditcampus.domain.model.ItemImage
import com.lpu.finditcampus.domain.model.StudentUser
import com.lpu.finditcampus.domain.repository.AuthRepository
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext

class AuthRepositoryImpl(
    private val firebaseAuthSource: FirebaseAuthSource,
    private val context: Context? = null,
    private val storageSource: FirebaseStorageSource? = null,
    private val imageKitClient: ImageKitWorkerClient? = null,
    private val onCascadingAccountDeletion:
    suspend (String) -> Unit
) : AuthRepository {

    private val _currentUser = MutableStateFlow<StudentUser?>(null)
    override val currentUser: StateFlow<StudentUser?>
        get() {
            if (_currentUser.value == null) {
                _currentUser.value = firebaseAuthSource.currentStudentUser
            }
            return _currentUser.asStateFlow()
        }

    override val isUserAuthenticated: Boolean
        get() = firebaseAuthSource.currentFirebaseUser != null

    init {
        // Initialize current user state if already signed in
        firebaseAuthSource.currentFirebaseUser?.let { firebaseUser ->
            _currentUser.value = StudentUser(
                uid = firebaseUser.uid,
                fullName = firebaseUser.displayName.orEmpty(),
                email = firebaseUser.email.orEmpty(),
                isEmailVerified = firebaseUser.isEmailVerified
            )
        }
    }

    override fun register(fullName: String, email: String, password: String): Flow<Resource<StudentUser>> = flow {
        emit(Resource.Loading)
        try {
            val user = firebaseAuthSource.register(fullName, email, password)
            _currentUser.value = user
            emit(Resource.Success(user))
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            emit(Resource.Error(mapAuthException(e), e))
        }
    }

    override fun login(email: String, password: String): Flow<Resource<StudentUser>> = flow {
        emit(Resource.Loading)
        try {
            val user = firebaseAuthSource.login(email, password)
            _currentUser.value = user
            emit(Resource.Success(user))
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            emit(Resource.Error(mapAuthException(e), e))
        }
    }

    override fun sendEmailVerification(): Flow<Resource<Unit>> = flow {
        emit(Resource.Loading)
        try {
            firebaseAuthSource.sendEmailVerification()
            emit(Resource.Success(Unit))
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            emit(Resource.Error(mapAuthException(e), e))
        }
    }

    override fun reloadUser(): Flow<Resource<StudentUser>> = flow {
        emit(Resource.Loading)
        try {
            val user = firebaseAuthSource.reloadUser()
            _currentUser.value = user
            emit(Resource.Success(user))
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            emit(Resource.Error(mapAuthException(e), e))
        }
    }

    override fun updateProfile(fullName: String, profileImageUrl: String?): Flow<Resource<StudentUser>> = flow {
        emit(Resource.Loading)
        try {
            val user = firebaseAuthSource.updateProfile(fullName, profileImageUrl)
            _currentUser.value = user
            emit(Resource.Success(user))
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            emit(Resource.Error(mapAuthException(e), e))
        }
    }

    override fun uploadProfileAvatar(imageUri: Uri): Flow<Resource<StudentUser>> =
        uploadProfileAvatarWithLoader { uid ->
            val appContext = context
                ?: throw IllegalStateException("Application context unavailable for avatar upload.")
            when {
                imageKitClient != null -> imageKitClient.uploadImage(
                    context = appContext,
                    imageUri = imageUri,
                    purpose = Constants.WORKER_PURPOSE_PROFILE
                )
                storageSource != null -> storageSource.uploadProfileImage(appContext, uid, imageUri)
                else -> throw IllegalStateException("Storage service unavailable for avatar upload.")
            }
        }

    internal fun uploadProfileAvatarWithLoader(
        uploadAvatar: suspend (uid: String) -> ItemImage
    ): Flow<Resource<StudentUser>> = flow {
        emit(Resource.Loading)
        try {
            val uid = firebaseAuthSource.currentUserId
                ?: throw IllegalStateException("You must be signed in to update your avatar.")

            val previousProfile = runCatching {
                currentUser.value?.takeIf { !it.profileImageFileId.isNullOrBlank() }
                    ?: firebaseAuthSource.fetchCurrentProfile()
            }.getOrNull()

            val uploaded = uploadAvatar(uid)
            val updated = try {
                val activeName = previousProfile?.fullName
                    ?: currentUser.value?.fullName
                    ?: firebaseAuthSource.currentStudentUser?.fullName.orEmpty()
                firebaseAuthSource.updateProfileAvatarMetadata(
                    fullName = activeName,
                    profileImageUrl = uploaded.url,
                    profileImageFileId = uploaded.fileId.ifBlank { null },
                    profileImagePath = uploaded.storagePath.ifBlank { null }
                )
            } catch (firestoreError: Throwable) {
                withContext(NonCancellable) {
                    deleteUploadedAvatarBestEffort(uploaded)
                }
                throw firestoreError
            }

            // Only remove the previous avatar AFTER new Firestore metadata has saved.
            val prevFileId = previousProfile?.profileImageFileId?.trim().orEmpty()
            if (prevFileId.isNotEmpty() && prevFileId != uploaded.fileId) {
                runCatching {
                    imageKitClient?.deleteImage(
                        fileId = prevFileId,
                        purpose = Constants.WORKER_PURPOSE_PROFILE,
                        ignoreNotFound = true
                    )
                }
            }
            val prevStoragePath = previousProfile?.profileImagePath?.trim().orEmpty()
            if (prevFileId.isEmpty() && prevStoragePath.isNotEmpty() && prevStoragePath != uploaded.storagePath) {
                runCatching { storageSource?.deleteImageByPath(prevStoragePath) }
            }
            if (uploaded.fileId.isBlank()) {
                runCatching {
                    storageSource?.deleteProfileImages(uid, exceptStoragePath = uploaded.storagePath)
                }
            }

            _currentUser.value = updated
            emit(Resource.Success(updated))
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            emit(Resource.Error(mapAuthException(e), e))
        }
    }

    override fun removeProfileAvatar(): Flow<Resource<StudentUser>> = flow {
        emit(Resource.Loading)
        try {
            val uid = firebaseAuthSource.currentUserId
                ?: throw IllegalStateException("You must be signed in to remove your avatar.")
            val previousProfile = runCatching {
                currentUser.value?.takeIf { !it.profileImageFileId.isNullOrBlank() || !it.profileImagePath.isNullOrBlank() }
                    ?: firebaseAuthSource.fetchCurrentProfile()
            }.getOrNull()

            val activeName = previousProfile?.fullName
                ?: currentUser.value?.fullName
                ?: firebaseAuthSource.currentStudentUser?.fullName.orEmpty()

            val updated = firebaseAuthSource.updateProfileAvatarMetadata(
                fullName = activeName,
                profileImageUrl = null,
                profileImageFileId = null,
                profileImagePath = null
            )

            val prevFileId = previousProfile?.profileImageFileId?.trim().orEmpty()
            if (prevFileId.isNotEmpty()) {
                runCatching {
                    imageKitClient?.deleteImage(
                        fileId = prevFileId,
                        purpose = Constants.WORKER_PURPOSE_PROFILE,
                        ignoreNotFound = true
                    )
                }
            }
            val prevStoragePath = previousProfile?.profileImagePath?.trim().orEmpty()
            if (prevFileId.isEmpty() && prevStoragePath.isNotEmpty()) {
                runCatching { storageSource?.deleteImageByPath(prevStoragePath) }
            }
            runCatching { storageSource?.deleteProfileImages(uid) }

            _currentUser.value = updated
            emit(Resource.Success(updated))
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            emit(Resource.Error(mapAuthException(e), e))
        }
    }

    private suspend fun deleteUploadedAvatarBestEffort(uploaded: ItemImage) {
        val ikClient = imageKitClient
        if (uploaded.fileId.isNotBlank() && ikClient != null) {
            runCatching {
                ikClient.deleteImage(
                    fileId = uploaded.fileId,
                    purpose = Constants.WORKER_PURPOSE_PROFILE,
                    ignoreNotFound = true
                )
            }
        } else if (uploaded.storagePath.isNotBlank()) {
            runCatching { storageSource?.deleteImageByPath(uploaded.storagePath) }
        }
    }

    override fun logout() {
        firebaseAuthSource.logout()
        _currentUser.value = null
    }


    override fun deleteAccount(
        password: String
    ): Flow<Resource<Unit>> = flow {

        emit(Resource.Loading)

        try {

            // STEP 1: Verify the student's password.
            // No data is deleted if authentication fails.
            val uid = firebaseAuthSource.reauthenticate(password)

            // STEP 2: Delete associated reports and images.
            onCascadingAccountDeletion.invoke(uid)

            // STEP 3: Delete Firestore profile and
            // Firebase Authentication account, then clear local auth state.
            firebaseAuthSource.deleteAccountAfterReauthentication()
            runCatching { firebaseAuthSource.logout() }

            // STEP 4: Clear in-memory user state.
            _currentUser.value = null
            emit(Resource.Success(Unit))
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            emit(
                Resource.Error(
                    mapAuthException(e),
                    e
                )
            )
        }
    }
    private fun mapAuthException(e: Exception): String {
        if (e is FirebaseConfigException || FirebaseEnvironmentConfig.isInvalidApiKeyMessage(e.message)) {
            return e.message?.takeIf { e is FirebaseConfigException }
                ?: "Firebase is not configured with a valid API key for '${Constants.FIREBASE_PROJECT_ID}'. " +
                    "Replace app/google-services.json or run in emulator mode (-PuseFirebaseEmulator=true)."
        }
        return when (e) {
            is FirebaseAuthInvalidCredentialsException -> "Incorrect email or password."
            is FirebaseAuthInvalidUserException -> "No account found with this email. Please register first."
            is FirebaseAuthUserCollisionException -> "An account with this email address already exists."
            is FirebaseNetworkException -> "Network error. Please verify your internet connection."
            is FirebaseAuthException -> e.message ?: "Authentication failed (${e.errorCode})."
            else -> e.localizedMessage ?: "An unexpected error occurred."
        }
    }
}

internal suspend fun deleteAccountViaWorker(
    functionClient: CloudFunctionClient,
    maxPasses: Int = 10
): Map<String, Any?> {
    for (pass in 1..maxPasses) {
        val response = functionClient.postMap("api/account/delete", emptyMap())
        val deleted = when (val v = response["deleted"]) {
            is Boolean -> v
            is String -> v.equals("true", ignoreCase = true)
            else -> false
        }
        if (deleted) {
            return response
        }
        val hasMore = when (val v = response["hasMore"]) {
            is Boolean -> v
            is String -> v.equals("true", ignoreCase = true)
            else -> false
        }
        if (!hasMore) {
            break
        }
    }
    throw IllegalStateException("Account cleanup is incomplete. Please try again.")
}

internal fun isOwnedMediaPath(
    storagePath: String,
    ownerId: String,
    expectedPurpose: String? = null
): Boolean {
    val cleanOwner = ownerId.trim()
    if (cleanOwner.isEmpty()) return false
    val cleanPath = storagePath.trim().trimStart('/')
    if (cleanPath.isEmpty()) return true
    val parts = cleanPath.split('/')
    val root = parts.firstOrNull().orEmpty()
    val allowedRoots = when (expectedPurpose) {
        Constants.WORKER_PURPOSE_PROFILE -> setOf(Constants.STORAGE_PROFILE_IMAGES_PATH)
        Constants.WORKER_PURPOSE_ITEM -> setOf(Constants.STORAGE_ITEM_IMAGES_PATH)
        else -> setOf(Constants.STORAGE_ITEM_IMAGES_PATH, Constants.STORAGE_PROFILE_IMAGES_PATH)
    }
    if (root !in setOf(Constants.STORAGE_ITEM_IMAGES_PATH, Constants.STORAGE_PROFILE_IMAGES_PATH)) {
        return true
    }
    if (root !in allowedRoots) {
        return false
    }
    return parts.getOrNull(1) == cleanOwner
}

internal suspend fun executeCascadingAccountDeletion(
    uid: String,
    fetchCurrentProfile: suspend () -> StudentUser?,
    deleteProfileImage: suspend (fileId: String) -> Unit,
    deleteUserReportsAndImages: suspend (uid: String) -> Unit,
    unregisterPushTokens: suspend (uid: String) -> Unit,
    clearLocalNotifications: () -> Unit,
    deleteLegacyStorageUserImages: suspend (uid: String) -> Unit,
    runWorkerAccountDeletion: suspend () -> Map<String, Any?>,
    clearLocalCaches: suspend () -> Unit
) {
    val cleanUid = uid.trim()
    require(cleanUid.isNotEmpty()) { "User ID cannot be empty." }

    // 1. Delete user's ImageKit profile avatar while Firestore metadata and Firebase Auth token exist.
    val currentProfile = fetchCurrentProfile()
    if (currentProfile != null && currentProfile.uid.isNotBlank() && currentProfile.uid != cleanUid) {
        throw IllegalStateException("Profile does not belong to the signed-in user.")
    }
    val profileFileId = currentProfile?.profileImageFileId?.trim().orEmpty()
    val profilePath = currentProfile?.profileImagePath?.trim().orEmpty()
    if (profileFileId.isNotEmpty() && isOwnedMediaPath(profilePath, cleanUid, Constants.WORKER_PURPOSE_PROFILE)) {
        deleteProfileImage(profileFileId)
    }

    // 2. Delete user's ImageKit item images strictly BEFORE deleting Firestore report docs/Room rows,
    // then delete reports & clean up legacy Firebase Storage item files.
    deleteUserReportsAndImages(cleanUid)

    // 3. Unregister device push tokens (best-effort)
    unregisterPushTokens(cleanUid)
    clearLocalNotifications()

    // 4. Clean up any legacy Firebase Storage user files safely without masking ImageKit status.
    deleteLegacyStorageUserImages(cleanUid)

    // 5. Bounded resumable Worker cleanup (must finish deleted==true before Auth account deletion).
    runWorkerAccountDeletion()

    // 6. Clear local Room cache & pending sync queues after all remote cleanup succeeds.
    clearLocalCaches()
}
