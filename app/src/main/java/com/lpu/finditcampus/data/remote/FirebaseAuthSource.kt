package com.lpu.finditcampus.data.remote

import com.google.firebase.auth.EmailAuthProvider
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import com.lpu.finditcampus.core.common.Constants
import com.lpu.finditcampus.core.config.FirebaseEnvironmentConfig
import com.lpu.finditcampus.data.remote.dto.UserDto
import com.lpu.finditcampus.domain.model.StudentUser
import kotlinx.coroutines.tasks.await

open class FirebaseAuthSource(
    private val auth: FirebaseAuth? = runCatching { FirebaseAuth.getInstance() }.getOrNull(),
    private val firestore: FirebaseFirestore? = runCatching { FirebaseFirestore.getInstance() }.getOrNull(),
    private val validateConfig: () -> Unit = { FirebaseEnvironmentConfig.validateActiveFirebaseOptionsOrThrow() }
) {
    private val firebaseAuth: FirebaseAuth
        get() = auth ?: throw IllegalStateException("Firebase Auth unavailable.")

    private val firebaseStore: FirebaseFirestore
        get() = firestore ?: throw IllegalStateException("Firebase Firestore unavailable.")

    open val currentFirebaseUser: FirebaseUser?
        get() = auth?.currentUser

    open val currentUserId: String?
        get() = auth?.currentUser?.uid

    open val currentStudentUser: StudentUser?
        get() {
            val fbUser = auth?.currentUser ?: return null
            return StudentUser(
                uid = fbUser.uid,
                fullName = fbUser.displayName.orEmpty(),
                email = fbUser.email.orEmpty(),
                isEmailVerified = fbUser.isEmailVerified
            )
        }

    suspend fun register(fullName: String, email: String, password: String): StudentUser {
        validateConfig()
        val result = firebaseAuth.createUserWithEmailAndPassword(email.trim(), password).await()
        val firebaseUser = result.user ?: throw IllegalStateException("Account creation returned null user.")

        // Send initial email verification
        runCatching { firebaseUser.sendEmailVerification().await() }

        val newUser = StudentUser(
            uid = firebaseUser.uid,
            fullName = fullName.trim(),
            email = email.trim(),
            isEmailVerified = firebaseUser.isEmailVerified,
            createdAt = System.currentTimeMillis(),
            updatedAt = System.currentTimeMillis()
        )

        // Store user document in private users collection
        val userMap = hashMapOf(
            "uid" to newUser.uid,
            "fullName" to newUser.fullName,
            "email" to newUser.email,
            "profileImageUrl" to null,
            "profileImageFileId" to null,
            "profileImagePath" to null,
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        )

        firebaseStore.collection(Constants.USERS_COLLECTION)
            .document(newUser.uid)
            .set(userMap, SetOptions.merge())
            .await()

        return newUser
    }

    suspend fun login(email: String, password: String): StudentUser {
        validateConfig()
        val result = firebaseAuth.signInWithEmailAndPassword(email.trim(), password).await()
        val firebaseUser = result.user ?: throw IllegalStateException("Sign in returned null user.")

        // Fetch or create Firestore user profile
        return fetchUserProfile(firebaseUser)
    }

    suspend fun fetchUserProfile(firebaseUser: FirebaseUser): StudentUser {
        val doc = firebaseStore.collection(Constants.USERS_COLLECTION)
            .document(firebaseUser.uid)
            .get()
            .await()

        return if (doc.exists()) {
            val dto = doc.toObject(UserDto::class.java)
            dto?.toDomain(isEmailVerified = firebaseUser.isEmailVerified)
                ?: StudentUser(
                    uid = firebaseUser.uid,
                    fullName = firebaseUser.displayName.orEmpty(),
                    email = firebaseUser.email.orEmpty(),
                    isEmailVerified = firebaseUser.isEmailVerified
                )
        } else {
            // Profile fallback if not present
            val user = StudentUser(
                uid = firebaseUser.uid,
                fullName = firebaseUser.displayName.orEmpty(),
                email = firebaseUser.email.orEmpty(),
                isEmailVerified = firebaseUser.isEmailVerified
            )
            val userMap = hashMapOf(
                "uid" to user.uid,
                "fullName" to user.fullName,
                "email" to user.email,
                "profileImageUrl" to null,
                "profileImageFileId" to null,
                "profileImagePath" to null,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            firebaseStore.collection(Constants.USERS_COLLECTION)
                .document(user.uid)
                .set(userMap, SetOptions.merge())
                .await()
            user
        }
    }

    suspend fun sendEmailVerification() {
        val user = auth?.currentUser ?: throw IllegalStateException("No authenticated user found.")
        user.sendEmailVerification().await()
    }

    suspend fun reloadUser(): StudentUser {
        val user = auth?.currentUser ?: throw IllegalStateException("No authenticated user found.")
        user.reload().await()
        return fetchUserProfile(user)
    }

    open suspend fun fetchCurrentProfile(): StudentUser? {
        val user = auth?.currentUser ?: return null
        return fetchUserProfile(user)
    }

    open suspend fun updateProfile(fullName: String, profileImageUrl: String?): StudentUser {
        val user = auth?.currentUser ?: throw IllegalStateException("No authenticated user found.")
        val updates = mutableMapOf<String, Any?>(
            "fullName" to fullName.trim(),
            "profileImageUrl" to profileImageUrl,
            "updatedAt" to FieldValue.serverTimestamp()
        )

        firebaseStore.collection(Constants.USERS_COLLECTION)
            .document(user.uid)
            .update(updates)
            .await()

        return fetchUserProfile(user)
    }

    open suspend fun updateProfileAvatarMetadata(
        fullName: String,
        profileImageUrl: String?,
        profileImageFileId: String?,
        profileImagePath: String?
    ): StudentUser {
        if (auth == null || firestore == null) {
            return updateProfile(fullName, profileImageUrl)
        }
        val user = auth.currentUser ?: throw IllegalStateException("No authenticated user found.")
        val updates = mutableMapOf<String, Any?>(
            "fullName" to fullName.trim(),
            "profileImageUrl" to profileImageUrl,
            "profileImageFileId" to profileImageFileId,
            "profileImagePath" to profileImagePath,
            "updatedAt" to FieldValue.serverTimestamp()
        )

        firebaseStore.collection(Constants.USERS_COLLECTION)
            .document(user.uid)
            .update(updates)
            .await()

        return fetchUserProfile(user)
    }

    open fun logout() {
        runCatching { auth?.signOut() }
    }

    open suspend fun reauthenticate(password: String): String {
        val user = auth?.currentUser
            ?: throw IllegalStateException(
                "No authenticated user found."
            )

        val email = user.email
            ?: throw IllegalStateException(
                "Authenticated user has no email."
            )

        if (password.isBlank()) {
            throw IllegalArgumentException(
                "Password cannot be empty."
            )
        }

        val credential = EmailAuthProvider.getCredential(
            email,
            password
        )

        // Verify the password before any deletion.
        user.reauthenticate(credential).await()

        return user.uid
    }

    open suspend fun deleteAccountAfterReauthentication() {
        val user = auth?.currentUser
            ?: throw IllegalStateException(
                "No authenticated user found."
            )

        // Best-effort client profile delete (server deleteUserAccount already removes subcollections).
        runCatching {
            firebaseStore.collection(Constants.USERS_COLLECTION)
                .document(user.uid)
                .delete()
                .await()
        }

        // Delete Firebase Authentication account.
        user.delete().await()
    }
}
