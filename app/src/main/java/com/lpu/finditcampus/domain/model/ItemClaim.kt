package com.lpu.finditcampus.domain.model

data class ItemClaim(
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
    val status: ClaimStatus = ClaimStatus.PENDING,
    val createdAt: Long? = null,
    val updatedAt: Long? = null
)
