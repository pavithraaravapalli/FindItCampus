package com.lpu.finditcampus.data.remote.dto

import com.google.firebase.firestore.ServerTimestamp
import com.lpu.finditcampus.domain.model.ItemCategory
import com.lpu.finditcampus.domain.model.ItemMatch
import com.lpu.finditcampus.domain.model.MatchStatus
import java.util.Date

data class MatchDto(
    val lostItemId: String = "",
    val foundItemId: String = "",
    val participantIds: List<String> = emptyList(),
    val category: String = ItemCategory.OTHER.name,
    val similarityScore: Double = 0.0,
    val status: String = MatchStatus.SUGGESTED.name,
    @ServerTimestamp
    val createdAt: Date? = null,
    @ServerTimestamp
    val updatedAt: Date? = null
) {
    fun toDomain(documentId: String = ""): ItemMatch {
        val safeScore = if (similarityScore.isFinite()) {
            similarityScore.coerceIn(0.0, 1.0)
        } else {
            0.0
        }

        return ItemMatch(
            matchId = documentId,
            lostItemId = lostItemId.trim(),
            foundItemId = foundItemId.trim(),
            participantIds = participantIds.filter { it.isNotBlank() },
            category = ItemCategory.fromString(category),
            similarityScore = safeScore,
            status = MatchStatus.fromString(status),
            createdAt = createdAt?.time,
            updatedAt = updatedAt?.time
        )
    }
}
