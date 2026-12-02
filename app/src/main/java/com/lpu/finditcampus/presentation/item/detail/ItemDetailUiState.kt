package com.lpu.finditcampus.presentation.item.detail

import com.lpu.finditcampus.domain.model.Item
import com.lpu.finditcampus.domain.model.RecoveryEvent

data class ItemDetailUiState(
    val item: Item? = null,
    val isOwner: Boolean = false,
    val isLoading: Boolean = false,
    val isActionInProgress: Boolean = false,
    val isDeletedSuccessfully: Boolean = false,
    val timelineEvents: List<RecoveryEvent> = emptyList(),
    val isTimelineLoading: Boolean = false,
    val timelineError: String? = null,
    val showClaimDialog: Boolean = false,
    val claimAnswerInput: String = "",
    val claimAnswerError: String? = null,
    val isSubmittingClaim: Boolean = false,
    val submittedClaimId: String? = null,
    val linkedMatchId: String? = null,
    val linkedLostItemId: String? = null,
    val showReportAbuseDialog: Boolean = false,
    val isSubmittingAbuse: Boolean = false,
    val generalMessage: String? = null,
    val generalError: String? = null,
    val showDeleteConfirmDialog: Boolean = false
)
