package com.lpu.finditcampus.data.remote.dto

import com.google.firebase.firestore.ServerTimestamp
import com.lpu.finditcampus.domain.model.RecoveryEvent
import java.util.Date

data class RecoveryEventDto(
    val eventId: String = "",
    val itemId: String = "",
    val eventType: String = "",
    val title: String = "",
    val description: String = "",
    val actorRole: String = "SYSTEM",
    @ServerTimestamp
    val createdAt: Date? = null
) {
    fun toDomain(documentId: String = ""): RecoveryEvent {
        return RecoveryEvent(
            eventId = documentId.ifBlank { eventId },
            itemId = itemId.trim(),
            eventType = eventType.trim(),
            title = title.trim(),
            description = description.trim(),
            actorRole = actorRole.trim(),
            createdAt = createdAt?.time
        )
    }
}
