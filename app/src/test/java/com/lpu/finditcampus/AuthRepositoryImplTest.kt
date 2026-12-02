package com.lpu.finditcampus

import com.lpu.finditcampus.core.common.Resource
import com.lpu.finditcampus.core.config.FirebaseConfigException
import com.lpu.finditcampus.data.remote.CloudFunctionClient
import com.lpu.finditcampus.data.remote.FirebaseAuthSource
import com.lpu.finditcampus.data.remote.ImageKitWorkerClient
import com.lpu.finditcampus.data.repository.AuthRepositoryImpl
import com.lpu.finditcampus.data.repository.deleteAccountViaWorker
import com.lpu.finditcampus.data.repository.executeCascadingAccountDeletion
import com.lpu.finditcampus.domain.model.ItemImage
import com.lpu.finditcampus.domain.model.StudentUser
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthRepositoryImplTest {

    @Test
    fun testIncorrectPasswordPreventsCascadingDeletionAndAccountDeletion() = runBlocking {
        var cascadingDeletionCalled = false
        var deleteAccountAfterReauthCalled = false

        // Simulating incorrect password reauthentication failure
        val mockAuthSource = object : TestFirebaseAuthSource() {
            override suspend fun reauthenticate(password: String): String {
                if (password != "CorrectPassword123") {
                    throw IllegalArgumentException("Incorrect email or password.")
                }
                return "test_user_1"
            }

            override suspend fun deleteAccountAfterReauthentication() {
                deleteAccountAfterReauthCalled = true
            }
        }

        val repository = AuthRepositoryImpl(
            firebaseAuthSource = mockAuthSource,
            onCascadingAccountDeletion = {
                cascadingDeletionCalled = true
            }
        )

        // Attempt deletion with INCORRECT password
        val result = repository.deleteAccount("WrongPassword").first { it !is Resource.Loading }

        assertTrue("Expected error resource for wrong password", result is Resource.Error)
        assertEquals("Incorrect email or password.", (result as Resource.Error).message)
        assertFalse("Cascading report/image deletion MUST NOT run on wrong password", cascadingDeletionCalled)
        assertFalse("Account deletion MUST NOT run on wrong password", deleteAccountAfterReauthCalled)
    }

    @Test
    fun testCorrectPasswordExecutesCascadingDeletionThenDeletesAccount() = runBlocking {
        var cascadingDeletionUid: String? = null
        var deleteAccountAfterReauthCalled = false

        val mockAuthSource = object : TestFirebaseAuthSource() {
            override suspend fun reauthenticate(password: String): String {
                if (password == "CorrectPassword123") {
                    return "test_user_1"
                }
                throw IllegalArgumentException("Incorrect email or password.")
            }

            override suspend fun deleteAccountAfterReauthentication() {
                deleteAccountAfterReauthCalled = true
            }
        }

        val repository = AuthRepositoryImpl(
            firebaseAuthSource = mockAuthSource,
            onCascadingAccountDeletion = { uid ->
                cascadingDeletionUid = uid
            }
        )

        // Attempt deletion with CORRECT password
        val result = repository.deleteAccount("CorrectPassword123").first { it !is Resource.Loading }

        assertTrue("Expected success resource for correct password", result is Resource.Success)
        assertEquals("test_user_1", cascadingDeletionUid)
        assertTrue("deleteAccountAfterReauthentication MUST be called after cascading deletion", deleteAccountAfterReauthCalled)
    }

    @Test
    fun testSecondAccountReportsIsolatedDuringCascadingDeletion() = runBlocking {
        val user1Reports = mutableListOf("report_1_user_1", "report_2_user_1")
        val user2Reports = mutableListOf("report_1_user_2")

        fun cascadingDeleteForUser(targetUid: String) {
            if (targetUid == "user_1") {
                user1Reports.clear()
            } else if (targetUid == "user_2") {
                user2Reports.clear()
            }
        }

        val mockAuthSource = object : TestFirebaseAuthSource() {
            override suspend fun reauthenticate(password: String): String = "user_1"
            override suspend fun deleteAccountAfterReauthentication() {}
        }

        val repository = AuthRepositoryImpl(
            firebaseAuthSource = mockAuthSource,
            onCascadingAccountDeletion = ::cascadingDeleteForUser
        )

        repository.deleteAccount("CorrectPassword").first { it !is Resource.Loading }

        assertTrue("User 1 reports should be deleted", user1Reports.isEmpty())
        assertEquals("User 2 reports MUST remain intact", 1, user2Reports.size)
        assertEquals("report_1_user_2", user2Reports[0])
    }

    @Test
    fun testMockAccountDeletionIsBlocked() = runBlocking {
        val mockAuthSource = object : TestFirebaseAuthSource() {
            override suspend fun reauthenticate(password: String): String {
                throw IllegalStateException("Account deletion is unavailable for development mock accounts.")
            }

            override suspend fun deleteAccountAfterReauthentication() {
                throw IllegalStateException("Mock accounts cannot use Firebase account deletion.")
            }
        }

        var cascadingCalled = false
        val repository = AuthRepositoryImpl(
            firebaseAuthSource = mockAuthSource,
            onCascadingAccountDeletion = { cascadingCalled = true }
        )

        val result = repository.deleteAccount("any_password").first { it !is Resource.Loading }

        assertTrue("Expected error resource for mock account deletion", result is Resource.Error)
        assertFalse("Cascading deletion MUST NOT run for mock account", cascadingCalled)
    }

    @Test
    fun testNetworkFailureDuringCleanupDoesNotDeleteAuthAccountPrematurely() = runBlocking {
        var authAccountDeleted = false

        val mockAuthSource = object : TestFirebaseAuthSource() {
            override suspend fun reauthenticate(password: String): String = "user_1"
            override suspend fun deleteAccountAfterReauthentication() {
                authAccountDeleted = true
            }
        }

        val repository = AuthRepositoryImpl(
            firebaseAuthSource = mockAuthSource,
            onCascadingAccountDeletion = {
                throw IllegalStateException("Network error. Please verify your internet connection.")
            }
        )

        val result = repository.deleteAccount("CorrectPassword").first { it !is Resource.Loading }

        assertTrue("Expected error resource when network fails during cleanup", result is Resource.Error)
        assertFalse("Auth account MUST NOT be deleted if cleanup fails prematurely", authAccountDeleted)
    }

    @Test
    fun testPlaceholderConfigFailsRegisterAndLoginWithoutMockUserFallback() = runBlocking {
        val authSource = FirebaseAuthSource(
            auth = null,
            firestore = null,
            validateConfig = {
                throw FirebaseConfigException(
                    "Firebase is configured with placeholder credentials."
                )
            }
        )
        val repository = AuthRepositoryImpl(
            firebaseAuthSource = authSource,
            onCascadingAccountDeletion = {}
        )

        val registerResult = repository.register(
            fullName = "Test Student",
            email = "student@lpu.in",
            password = "Password123"
        ).first { it !is Resource.Loading }

        val loginResult = repository.login(
            email = "student@lpu.in",
            password = "Password123"
        ).first { it !is Resource.Loading }

        assertTrue("Register must return Error on placeholder config", registerResult is Resource.Error)
        assertTrue("Login must return Error on placeholder config", loginResult is Resource.Error)
        assertFalse("Must never authenticate a mock user", repository.isUserAuthenticated)
        assertNull("currentUser must remain null", repository.currentUser.value)
        assertNull("authSource.currentUserId must remain null", authSource.currentUserId)
        assertNull("authSource.currentStudentUser must remain null", authSource.currentStudentUser)
    }

    @Test
    fun testInvalidApiKeyMessageMapsToClearConfigErrorWithoutFallback() = runBlocking {
        val failingSource = object : FirebaseAuthSource(
            auth = null,
            firestore = null,
            validateConfig = {
                throw IllegalStateException("API key not valid. Please pass a valid API key.")
            }
        ) {}
        val repository = AuthRepositoryImpl(
            firebaseAuthSource = failingSource,
            onCascadingAccountDeletion = {}
        )

        val result = repository.login("student@lpu.in", "Password123").first { it !is Resource.Loading }

        assertTrue(result is Resource.Error)
        val message = (result as Resource.Error).message
        assertTrue("Expected actionable config error message, got: $message", message.contains("google-services.json"))
        assertFalse(repository.isUserAuthenticated)
        assertNull(repository.currentUser.value)
    }

    @Test
    fun testUpdateAndRemoveProfileAvatarStateUpdatesCleanly() = runBlocking {
        var lastPassedAvatarUrl: String? = "INITIAL"
        val authSource = object : FirebaseAuthSource(null, null) {
            override val currentUserId: String? = "student_1"
            override suspend fun updateProfile(fullName: String, profileImageUrl: String?): com.lpu.finditcampus.domain.model.StudentUser {
                lastPassedAvatarUrl = profileImageUrl
                return com.lpu.finditcampus.domain.model.StudentUser(
                    uid = "student_1",
                    fullName = fullName,
                    email = "s@lpu.in",
                    profileImageUrl = profileImageUrl,
                    isEmailVerified = true
                )
            }
        }
        val repo = AuthRepositoryImpl(
            firebaseAuthSource = authSource,
            onCascadingAccountDeletion = {}
        )

        val setAvatarResult = repo.updateProfile("Student One", "https://cdn/avatar.jpg").first { it !is Resource.Loading }
        assertTrue(setAvatarResult is Resource.Success)
        assertEquals("https://cdn/avatar.jpg", repo.currentUser.value?.profileImageUrl)

        val removeResult = repo.removeProfileAvatar().first { it !is Resource.Loading }
        assertTrue(removeResult is Resource.Success)
        assertNull(lastPassedAvatarUrl)
        assertNull(repo.currentUser.value?.profileImageUrl)
    }

    @Test
    fun testImageKitAvatarUploadReplaceRollbackAndRemoveOrdering() = runBlocking {
        val events = mutableListOf<String>()
        var failFirestoreUpdate = false
        var storedProfile = StudentUser(
            uid = "student_1",
            fullName = "Student One",
            email = "s@lpu.in",
            profileImageUrl = "https://ik.imagekit.io/c/profile_images/student_1/old.jpg",
            profileImageFileId = "ik_avatar_old",
            profileImagePath = "/profile_images/student_1/old.jpg",
            isEmailVerified = true
        )

        val authSource = object : FirebaseAuthSource(null, null) {
            override val currentUserId: String? = "student_1"
            override suspend fun fetchCurrentProfile(): StudentUser = storedProfile
            override suspend fun updateProfileAvatarMetadata(
                fullName: String,
                profileImageUrl: String?,
                profileImageFileId: String?,
                profileImagePath: String?
            ): StudentUser {
                events.add("firestore_save:$profileImageFileId")
                if (failFirestoreUpdate) throw IllegalStateException("Firestore unavailable")
                storedProfile = storedProfile.copy(
                    fullName = fullName,
                    profileImageUrl = profileImageUrl,
                    profileImageFileId = profileImageFileId,
                    profileImagePath = profileImagePath
                )
                return storedProfile
            }
        }

        val imageKitClient = object : ImageKitWorkerClient(auth = null) {
            override suspend fun deleteImage(fileId: String, purpose: String?, ignoreNotFound: Boolean): Boolean {
                events.add("delete:$fileId:$purpose")
                return true
            }
        }

        val repo = AuthRepositoryImpl(
            firebaseAuthSource = authSource,
            imageKitClient = imageKitClient,
            onCascadingAccountDeletion = {}
        )

        // 1. Replace failure on Firestore rolls back NEW avatar and never deletes OLD avatar
        failFirestoreUpdate = true
        val replaceErr = repo.uploadProfileAvatarWithLoader {
            ItemImage(
                url = "https://ik.imagekit.io/c/profile_images/student_1/new_fail.jpg",
                storagePath = "/profile_images/student_1/new_fail.jpg",
                fileId = "ik_avatar_new_fail"
            )
        }.first { it !is Resource.Loading }
        assertTrue(replaceErr is Resource.Error)
        assertEquals(
            listOf("firestore_save:ik_avatar_new_fail", "delete:ik_avatar_new_fail:profile"),
            events
        )
        assertEquals("ik_avatar_old", storedProfile.profileImageFileId)

        // 2. Successful replace saves Firestore FIRST, then deletes OLD profile avatar
        events.clear()
        failFirestoreUpdate = false
        val replaceOk = repo.uploadProfileAvatarWithLoader {
            ItemImage(
                url = "https://ik.imagekit.io/c/profile_images/student_1/new_ok.jpg",
                storagePath = "/profile_images/student_1/new_ok.jpg",
                fileId = "ik_avatar_new_ok"
            )
        }.first { it !is Resource.Loading }
        assertTrue(replaceOk is Resource.Success)
        assertEquals("ik_avatar_new_ok", repo.currentUser.value?.profileImageFileId)
        assertEquals(
            listOf("firestore_save:ik_avatar_new_ok", "delete:ik_avatar_old:profile"),
            events
        )

        // 3. Remove avatar clears Firestore FIRST, then deletes active ImageKit profile avatar
        events.clear()
        val removeOk = repo.removeProfileAvatar().first { it !is Resource.Loading }
        assertTrue(removeOk is Resource.Success)
        assertNull(repo.currentUser.value?.profileImageUrl)
        assertNull(repo.currentUser.value?.profileImageFileId)
        assertEquals(
            listOf("firestore_save:null", "delete:ik_avatar_new_ok:profile"),
            events
        )
    }

    @Test
    fun testDeleteAccountSignsOutAfterWorkerCleanupAndBlocksAuthDeleteWhenIncomplete() = runBlocking {
        val events = mutableListOf<String>()
        var workerPassCount = 0

        val partialThenCompleteClient = object : CloudFunctionClient() {
            override suspend fun postMap(
                functionName: String,
                payload: Map<String, Any?>
            ): Map<String, Any?> {
                events.add("worker:$functionName")
                workerPassCount++
                return if (workerPassCount == 1) {
                    mapOf("deleted" to false, "hasMore" to true)
                } else {
                    mapOf("deleted" to true, "hasMore" to false)
                }
            }
        }

        val authSource = object : TestFirebaseAuthSource() {
            override suspend fun reauthenticate(password: String): String {
                events.add("reauth")
                return "user_resumable"
            }

            override suspend fun deleteAccountAfterReauthentication() {
                events.add("delete_auth")
            }

            override fun logout() {
                events.add("logout")
            }
        }

        val repository = AuthRepositoryImpl(
            firebaseAuthSource = authSource,
            onCascadingAccountDeletion = {
                deleteAccountViaWorker(partialThenCompleteClient, maxPasses = 5)
            }
        )

        val successResult = repository.deleteAccount("Secret123").first { it !is Resource.Loading }
        assertTrue(successResult is Resource.Success)
        assertNull(repository.currentUser.value)
        assertEquals(
            listOf(
                "reauth",
                "worker:api/account/delete",
                "worker:api/account/delete",
                "delete_auth",
                "logout"
            ),
            events
        )

        // Incomplete cleanup (stuck hasMore=true beyond maxPasses) must abort before auth delete & logout
        events.clear()
        val incompleteClient = object : CloudFunctionClient() {
            override suspend fun postMap(
                functionName: String,
                payload: Map<String, Any?>
            ): Map<String, Any?> {
                events.add("worker:$functionName")
                return mapOf("deleted" to false, "hasMore" to true)
            }
        }
        val incompleteRepo = AuthRepositoryImpl(
            firebaseAuthSource = authSource,
            onCascadingAccountDeletion = {
                deleteAccountViaWorker(incompleteClient, maxPasses = 2)
            }
        )
        val failResult = incompleteRepo.deleteAccount("Secret123").first { it !is Resource.Loading }
        assertTrue(failResult is Resource.Error)
        assertEquals(
            listOf("reauth", "worker:api/account/delete", "worker:api/account/delete"),
            events
        )
    }

    @Test
    fun testExecuteCascadingAccountDeletionEnforcesImageKitRetryOwnershipAndSequenceBeforeAuthDelete() = runBlocking {
        val events = mutableListOf<String>()
        var failProfileImageOnce = true
        var workerPass = 0
        var storedProfile = StudentUser(
            uid = "u_del",
            fullName = "Student Del",
            email = "del@lpu.in",
            profileImageUrl = "https://ik.imagekit.io/c/profile_images/u_del/avatar.jpg",
            profileImageFileId = "ik_profile_u_del",
            profileImagePath = "/profile_images/u_del/avatar.jpg"
        )

        val multiPassWorkerClient = object : CloudFunctionClient() {
            override suspend fun postMap(
                functionName: String,
                payload: Map<String, Any?>
            ): Map<String, Any?> {
                workerPass++
                events.add("worker:$functionName#$workerPass")
                return if (workerPass == 1) {
                    mapOf("deleted" to false, "hasMore" to true)
                } else {
                    mapOf("deleted" to true, "hasMore" to false)
                }
            }
        }

        val authSource = object : TestFirebaseAuthSource() {
            override suspend fun reauthenticate(password: String): String {
                events.add("reauth")
                return "u_del"
            }

            override suspend fun deleteAccountAfterReauthentication() {
                events.add("delete_auth")
            }

            override fun logout() {
                events.add("logout")
            }
        }

        val repo = AuthRepositoryImpl(
            firebaseAuthSource = authSource,
            onCascadingAccountDeletion = { uid ->
                executeCascadingAccountDeletion(
                    uid = uid,
                    fetchCurrentProfile = { storedProfile },
                    deleteProfileImage = { fileId ->
                        if (failProfileImageOnce) {
                            failProfileImageOnce = false
                            events.add("profile_delete_fail:$fileId")
                            throw java.io.IOException("ImageKit profile delete failed")
                        }
                        events.add("profile_delete_ok:$fileId")
                    },
                    deleteUserReportsAndImages = { ownerId ->
                        events.add("items_delete:$ownerId")
                    },
                    unregisterPushTokens = { userId ->
                        events.add("push_unregister:$userId")
                    },
                    clearLocalNotifications = {
                        events.add("notif_cache_clear")
                    },
                    deleteLegacyStorageUserImages = { userId ->
                        events.add("legacy_storage:$userId")
                    },
                    runWorkerAccountDeletion = {
                        deleteAccountViaWorker(multiPassWorkerClient, maxPasses = 5)
                    },
                    clearLocalCaches = {
                        events.add("local_caches_clear")
                    }
                )
            }
        )

        // 1. Profile ImageKit failure MUST abort before item deletion, Worker cleanup, or Auth deletion
        val failedAttempt = repo.deleteAccount("Password123").first { it !is Resource.Loading }
        assertTrue(failedAttempt is Resource.Error)
        assertEquals(listOf("reauth", "profile_delete_fail:ik_profile_u_del"), events)

        // 2. Retry succeeds in exact order: profile -> items -> push -> legacy storage -> Worker multi-pass -> caches -> Auth delete -> logout
        events.clear()
        val retryAttempt = repo.deleteAccount("Password123").first { it !is Resource.Loading }
        assertTrue(retryAttempt is Resource.Success)
        assertNull(repo.currentUser.value)
        assertEquals(
            listOf(
                "reauth",
                "profile_delete_ok:ik_profile_u_del",
                "items_delete:u_del",
                "push_unregister:u_del",
                "notif_cache_clear",
                "legacy_storage:u_del",
                "worker:api/account/delete#1",
                "worker:api/account/delete#2",
                "local_caches_clear",
                "delete_auth",
                "logout"
            ),
            events
        )

        // 3. Profile referencing another user's profile_images folder MUST never call deleteProfileImage
        events.clear()
        workerPass = 0
        storedProfile = storedProfile.copy(
            profileImageFileId = "ik_foreign_avatar",
            profileImagePath = "/profile_images/other_user/avatar.jpg"
        )
        val foreignGuardResult = repo.deleteAccount("Password123").first { it !is Resource.Loading }
        assertTrue(foreignGuardResult is Resource.Success)
        assertFalse(events.any { it.startsWith("profile_delete") })
    }

    open class TestFirebaseAuthSource : FirebaseAuthSource(null, null) {
        override suspend fun reauthenticate(password: String): String = "test_user_1"
        override suspend fun deleteAccountAfterReauthentication() {}
    }
}
