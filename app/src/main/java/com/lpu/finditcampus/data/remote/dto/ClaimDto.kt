package com.lpu.finditcampus.data.remote.dto

import com.google.firebase.firestore.ServerTimestamp
import com.lpu.finditcampus.domain.model.ClaimStatus
import com.lpu.finditcampus.domain.model.ItemClaim
import java.util.Date

data class ClaimDto(
    val claimId: String = "",
    val matchId: String? = null,
    val lostItemId: String? = null,
    val foundItemId: String = "",
    val claimantId: String = "",
    val finderId: String = "",
    val participantIds: List<String> = emptyList(),
    val verificationPrompt: String = "",
    val privateAnswer: String = "",
    val reviewNote: String? = null,
    val status: String = ClaimStatus.PENDING.name,
    @ServerTimestamp
    val createdAt: Date? = null,
    @ServerTimestamp
    val updatedAt: Date? = null
) {
    fun toDomain(documentId: String = ""): ItemClaim {
        return ItemClaim(
            claimId = documentId.ifBlank { claimId },
            matchId = matchId?.takeIf { it.isNotBlank() },
            lostItemId = lostItemId?.takeIf { it.isNotBlank() },
            foundItemId = foundItemId.trim(),
            claimantId = claimantId.trim(),
            finderId = finderId.trim(),
            participantIds = participantIds.filter { it.isNotBlank() },
            verificationPrompt = verificationPrompt.trim(),
            privateAnswer = privateAnswer.trim(),
            reviewNote = reviewNote?.trim()?.takeIf { it.isNotBlank() },
            status = ClaimStatus.fromString(status),
            createdAt = createdAt?.time,
            updatedAt = updatedAt?.time
        )
    }
}
