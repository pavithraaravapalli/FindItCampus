package com.lpu.finditcampus

import android.app.Application
import android.util.Log
import com.google.firebase.FirebaseApp
import com.lpu.finditcampus.core.common.Constants
import com.lpu.finditcampus.core.config.FirebaseEnvironmentConfig
import com.lpu.finditcampus.data.local.FindItDatabase
import com.lpu.finditcampus.data.remote.CloudFunctionClient
import com.lpu.finditcampus.data.remote.FirebaseAuthSource
import com.lpu.finditcampus.data.remote.FirestoreChatSource
import com.lpu.finditcampus.data.remote.FirestoreClaimSource
import com.lpu.finditcampus.data.remote.FirestoreItemSource
import com.lpu.finditcampus.data.remote.FirestoreMatchSource
import com.lpu.finditcampus.data.remote.FirestoreModerationSource
import com.lpu.finditcampus.data.remote.FirestoreNotificationSource
import com.lpu.finditcampus.data.remote.FirebaseStorageSource
import com.lpu.finditcampus.data.remote.ImageKitWorkerClient
import com.lpu.finditcampus.data.repository.AuthRepositoryImpl
import com.lpu.finditcampus.data.repository.ChatRepositoryImpl
import com.lpu.finditcampus.data.repository.ClaimRepositoryImpl
import com.lpu.finditcampus.data.repository.HelpDeskRepositoryImpl
import com.lpu.finditcampus.data.repository.ItemRepositoryImpl
import com.lpu.finditcampus.data.repository.MatchRepositoryImpl
import com.lpu.finditcampus.data.repository.ModerationRepositoryImpl
import com.lpu.finditcampus.data.repository.NotificationRepositoryImpl
import com.lpu.finditcampus.data.repository.deleteAccountViaWorker
import com.lpu.finditcampus.data.repository.executeCascadingAccountDeletion
import com.lpu.finditcampus.domain.repository.AuthRepository
import com.lpu.finditcampus.domain.repository.ChatRepository
import com.lpu.finditcampus.domain.repository.ClaimRepository
import com.lpu.finditcampus.domain.repository.HelpDeskRepository
import com.lpu.finditcampus.domain.repository.ItemRepository
import com.lpu.finditcampus.domain.repository.MatchRepository
import com.lpu.finditcampus.domain.repository.ModerationRepository
import com.lpu.finditcampus.domain.repository.NotificationRepository
import com.google.firebase.messaging.FirebaseMessaging
import com.lpu.finditcampus.core.notifications.NotificationHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

class FindItApp : Application() {

    lateinit var authRepository: AuthRepository
        private set

    lateinit var itemRepository: ItemRepository
        private set

    lateinit var matchRepository: MatchRepository
        private set

    lateinit var claimRepository: ClaimRepository
        private set

    lateinit var chatRepository: ChatRepository
        private set

    lateinit var notificationRepository: NotificationRepository
        private set

    lateinit var moderationRepository: ModerationRepository
        private set

    lateinit var helpDeskRepository: HelpDeskRepository
        private set

    lateinit var database: FindItDatabase
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        NotificationHelper.ensureChannel(this)

        val useEmulator = FirebaseEnvironmentConfig.shouldUseEmulator(
            isDebug = BuildConfig.DEBUG,
            useEmulatorFlag = BuildConfig.USE_FIREBASE_EMULATOR
        )
        if (useEmulator) {
            val emulatorHost = FirebaseEnvironmentConfig.resolveEmulatorHost(
                BuildConfig.FIREBASE_EMULATOR_HOST
            )
            runCatching {
                com.google.firebase.auth.FirebaseAuth.getInstance()
                    .useEmulator(emulatorHost, Constants.EMULATOR_AUTH_PORT)
                com.google.firebase.firestore.FirebaseFirestore.getInstance()
                    .useEmulator(emulatorHost, Constants.EMULATOR_FIRESTORE_PORT)
                com.google.firebase.storage.FirebaseStorage.getInstance()
                    .useEmulator(emulatorHost, Constants.EMULATOR_STORAGE_PORT)
            }.onFailure { error ->
                Log.e("FindItApp", "Failed to configure Firebase emulators on host $emulatorHost", error)
            }
        } else {
            runCatching {
                FirebaseEnvironmentConfig.validateActiveFirebaseOptionsOrThrow(isEmulator = false)
            }.onFailure { error ->
                Log.e("FindItApp", "Invalid live Firebase configuration: ${error.message}")
            }
        }

        val firebaseAuthSource = FirebaseAuthSource()
        val firestoreItemSource = FirestoreItemSource()
        val firestoreMatchSource = FirestoreMatchSource()
        val firestoreClaimSource = FirestoreClaimSource()
        val firestoreChatSource = FirestoreChatSource()
        val firestoreNotificationSource = FirestoreNotificationSource()
        val firestoreModerationSource = FirestoreModerationSource()
        val cloudFunctionClient = CloudFunctionClient()
        val firebaseStorageSource = FirebaseStorageSource()
        val imageKitWorkerClient = ImageKitWorkerClient()

        database = FindItDatabase.getInstance(this)

        val itemRepo = ItemRepositoryImpl(
            context = this,
            authSource = firebaseAuthSource,
            firestoreSource = firestoreItemSource,
            storageSource = firebaseStorageSource,
            itemDao = database.itemDao(),
            imageKitClient = imageKitWorkerClient,
            functionClient = cloudFunctionClient
        )

        val notifRepo = NotificationRepositoryImpl(
            authSource = firebaseAuthSource,
            notificationSource = firestoreNotificationSource,
            context = this
        )
        notificationRepository = notifRepo

        authRepository = AuthRepositoryImpl(
            firebaseAuthSource = firebaseAuthSource,
            context = this,
            storageSource = firebaseStorageSource,
            imageKitClient = imageKitWorkerClient,
            onCascadingAccountDeletion = { uid ->
                executeCascadingAccountDeletion(
                    uid = uid,
                    fetchCurrentProfile = { firebaseAuthSource.fetchCurrentProfile() },
                    deleteProfileImage = { fileId ->
                        imageKitWorkerClient.deleteImage(
                            fileId = fileId,
                            purpose = Constants.WORKER_PURPOSE_PROFILE,
                            ignoreNotFound = true
                        )
                    },
                    deleteUserReportsAndImages = { ownerId ->
                        itemRepo.deleteUserReportsAndImages(ownerId)
                    },
                    unregisterPushTokens = { userId ->
                        runCatching {
                            val token = FirebaseMessaging.getInstance().token.await()
                            if (!token.isNullOrBlank()) {
                                notifRepo.unregisterDeviceToken(userId, token)
                            }
                            FirebaseMessaging.getInstance().deleteToken().await()
                        }
                    },
                    clearLocalNotifications = { NotificationHelper.clearDisplayedCache() },
                    deleteLegacyStorageUserImages = { userId ->
                        runCatching { firebaseStorageSource.deleteUserImages(userId) }
                    },
                    runWorkerAccountDeletion = { deleteAccountViaWorker(cloudFunctionClient) },
                    clearLocalCaches = {
                        database.itemDao().clearAll()
                        itemRepo.clearPendingMatchSyncs()
                        if (::chatRepository.isInitialized) {
                            (chatRepository as? ChatRepositoryImpl)?.clearPendingSyncs()
                        }
                    }
                )
            }
        )
        itemRepository = itemRepo
        matchRepository = MatchRepositoryImpl(
            authSource = firebaseAuthSource,
            matchSource = firestoreMatchSource,
            itemRepository = itemRepo,
            functionClient = cloudFunctionClient
        )
        claimRepository = ClaimRepositoryImpl(
            authSource = firebaseAuthSource,
            claimSource = firestoreClaimSource,
            functionClient = cloudFunctionClient
        )
        val chatRepo = ChatRepositoryImpl(
            authSource = firebaseAuthSource,
            chatSource = firestoreChatSource,
            functionClient = cloudFunctionClient,
            context = this
        )
        chatRepository = chatRepo
        moderationRepository = ModerationRepositoryImpl(
            authSource = firebaseAuthSource,
            moderationSource = firestoreModerationSource,
            functionClient = cloudFunctionClient
        )
        helpDeskRepository = HelpDeskRepositoryImpl(firestoreModerationSource)

        CoroutineScope(Dispatchers.IO).launch {
            if (!firebaseAuthSource.currentUserId.isNullOrBlank()) {
                runCatching { chatRepo.retryPendingMessageSyncs() }
                runCatching { itemRepo.reconcilePendingMatchSyncs() }
            }
            runCatching {
                val allItems = database.itemDao().getAllItems().firstOrNull() ?: emptyList()
                for (item in allItems) {
                    if (item.title.contains("Dell", ignoreCase = true) ||
                        item.title.contains("Keys", ignoreCase = true) ||
                        item.title.contains("Smart Watch", ignoreCase = true) ||
                        item.title.contains("Wireless Earbuds", ignoreCase = true) ||
                        item.title.contains("HP Pavilion", ignoreCase = true)) {
                        database.itemDao().deleteItemById(item.itemId)
                    }
                }
            }
        }
    }

    companion object {
        lateinit var instance: FindItApp
            private set
    }
}
