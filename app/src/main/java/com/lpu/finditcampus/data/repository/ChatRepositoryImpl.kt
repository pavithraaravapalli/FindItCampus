package com.lpu.finditcampus.data.repository

import android.content.Context
import com.lpu.finditcampus.core.common.Constants
import com.lpu.finditcampus.core.common.Resource
import com.lpu.finditcampus.data.local.PendingSyncQueue
import com.lpu.finditcampus.data.local.PendingSyncStorage
import com.lpu.finditcampus.data.remote.CloudFunctionClient
import com.lpu.finditcampus.data.remote.FirebaseAuthSource
import com.lpu.finditcampus.data.remote.FirestoreChatSource
import com.lpu.finditcampus.domain.model.ChatConversation
import com.lpu.finditcampus.domain.model.ChatMessage
import com.lpu.finditcampus.domain.repository.ChatRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.util.UUID

class ChatRepositoryImpl(
    private val authSource: FirebaseAuthSource,
    private val chatSource: FirestoreChatSource,
    private val functionClient: CloudFunctionClient,
    context: Context? = null,
    pendingSyncStorage: PendingSyncStorage? = null
) : ChatRepository {

    private data class PendingMessageSync(
        val conversationId: String,
        val messageId: String
    ) {
        fun serialize(): String = "$conversationId|$messageId"

        companion object {
            fun deserialize(raw: String): PendingMessageSync? {
                val idx = raw.indexOf('|')
                if (idx <= 0 || idx >= raw.length - 1) return null
                return PendingMessageSync(raw.substring(0, idx), raw.substring(idx + 1))
            }
        }
    }

    private val pendingQueue = PendingSyncQueue.forContext(
        context = context,
        prefsName = "findit_pending_chat_syncs",
        key = "pending_message_syncs",
        overrideStorage = pendingSyncStorage
    )

    override fun observeMyConversations(): Flow<Resource<List<ChatConversation>>> {
        val uid = authSource.currentUserId
        if (uid.isNullOrBlank()) {
            return flow { emit(Resource.Error("You must be signed in to view messages.")) }
        }
        return chatSource.observeConversationsForUser(uid)
    }

    override fun observeConversation(conversationId: String): Flow<Resource<ChatConversation>> {
        if (authSource.currentUserId.isNullOrBlank()) {
            return flow { emit(Resource.Error("You must be signed in to view this chat.")) }
        }
        return chatSource.observeConversation(conversationId)
    }

    override fun observeMessages(
        conversationId: String,
        limit: Int
    ): Flow<Resource<List<ChatMessage>>> {
        if (authSource.currentUserId.isNullOrBlank()) {
            return flow { emit(Resource.Error("You must be signed in to read messages.")) }
        }
        return chatSource.observeMessages(conversationId, limit)
    }

    override fun ensureConversation(
        foundItemId: String,
        lostItemId: String?,
        matchId: String?,
        claimId: String?
    ): Flow<Resource<String>> = flow {
        emit(Resource.Loading)
        try {
            authSource.currentUserId
                ?: throw IllegalStateException("You must be signed in to start a chat.")

            val payload = buildMap<String, Any?> {
                put("foundItemId", foundItemId.trim())
                if (!lostItemId.isNullOrBlank()) put("lostItemId", lostItemId.trim())
                if (!matchId.isNullOrBlank()) put("matchId", matchId.trim())
                if (!claimId.isNullOrBlank()) put("claimId", claimId.trim())
            }

            val response = functionClient.postMap("api/conversations/ensure", payload)
            @Suppress("UNCHECKED_CAST")
            val convMap = response["conversation"] as? Map<String, Any?> ?: emptyMap()
            val conversationId = (convMap["conversationId"] as? String).orEmpty()
            if (conversationId.isBlank()) {
                throw IllegalStateException("Unable to open chat conversation.")
            }
            emit(Resource.Success(conversationId))
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            emit(Resource.Error(e.localizedMessage ?: "Failed to start chat.", e))
        }
    }

    override fun sendMessage(conversationId: String, text: String): Flow<Resource<Unit>> = flow {
        emit(Resource.Loading)
        try {
            val uid = authSource.currentUserId
                ?: throw IllegalStateException("You must be signed in to send messages.")
            val cleanConversationId = conversationId.trim()
            val trimmed = text.trim()
            if (trimmed.isEmpty()) {
                throw IllegalArgumentException("Message cannot be empty.")
            }
            if (trimmed.length > Constants.MAX_CHAT_MESSAGE_LENGTH) {
                throw IllegalArgumentException(
                    "Messages must be ${Constants.MAX_CHAT_MESSAGE_LENGTH} characters or less."
                )
            }
            val generatedId = UUID.randomUUID().toString()
            val messageId = if (chatSource.javaClass == FirestoreChatSource::class.java) {
                chatSource.sendMessageReturningId(cleanConversationId, uid, trimmed, generatedId)
            } else {
                // Keep test subclass overrides working while tracking a deterministic ID if needed.
                chatSource.sendMessage(cleanConversationId, uid, trimmed)
                generatedId
            }

            syncMessageWithRetry(cleanConversationId, messageId)
            flushPendingMessageSyncs(cleanConversationId, excludeMessageId = messageId)
            emit(Resource.Success(Unit))
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            emit(Resource.Error(e.localizedMessage ?: "Failed to send message.", e))
        }
    }

    override fun markConversationRead(conversationId: String): Flow<Resource<Unit>> = flow {
        emit(Resource.Loading)
        try {
            val uid = authSource.currentUserId
                ?: throw IllegalStateException("You must be signed in.")
            val cleanConversationId = conversationId.trim()
            chatSource.markConversationRead(cleanConversationId, uid)
            flushPendingMessageSyncs(cleanConversationId)
            emit(Resource.Success(Unit))
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            emit(Resource.Error(e.localizedMessage ?: "Failed to update read status.", e))
        }
    }

    override fun toggleBlock(conversationId: String, block: Boolean): Flow<Resource<Boolean>> = flow {
        emit(Resource.Loading)
        try {
            authSource.currentUserId
                ?: throw IllegalStateException("You must be signed in.")
            val response = functionClient.postMap(
                "api/conversations/block",
                mapOf(
                    "conversationId" to conversationId.trim(),
                    "block" to block
                )
            )
            val blocked = response["blocked"] as? Boolean ?: block
            emit(Resource.Success(blocked))
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            emit(Resource.Error(e.localizedMessage ?: "Failed to update block setting.", e))
        }
    }

    internal suspend fun retryPendingMessageSyncs(conversationId: String? = null): Int {
        return flushPendingMessageSyncs(conversationId?.trim())
    }

    internal fun pendingSyncCount(): Int = pendingQueue.size()

    internal fun clearPendingSyncs() {
        pendingQueue.clear()
    }

    private suspend fun syncMessageWithRetry(conversationId: String, messageId: String): Boolean {
        val syncEntry = PendingMessageSync(conversationId, messageId)
        for (attempt in 1..2) {
            try {
                val res = functionClient.postMap(
                    "api/conversations/message-sent",
                    mapOf(
                        "conversationId" to conversationId,
                        "messageId" to messageId
                    )
                )
                val retryNeeded = res["notificationRetryNeeded"] as? Boolean ?: false
                if (!retryNeeded) {
                    pendingQueue.remove(syncEntry.serialize())
                    return true
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
            }
        }
        pendingQueue.enqueue(syncEntry.serialize())
        return false
    }

    private suspend fun flushPendingMessageSyncs(
        conversationIdFilter: String?,
        excludeMessageId: String? = null
    ): Int {
        val toRetry = pendingQueue.snapshot()
            .mapNotNull { PendingMessageSync.deserialize(it) }
            .filter { entry ->
                (conversationIdFilter.isNullOrBlank() || entry.conversationId == conversationIdFilter) &&
                    entry.messageId != excludeMessageId
            }
        var succeeded = 0
        for (entry in toRetry) {
            val ok = try {
                val res = functionClient.postMap(
                    "api/conversations/message-sent",
                    mapOf(
                        "conversationId" to entry.conversationId,
                        "messageId" to entry.messageId
                    )
                )
                !(res["notificationRetryNeeded"] as? Boolean ?: false)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                false
            }
            if (ok) {
                pendingQueue.remove(entry.serialize())
                succeeded++
            }
        }
        return succeeded
    }
}
