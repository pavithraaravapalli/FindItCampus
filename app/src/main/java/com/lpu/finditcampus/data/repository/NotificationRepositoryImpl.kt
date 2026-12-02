package com.lpu.finditcampus.data.repository

import android.content.Context
import com.lpu.finditcampus.core.common.Resource
import com.lpu.finditcampus.data.remote.FirebaseAuthSource
import com.lpu.finditcampus.data.remote.FirestoreNotificationSource
import com.lpu.finditcampus.domain.model.AppNotification
import com.lpu.finditcampus.domain.model.NotificationPreferences
import com.lpu.finditcampus.domain.repository.NotificationRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

class NotificationRepositoryImpl(
    private val authSource: FirebaseAuthSource,
    private val notificationSource: FirestoreNotificationSource,
    context: Context? = null
) : NotificationRepository {

    private val prefs = context?.getSharedPreferences("findit_fcm_state", Context.MODE_PRIVATE)
    private var inMemoryLastToken: String? = null

    override fun observeNotifications(): Flow<Resource<List<AppNotification>>> {
        val uid = authSource.currentUserId
        if (uid.isNullOrBlank()) {
            return flow { emit(Resource.Error("You must be signed in to view notifications.")) }
        }
        return notificationSource.observeNotifications(uid)
    }

    override fun observePreferences(): Flow<Resource<NotificationPreferences>> {
        val uid = authSource.currentUserId
        if (uid.isNullOrBlank()) {
            return flow { emit(Resource.Error("You must be signed in to view preferences.")) }
        }
        return notificationSource.observePreferences(uid)
    }

    override fun updatePreferences(preferences: NotificationPreferences): Flow<Resource<Unit>> = flow {
        emit(Resource.Loading)
        try {
            val uid = authSource.currentUserId
                ?: throw IllegalStateException("You must be signed in.")
            notificationSource.updatePreferences(uid, preferences)
            emit(Resource.Success(Unit))
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            emit(Resource.Error(e.localizedMessage ?: "Failed to update notification settings.", e))
        }
    }

    override fun markAsRead(notificationId: String): Flow<Resource<Unit>> = flow {
        emit(Resource.Loading)
        try {
            val uid = authSource.currentUserId
                ?: throw IllegalStateException("You must be signed in.")
            notificationSource.markAsRead(uid, notificationId.trim())
            emit(Resource.Success(Unit))
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            emit(Resource.Error(e.localizedMessage ?: "Failed to mark notification read.", e))
        }
    }

    override fun registerDeviceToken(token: String): Flow<Resource<Unit>> = flow {
        emit(Resource.Loading)
        try {
            val uid = authSource.currentUserId
                ?: throw IllegalStateException("You must be signed in.")
            val trimmed = token.trim()
            if (trimmed.isEmpty()) {
                throw IllegalArgumentException("Device token cannot be blank.")
            }
            val previousToken = prefs?.getString(KEY_LAST_TOKEN, null) ?: inMemoryLastToken
            if (!previousToken.isNullOrBlank() && previousToken != trimmed) {
                runCatching { notificationSource.unregisterDeviceToken(uid, previousToken) }
            }
            notificationSource.registerDeviceToken(uid, trimmed)
            inMemoryLastToken = trimmed
            prefs?.edit()?.putString(KEY_LAST_TOKEN, trimmed)?.apply()
            emit(Resource.Success(Unit))
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            emit(Resource.Error(e.localizedMessage ?: "Failed to register notification token.", e))
        }
    }

    override suspend fun unregisterDeviceToken(userId: String, token: String) {
        val cleanUid = userId.trim()
        val cleanToken = token.trim()
        if (cleanUid.isEmpty() || cleanToken.isEmpty()) return
        runCatching {
            notificationSource.unregisterDeviceToken(cleanUid, cleanToken)
        }
        if ((prefs?.getString(KEY_LAST_TOKEN, null) ?: inMemoryLastToken) == cleanToken) {
            inMemoryLastToken = null
            prefs?.edit()?.remove(KEY_LAST_TOKEN)?.apply()
        }
    }

    private companion object {
        const val KEY_LAST_TOKEN = "last_registered_fcm_token"
    }
}
