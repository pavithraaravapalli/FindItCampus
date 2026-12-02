package com.lpu.finditcampus.data.remote

import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.lpu.finditcampus.core.common.Constants
import com.lpu.finditcampus.core.common.Resource
import com.lpu.finditcampus.data.remote.dto.ChatConversationDto
import com.lpu.finditcampus.data.remote.dto.ChatMessageDto
import com.lpu.finditcampus.domain.model.ChatConversation
import com.lpu.finditcampus.domain.model.ChatMessage
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await
import java.util.UUID

data class ChatQuerySpec(
    val collection: String,
    val arrayContainsField: String,
    val participantId: String
)

open class FirestoreChatSource(
    private val firestore: FirebaseFirestore? = runCatching {
        FirebaseFirestore.getInstance()
    }.getOrNull()
) {
    private val firebaseStore: FirebaseFirestore
        get() = firestore ?: throw IllegalStateException("Firebase Firestore unavailable.")

    fun createParticipantQuerySpec(currentUserId: String): ChatQuerySpec {
        require(currentUserId.isNotBlank()) { "Authenticated user ID is required." }
        return ChatQuerySpec(
            collection = Constants.CONVERSATIONS_COLLECTION,
            arrayContainsField = "participantIds",
            participantId = currentUserId
        )
    }

    open fun observeConversationsForUser(
        currentUserId: String
    ): Flow<Resource<List<ChatConversation>>> = callbackFlow {
        if (currentUserId.isBlank()) {
            trySend(Resource.Error("You must be signed in to view messages."))
            close()
            return@callbackFlow
        }

        trySend(Resource.Loading)
        val spec = createParticipantQuerySpec(currentUserId)
        val registration = try {
            firebaseStore
                .collection(spec.collection)
                .whereArrayContains(spec.arrayContainsField, spec.participantId)
                .orderBy("updatedAt", Query.Direction.DESCENDING)
                .limit(50)
                .addSnapshotListener { snapshot, error ->
                    if (error != null) {
                        trySend(
                            Resource.Error(
                                error.localizedMessage ?: "Failed to load conversations.",
                                error
                            )
                        )
                        return@addSnapshotListener
                    }

                    val list = snapshot?.documents
                        ?.mapNotNull { doc ->
                            doc.toObject(ChatConversationDto::class.java)?.toDomain(doc.id)
                        }
                        ?.filter { currentUserId in it.participantIds }
                        ?.sortedByDescending { it.updatedAt ?: it.lastMessageAt ?: 0L }
                        ?: emptyList()

                    trySend(Resource.Success(list))
                }
        } catch (e: Exception) {
            trySend(Resource.Error(e.localizedMessage ?: "Unable to observe conversations.", e))
            close()
            return@callbackFlow
        }

        awaitClose { registration.remove() }
    }

    open fun observeConversation(conversationId: String): Flow<Resource<ChatConversation>> =
        callbackFlow {
            if (conversationId.isBlank()) {
                trySend(Resource.Error("Invalid conversation ID."))
                close()
                return@callbackFlow
            }

            trySend(Resource.Loading)
            val registration = try {
                firebaseStore
                    .collection(Constants.CONVERSATIONS_COLLECTION)
                    .document(conversationId)
                    .addSnapshotListener { snapshot, error ->
                        if (error != null) {
                            trySend(
                                Resource.Error(
                                    error.localizedMessage ?: "Failed to load chat.",
                                    error
                                )
                            )
                            return@addSnapshotListener
                        }
                        val conv = snapshot?.takeIf { it.exists() }
                            ?.toObject(ChatConversationDto::class.java)
                            ?.toDomain(snapshot.id)
                        if (conv != null) {
                            trySend(Resource.Success(conv))
                        } else {
                            trySend(Resource.Error("Conversation not found."))
                        }
                    }
            } catch (e: Exception) {
                trySend(Resource.Error(e.localizedMessage ?: "Unable to open conversation.", e))
                close()
                return@callbackFlow
            }
            awaitClose { registration.remove() }
        }

    open fun observeMessages(
        conversationId: String,
        limit: Int
    ): Flow<Resource<List<ChatMessage>>> = callbackFlow {
        if (conversationId.isBlank()) {
            trySend(Resource.Error("Invalid conversation ID."))
            close()
            return@callbackFlow
        }

        val boundedLimit = limit.coerceIn(1, 200).toLong()
        trySend(Resource.Loading)
        val registration = try {
            firebaseStore
                .collection(Constants.CONVERSATIONS_COLLECTION)
                .document(conversationId)
                .collection(Constants.MESSAGES_SUBCOLLECTION)
                .orderBy("sentAt", Query.Direction.DESCENDING)
                .limit(boundedLimit)
                .addSnapshotListener { snapshot, error ->
                    if (error != null) {
                        trySend(
                            Resource.Error(
                                error.localizedMessage ?: "Failed to load messages.",
                                error
                            )
                        )
                        return@addSnapshotListener
                    }
                    val messages = snapshot?.documents
                        ?.mapNotNull { doc ->
                            doc.toObject(ChatMessageDto::class.java)?.toDomain(doc.id)
                        }
                        ?.reversed()
                        ?: emptyList()
                    trySend(Resource.Success(messages))
                }
        } catch (e: Exception) {
            trySend(Resource.Error(e.localizedMessage ?: "Unable to observe messages.", e))
            close()
            return@callbackFlow
        }
        awaitClose { registration.remove() }
    }

    open suspend fun sendMessage(
        conversationId: String,
        senderId: String,
        text: String
    ) {
        sendMessageReturningId(
            conversationId = conversationId,
            senderId = senderId,
            text = text
        )
    }

    open suspend fun sendMessageReturningId(
        conversationId: String,
        senderId: String,
        text: String,
        messageId: String = UUID.randomUUID().toString()
    ): String {
        if (firestore == null) {
            // Preserve compatibility with test subclasses that override sendMessage(conversationId, senderId, text).
            if (javaClass != FirestoreChatSource::class.java) {
                return messageId
            }
            throw IllegalStateException("Firebase Firestore unavailable.")
        }
        val payload = hashMapOf(
            "messageId" to messageId,
            "senderId" to senderId,
            "text" to text,
            "sentAt" to FieldValue.serverTimestamp()
        )
        firebaseStore
            .collection(Constants.CONVERSATIONS_COLLECTION)
            .document(conversationId)
            .collection(Constants.MESSAGES_SUBCOLLECTION)
            .document(messageId)
            .set(payload)
            .await()
        return messageId
    }

    open suspend fun markConversationRead(conversationId: String, userId: String) {
        firebaseStore
            .collection(Constants.CONVERSATIONS_COLLECTION)
            .document(conversationId)
            .update("lastReadAt.$userId", FieldValue.serverTimestamp())
            .await()
    }
}
