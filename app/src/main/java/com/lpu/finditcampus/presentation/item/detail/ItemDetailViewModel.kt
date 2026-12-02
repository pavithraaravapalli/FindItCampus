package com.lpu.finditcampus.presentation.item.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lpu.finditcampus.core.common.Resource
import com.lpu.finditcampus.domain.model.AbuseReason
import com.lpu.finditcampus.domain.model.AbuseTargetType
import com.lpu.finditcampus.domain.model.ItemStatus
import com.lpu.finditcampus.domain.repository.AuthRepository
import com.lpu.finditcampus.domain.repository.ClaimRepository
import com.lpu.finditcampus.domain.repository.ItemRepository
import com.lpu.finditcampus.domain.repository.ModerationRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class ItemDetailViewModel(
    private val itemId: String,
    private val authRepository: AuthRepository,
    private val itemRepository: ItemRepository,
    private val claimRepository: ClaimRepository? = null,
    private val moderationRepository: ModerationRepository? = null,
    private val linkedMatchId: String? = null,
    private val linkedLostItemId: String? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        ItemDetailUiState(
            linkedMatchId = linkedMatchId?.takeIf { it.isNotBlank() },
            linkedLostItemId = linkedLostItemId?.takeIf { it.isNotBlank() }
        )
    )
    val uiState: StateFlow<ItemDetailUiState> = _uiState.asStateFlow()

    private var timelineJob: Job? = null

    init {
        loadItem()
        observeTimeline()
    }

    private fun observeTimeline() {
        val repo = claimRepository ?: return
        timelineJob?.cancel()
        timelineJob = viewModelScope.launch {
            repo.observeRecoveryTimeline(itemId).collect { result ->
                when (result) {
                    is Resource.Loading -> _uiState.update {
                        it.copy(isTimelineLoading = true, timelineError = null)
                    }
                    is Resource.Success -> _uiState.update {
                        it.copy(isTimelineLoading = false, timelineEvents = result.data)
                    }
                    is Resource.Error -> _uiState.update {
                        it.copy(isTimelineLoading = false, timelineError = result.message)
                    }
                }
            }
        }
    }

    fun loadItem() {
        viewModelScope.launch {
            itemRepository.getItemById(itemId).collect { result ->
                when (result) {
                    is Resource.Loading -> {
                        _uiState.update { it.copy(isLoading = true, generalError = null) }
                    }
                    is Resource.Success -> {
                        val item = result.data
                        val currentUid = authRepository.currentUser.value?.uid
                        val isOwner = currentUid != null && currentUid == item.ownerId
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                item = item,
                                isOwner = isOwner
                            )
                        }
                    }
                    is Resource.Error -> {
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                generalError = result.message
                            )
                        }
                    }
                }
            }
        }
    }

    fun markAsRecovered() {
        val currentStatus = _uiState.value.item?.status
        if (currentStatus == ItemStatus.CLAIM_PENDING) {
            _uiState.update {
                it.copy(
                    generalError = "Active claim in progress. Complete or reject the claim in Claim Details instead."
                )
            }
            return
        }
        viewModelScope.launch {
            itemRepository.markItemAsRecovered(itemId).collect { result ->
                when (result) {
                    is Resource.Loading -> {
                        _uiState.update { it.copy(isActionInProgress = true) }
                    }
                    is Resource.Success -> {
                        _uiState.update {
                            it.copy(
                                isActionInProgress = false,
                                generalMessage = "Item marked as recovered!"
                            )
                        }
                        loadItem()
                    }
                    is Resource.Error -> {
                        _uiState.update {
                            it.copy(
                                isActionInProgress = false,
                                generalError = result.message
                            )
                        }
                    }
                }
            }
        }
    }

    fun promptDelete() {
        _uiState.update { it.copy(showDeleteConfirmDialog = true) }
    }

    fun dismissDeleteDialog() {
        _uiState.update { it.copy(showDeleteConfirmDialog = false) }
    }

    fun confirmDelete() {
        viewModelScope.launch {
            itemRepository.deleteItem(itemId).collect { result ->
                when (result) {
                    is Resource.Loading -> {
                        _uiState.update { it.copy(isActionInProgress = true) }
                    }
                    is Resource.Success -> {
                        _uiState.update {
                            it.copy(
                                isActionInProgress = false,
                                showDeleteConfirmDialog = false,
                                isDeletedSuccessfully = true
                            )
                        }
                    }
                    is Resource.Error -> {
                        _uiState.update {
                            it.copy(
                                isActionInProgress = false,
                                generalError = result.message
                            )
                        }
                    }
                }
            }
        }
    }

    fun openClaimDialog() {
        _uiState.update {
            it.copy(showClaimDialog = true, claimAnswerInput = "", claimAnswerError = null)
        }
    }

    fun dismissClaimDialog() {
        _uiState.update { it.copy(showClaimDialog = false, claimAnswerError = null) }
    }

    fun onClaimAnswerChange(answer: String) {
        _uiState.update { it.copy(claimAnswerInput = answer, claimAnswerError = null) }
    }

    fun submitClaim() {
        val repo = claimRepository ?: return
        val state = _uiState.value
        if (state.isSubmittingClaim) return
        val trimmed = state.claimAnswerInput.trim()
        if (trimmed.length < 5) {
            _uiState.update {
                it.copy(claimAnswerError = "Provide at least 5 characters describing unique identifying details.")
            }
            return
        }

        viewModelScope.launch {
            repo.submitClaim(
                foundItemId = itemId,
                lostItemId = state.linkedLostItemId,
                matchId = state.linkedMatchId,
                verificationPrompt = "Describe unique marks, stickers, or identifying contents.",
                privateAnswer = trimmed
            ).collect { result ->
                when (result) {
                    is Resource.Loading -> _uiState.update {
                        it.copy(isSubmittingClaim = true, generalError = null)
                    }
                    is Resource.Success -> {
                        _uiState.update {
                            it.copy(
                                isSubmittingClaim = false,
                                showClaimDialog = false,
                                submittedClaimId = result.data.claimId,
                                generalMessage = "Claim submitted! Finder will verify your details."
                            )
                        }
                        loadItem()
                    }
                    is Resource.Error -> _uiState.update {
                        it.copy(
                            isSubmittingClaim = false,
                            claimAnswerError = result.message
                        )
                    }
                }
            }
        }
    }

    fun consumeSubmittedClaimId() {
        _uiState.update { it.copy(submittedClaimId = null) }
    }

    fun openReportAbuseDialog() {
        _uiState.update { it.copy(showReportAbuseDialog = true) }
    }

    fun dismissReportAbuseDialog() {
        _uiState.update { it.copy(showReportAbuseDialog = false) }
    }

    fun submitAbuseReport(reason: AbuseReason, details: String) {
        val repo = moderationRepository ?: return
        viewModelScope.launch {
            repo.submitAbuseReport(AbuseTargetType.ITEM, itemId, reason, details).collect { res ->
                when (res) {
                    is Resource.Loading -> _uiState.update { it.copy(isSubmittingAbuse = true, generalError = null) }
                    is Resource.Success -> _uiState.update {
                        it.copy(
                            isSubmittingAbuse = false,
                            showReportAbuseDialog = false,
                            generalMessage = "Report submitted for safety review."
                        )
                    }
                    is Resource.Error -> _uiState.update {
                        it.copy(isSubmittingAbuse = false, generalError = res.message)
                    }
                }
            }
        }
    }

    fun dismissMessages() {
        _uiState.update { it.copy(generalMessage = null, generalError = null) }
    }
}
