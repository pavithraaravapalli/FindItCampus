package com.lpu.finditcampus.data.remote.dto

import com.google.firebase.Timestamp
import com.google.firebase.firestore.ServerTimestamp
import com.lpu.finditcampus.domain.model.AppNotification
import com.lpu.finditcampus.domain.model.ChatConversation
import com.lpu.finditcampus.domain.model.ChatMessage
import com.lpu.finditcampus.domain.model.NotificationPreferences
import com.lpu.finditcampus.domain.model.NotificationType
import java.util.Date

data class ChatConversationDto(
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
    @ServerTimestamp
    val lastMessageAt: Date? = null,
    @ServerTimestamp
    val updatedAt: Date? = null,
    val lastReadAt: Map<String, Any?> = emptyMap()
) {
    fun toDomain(documentId: String = ""): ChatConversation {
        val parsedReadMap = lastReadAt.mapNotNull { (uid, raw) ->
            val millis = when (raw) {
                is Timestamp -> raw.toDate().time
                is Date -> raw.time
                is Number -> raw.toLong()
                else -> null
            }
            if (uid.isNotBlank() && millis != null) uid to millis else null
        }.toMap()

        return ChatConversation(
            conversationId = documentId.ifBlank { conversationId },
            matchId = matchId?.takeIf { it.isNotBlank() },
            claimId = claimId?.takeIf { it.isNotBlank() },
            lostItemId = lostItemId?.takeIf { it.isNotBlank() },
            foundItemId = foundItemId.trim(),
            itemTitle = itemTitle.trim(),
            participantIds = participantIds.filter { it.isNotBlank() },
            blockedBy = blockedBy.filter { it.isNotBlank() },
            isReadOnly = isReadOnly,
            lastMessage = lastMessage.trim(),
            lastMessageSenderId = lastMessageSenderId.trim(),
            lastMessageAt = lastMessageAt?.time,
            updatedAt = updatedAt?.time,
            lastReadAtByUser = parsedReadMap
        )
    }
}

data class ChatMessageDto(
    val messageId: String = "",
    val senderId: String = "",
    val text: String = "",
    @ServerTimestamp
    val sentAt: Date? = null
) {
    fun toDomain(documentId: String = ""): ChatMessage {
        return ChatMessage(
            messageId = documentId.ifBlank { messageId },
            senderId = senderId.trim(),
            text = text.trim(),
            sentAt = sentAt?.time
        )
    }
}

data class AppNotificationDto(
    val notificationId: String = "",
    val userId: String = "",
    val type: String = NotificationType.UNKNOWN.name,
    val title: String = "",
    val body: String = "",
    val deepLinkRoute: String = "",
    val targetId: String = "",
    val read: Boolean = false,
    @ServerTimestamp
    val createdAt: Date? = null
) {
    fun toDomain(documentId: String = ""): AppNotification {
        return AppNotification(
            notificationId = documentId.ifBlank { notificationId },
            userId = userId.trim(),
            type = NotificationType.fromString(type),
            title = title.trim(),
            body = body.trim(),
            deepLinkRoute = deepLinkRoute.trim(),
            targetId = targetId.trim(),
            read = read,
            createdAt = createdAt?.time
        )
    }
}

data class NotificationPreferencesDto(
    val matchesEnabled: Boolean = true,
    val chatEnabled: Boolean = true,
    val claimsEnabled: Boolean = true,
    val statusEnabled: Boolean = true
) {
    fun toDomain(): NotificationPreferences = NotificationPreferences(
        matchesEnabled = matchesEnabled,
        chatEnabled = chatEnabled,
        claimsEnabled = claimsEnabled,
        statusEnabled = statusEnabled
    )
}
