package com.lpu.finditcampus.data.remote

import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.lpu.finditcampus.core.common.Constants
import com.lpu.finditcampus.core.common.Resource
import com.lpu.finditcampus.data.remote.dto.AppNotificationDto
import com.lpu.finditcampus.data.remote.dto.NotificationPreferencesDto
import com.lpu.finditcampus.domain.model.AppNotification
import com.lpu.finditcampus.domain.model.NotificationPreferences
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await
import java.security.MessageDigest

open class FirestoreNotificationSource(
    private val firestore: FirebaseFirestore? = runCatching {
        FirebaseFirestore.getInstance()
    }.getOrNull()
) {
    private val firebaseStore: FirebaseFirestore
        get() = firestore ?: throw IllegalStateException("Firebase Firestore unavailable.")

    open fun observeNotifications(userId: String): Flow<Resource<List<AppNotification>>> =
        callbackFlow {
            if (userId.isBlank()) {
                trySend(Resource.Error("You must be signed in to view notifications."))
                close()
                return@callbackFlow
            }

            trySend(Resource.Loading)
            val registration = try {
                firebaseStore
                    .collection(Constants.USERS_COLLECTION)
                    .document(userId)
                    .collection(Constants.NOTIFICATIONS_SUBCOLLECTION)
                    .orderBy("createdAt", Query.Direction.DESCENDING)
                    .limit(50)
                    .addSnapshotListener { snapshot, error ->
                        if (error != null) {
                            trySend(
                                Resource.Error(
                                    error.localizedMessage ?: "Failed to load notifications.",
                                    error
                                )
                            )
                            return@addSnapshotListener
                        }
                        val items = snapshot?.documents
                            ?.mapNotNull { doc ->
                                doc.toObject(AppNotificationDto::class.java)?.toDomain(doc.id)
                            }
                            ?: emptyList()
                        trySend(Resource.Success(items))
                    }
            } catch (e: Exception) {
                trySend(Resource.Error(e.localizedMessage ?: "Unable to observe alerts.", e))
                close()
                return@callbackFlow
            }
            awaitClose { registration.remove() }
        }

    open fun observePreferences(userId: String): Flow<Resource<NotificationPreferences>> =
        callbackFlow {
            if (userId.isBlank()) {
                trySend(Resource.Error("You must be signed in."))
                close()
                return@callbackFlow
            }

            trySend(Resource.Loading)
            val registration = try {
                firebaseStore
                    .collection(Constants.USERS_COLLECTION)
                    .document(userId)
                    .collection(Constants.PREFERENCES_SUBCOLLECTION)
                    .document(Constants.NOTIFICATION_PREFS_DOC)
                    .addSnapshotListener { snapshot, error ->
                        if (error != null) {
                            trySend(
                                Resource.Error(
                                    error.localizedMessage ?: "Failed to load preferences.",
                                    error
                                )
                            )
                            return@addSnapshotListener
                        }
                        val prefs = snapshot?.takeIf { it.exists() }
                            ?.toObject(NotificationPreferencesDto::class.java)
                            ?.toDomain()
                            ?: NotificationPreferences()
                        trySend(Resource.Success(prefs))
                    }
            } catch (e: Exception) {
                trySend(Resource.Error(e.localizedMessage ?: "Unable to load preferences.", e))
                close()
                return@callbackFlow
            }
            awaitClose { registration.remove() }
        }

    open suspend fun updatePreferences(
        userId: String,
        preferences: NotificationPreferences
    ) {
        val payload = hashMapOf(
            "matchesEnabled" to preferences.matchesEnabled,
            "chatEnabled" to preferences.chatEnabled,
            "claimsEnabled" to preferences.claimsEnabled,
            "statusEnabled" to preferences.statusEnabled,
            "updatedAt" to FieldValue.serverTimestamp()
        )
        firebaseStore
            .collection(Constants.USERS_COLLECTION)
            .document(userId)
            .collection(Constants.PREFERENCES_SUBCOLLECTION)
            .document(Constants.NOTIFICATION_PREFS_DOC)
            .set(payload)
            .await()
    }

    open suspend fun markAsRead(userId: String, notificationId: String) {
        firebaseStore
            .collection(Constants.USERS_COLLECTION)
            .document(userId)
            .collection(Constants.NOTIFICATIONS_SUBCOLLECTION)
            .document(notificationId)
            .update(
                mapOf(
                    "read" to true,
                    "readAt" to FieldValue.serverTimestamp()
                )
            )
            .await()
    }

    open fun tokenDocumentId(token: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(token.trim().toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(32)
    }

    open suspend fun registerDeviceToken(userId: String, token: String) {
        val docId = tokenDocumentId(token)
        firebaseStore
            .collection(Constants.USERS_COLLECTION)
            .document(userId)
            .collection(Constants.FCM_TOKENS_SUBCOLLECTION)
            .document(docId)
            .set(
                mapOf(
                    "token" to token,
                    "platform" to "android",
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            )
            .await()
    }

    open suspend fun unregisterDeviceToken(userId: String, token: String) {
        val docId = tokenDocumentId(token)
        firebaseStore
            .collection(Constants.USERS_COLLECTION)
            .document(userId)
            .collection(Constants.FCM_TOKENS_SUBCOLLECTION)
            .document(docId)
            .delete()
            .await()
    }
}
