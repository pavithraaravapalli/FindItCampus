package com.lpu.finditcampus.presentation.claims

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lpu.finditcampus.core.common.Resource
import com.lpu.finditcampus.domain.repository.AuthRepository
import com.lpu.finditcampus.domain.repository.ChatRepository
import com.lpu.finditcampus.domain.repository.ClaimRepository
import com.lpu.finditcampus.domain.repository.ItemRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class ClaimDetailViewModel(
    private val claimId: String,
    private val authRepository: AuthRepository,
    private val claimRepository: ClaimRepository,
    private val itemRepository: ItemRepository,
    private val chatRepository: ChatRepository? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        ClaimDetailUiState(
            currentUserId = authRepository.currentUser.value?.uid.orEmpty()
        )
    )
    val uiState: StateFlow<ClaimDetailUiState> = _uiState.asStateFlow()

    private var timelineJob: Job? = null
    private var observedFoundItemId: String? = null

    init {
        observeClaim()
    }

    private fun observeClaim() {
        viewModelScope.launch {
            claimRepository.observeClaimById(claimId).collect { result ->
                when (result) {
                    is Resource.Loading -> {
                        _uiState.update { it.copy(isLoading = it.claim == null, errorMessage = null) }
                    }
                    is Resource.Success -> {
                        val claim = result.data
                        _uiState.update {
                            it.copy(
                                claim = claim,
                                currentUserId = authRepository.currentUser.value?.uid ?: it.currentUserId,
                                isLoading = false,
                                errorMessage = null
                            )
                        }
                        loadRelatedItemsAndTimeline(claim.foundItemId, claim.lostItemId)
                    }
                    is Resource.Error -> {
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                errorMessage = result.message
                            )
                        }
                    }
                }
            }
        }
    }

    private fun loadRelatedItemsAndTimeline(foundItemId: String, lostItemId: String?) {
        if (observedFoundItemId != foundItemId) {
            observedFoundItemId = foundItemId
            timelineJob?.cancel()
            timelineJob = viewModelScope.launch {
                claimRepository.observeRecoveryTimeline(foundItemId).collect { res ->
                    if (res is Resource.Success) {
                        _uiState.update { it.copy(timelineEvents = res.data) }
                    }
                }
            }
        }

        viewModelScope.launch {
            val found = (itemRepository.getItemById(foundItemId)
                .firstOrNull { it !is Resource.Loading } as? Resource.Success)?.data
            val lost = lostItemId?.let { id ->
                (itemRepository.getItemById(id)
                    .firstOrNull { it !is Resource.Loading } as? Resource.Success)?.data
            }
            _uiState.update { it.copy(foundItem = found, lostItem = lost) }
        }
    }

    fun onReviewNoteChange(note: String) {
        _uiState.update { it.copy(reviewNoteInput = note) }
    }

    fun onVerificationPromptChange(prompt: String) {
        _uiState.update { it.copy(verificationPromptInput = prompt) }
    }

    fun onFollowUpAnswerChange(answer: String) {
        _uiState.update { it.copy(followUpAnswerInput = answer, followUpAnswerError = null) }
    }

    fun submitFollowUpResponse() {
        val state = _uiState.value
        if (state.isActionInProgress) return
        val trimmed = state.followUpAnswerInput.trim()
        if (trimmed.length < 5 || trimmed.length > 1000) {
            _uiState.update {
                it.copy(followUpAnswerError = "Provide 5 to 1000 characters answering the finder's request.")
            }
            return
        }

        viewModelScope.launch {
            claimRepository.respondToClaimReview(
                claimId = claimId,
                privateAnswer = trimmed
            ).collect { res ->
                when (res) {
                    is Resource.Loading -> _uiState.update {
                        it.copy(isActionInProgress = true, errorMessage = null)
                    }
                    is Resource.Success -> _uiState.update {
                        it.copy(
                            isActionInProgress = false,
                            followUpAnswerInput = "",
                            followUpAnswerError = null,
                            actionMessage = "Updated verification details sent to the finder."
                        )
                    }
                    is Resource.Error -> _uiState.update {
                        it.copy(isActionInProgress = false, errorMessage = res.message)
                    }
                }
            }
        }
    }

    fun markUnderReview() = executeReview("UNDER_REVIEW", "Claim moved to Under Review.")

    fun approveClaim() = executeReview("APPROVED", "Claim approved! Arrange campus handover.")

    fun rejectClaim() = executeReview("REJECTED", "Claim rejected; report returned to active status.")

    private fun executeReview(action: String, successMsg: String) {
        val state = _uiState.value
        if (state.isActionInProgress) return
        viewModelScope.launch {
            claimRepository.reviewClaim(
                claimId = claimId,
                action = action,
                verificationPrompt = if (action == "UNDER_REVIEW") {
                    state.verificationPromptInput.takeIf { it.isNotBlank() }
                } else {
                    null
                },
                reviewNote = state.reviewNoteInput.takeIf { it.isNotBlank() }
            ).collect { res ->
                when (res) {
                    is Resource.Loading -> _uiState.update { it.copy(isActionInProgress = true, errorMessage = null) }
                    is Resource.Success -> _uiState.update {
                        it.copy(isActionInProgress = false, actionMessage = successMsg)
                    }
                    is Resource.Error -> _uiState.update {
                        it.copy(isActionInProgress = false, errorMessage = res.message)
                    }
                }
            }
        }
    }

    fun cancelClaim() {
        if (_uiState.value.isActionInProgress) return
        viewModelScope.launch {
            claimRepository.cancelClaim(claimId).collect { res ->
                when (res) {
                    is Resource.Loading -> _uiState.update { it.copy(isActionInProgress = true, errorMessage = null) }
                    is Resource.Success -> _uiState.update {
                        it.copy(isActionInProgress = false, actionMessage = "Claim cancelled.")
                    }
                    is Resource.Error -> _uiState.update {
                        it.copy(isActionInProgress = false, errorMessage = res.message)
                    }
                }
            }
        }
    }

    fun completeHandover() {
        if (_uiState.value.isActionInProgress) return
        viewModelScope.launch {
            claimRepository.completeHandover(claimId).collect { res ->
                when (res) {
                    is Resource.Loading -> _uiState.update { it.copy(isActionInProgress = true, errorMessage = null) }
                    is Resource.Success -> _uiState.update {
                        it.copy(
                            isActionInProgress = false,
                            actionMessage = "Handover completed and item marked recovered!"
                        )
                    }
                    is Resource.Error -> _uiState.update {
                        it.copy(isActionInProgress = false, errorMessage = res.message)
                    }
                }
            }
        }
    }

    fun dismissMessages() {
        _uiState.update { it.copy(actionMessage = null, errorMessage = null) }
    }

    fun openChat(onReady: (String) -> Unit) {
        val repo = chatRepository ?: return
        val claim = _uiState.value.claim ?: return
        viewModelScope.launch {
            repo.ensureConversation(
                foundItemId = claim.foundItemId,
                lostItemId = claim.lostItemId,
                matchId = claim.matchId,
                claimId = claim.claimId
            ).collect { res ->
                when (res) {
                    is Resource.Loading -> _uiState.update { it.copy(isActionInProgress = true, errorMessage = null) }
                    is Resource.Success -> {
                        _uiState.update { it.copy(isActionInProgress = false) }
                        onReady(res.data)
                    }
                    is Resource.Error -> _uiState.update {
                        it.copy(isActionInProgress = false, errorMessage = res.message)
                    }
                }
            }
        }
    }
}
