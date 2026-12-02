package com.lpu.finditcampus.domain.model

import kotlin.math.roundToInt

data class ItemMatch(
    val matchId: String = "",
    val lostItemId: String = "",
    val foundItemId: String = "",
    val participantIds: List<String> = emptyList(),
    val category: ItemCategory = ItemCategory.OTHER,
    val similarityScore: Double = 0.0,
    val status: MatchStatus = MatchStatus.SUGGESTED,
    val createdAt: Long? = null,
    val updatedAt: Long? = null
) {
    val similarityPercent: Int
        get() = (similarityScore.coerceIn(0.0, 1.0) * 100.0).roundToInt()
}

data class MatchSuggestion(
    val match: ItemMatch,
    val lostItem: Item? = null,
    val foundItem: Item? = null,
    val currentUserId: String = ""
) {
    val counterpartItem: Item?
        get() = when {
            lostItem != null && lostItem.ownerId != currentUserId -> lostItem
            foundItem != null && foundItem.ownerId != currentUserId -> foundItem
            else -> foundItem ?: lostItem
        }

    val ownItem: Item?
        get() = when {
            lostItem != null && lostItem.ownerId == currentUserId -> lostItem
            foundItem != null && foundItem.ownerId == currentUserId -> foundItem
            else -> null
        }

    val primaryTargetItemId: String
        get() = counterpartItem?.itemId
            ?.takeIf { it.isNotBlank() }
            ?: match.foundItemId.ifBlank { match.lostItemId }
}
