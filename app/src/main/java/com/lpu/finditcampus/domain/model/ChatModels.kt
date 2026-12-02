package com.lpu.finditcampus.domain.model

data class ChatConversation(
    val conversationId: String = "",
    val matchId: String? = null,
    val claimId: String? = null,
    val lostItemId: String? = null,
    val foundItemId: String = "",
    val itemTitle: String = "",
    val participantIds: List<String> = emptyList(),
    val blockedBy: List<String> = emptyList(),
    val isReadOnly: Boolean = false,
    val lastMessage: String = "",
    val lastMessageSenderId: String = "",
    val lastMessageAt: Long? = null,
    val updatedAt: Long? = null,
    val lastReadAtByUser: Map<String, Long> = emptyMap()
) {
    fun hasUnreadFor(userId: String): Boolean {
        if (userId.isBlank() || lastMessageSenderId == userId || lastMessageAt == null) {
            return false
        }
        val readAt = lastReadAtByUser[userId] ?: 0L
        return lastMessageAt > readAt
    }

    fun isBlockedForAny(): Boolean = blockedBy.isNotEmpty()
    fun isBlockedByUser(userId: String): Boolean = userId in blockedBy
}

data class ChatMessage(
    val messageId: String = "",
    val senderId: String = "",
    val text: String = "",
    val sentAt: Long? = null
)
