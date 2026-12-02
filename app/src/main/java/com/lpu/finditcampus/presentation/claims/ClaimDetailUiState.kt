package com.lpu.finditcampus.presentation.claims

import com.lpu.finditcampus.domain.model.Item
import com.lpu.finditcampus.domain.model.ItemClaim
import com.lpu.finditcampus.domain.model.RecoveryEvent

data class ClaimDetailUiState(
    val claim: ItemClaim? = null,
    val foundItem: Item? = null,
    val lostItem: Item? = null,
    val timelineEvents: List<RecoveryEvent> = emptyList(),
    val currentUserId: String = "",
    val isLoading: Boolean = true,
    val isActionInProgress: Boolean = false,
    val reviewNoteInput: String = "",
    val verificationPromptInput: String = "",
    val followUpAnswerInput: String = "",
    val followUpAnswerError: String? = null,
    val actionMessage: String? = null,
    val errorMessage: String? = null
) {
    val isFinder: Boolean
        get() = claim != null && currentUserId.isNotBlank() && claim.finderId == currentUserId

    val isClaimant: Boolean
        get() = claim != null && currentUserId.isNotBlank() && claim.claimantId == currentUserId
}
