package com.lpu.finditcampus.domain.repository

import com.lpu.finditcampus.core.common.Resource
import com.lpu.finditcampus.domain.model.AppNotification
import com.lpu.finditcampus.domain.model.ChatConversation
import com.lpu.finditcampus.domain.model.ChatMessage
import com.lpu.finditcampus.domain.model.NotificationPreferences
import kotlinx.coroutines.flow.Flow

interface ChatRepository {
    fun observeMyConversations(): Flow<Resource<List<ChatConversation>>>

    fun observeConversation(conversationId: String): Flow<Resource<ChatConversation>>

    fun observeMessages(conversationId: String, limit: Int): Flow<Resource<List<ChatMessage>>>

    fun ensureConversation(
        foundItemId: String,
        lostItemId: String? = null,
        matchId: String? = null,
        claimId: String? = null
    ): Flow<Resource<String>>

    fun sendMessage(conversationId: String, text: String): Flow<Resource<Unit>>

    fun markConversationRead(conversationId: String): Flow<Resource<Unit>>

    fun toggleBlock(conversationId: String, block: Boolean): Flow<Resource<Boolean>>
}

interface NotificationRepository {
    fun observeNotifications(): Flow<Resource<List<AppNotification>>>

    fun observePreferences(): Flow<Resource<NotificationPreferences>>

    fun updatePreferences(preferences: NotificationPreferences): Flow<Resource<Unit>>

    fun markAsRead(notificationId: String): Flow<Resource<Unit>>

    fun registerDeviceToken(token: String): Flow<Resource<Unit>>

    suspend fun unregisterDeviceToken(userId: String, token: String) {}
}
