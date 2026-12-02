package com.lpu.finditcampus.presentation.matches

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lpu.finditcampus.core.common.Resource
import com.lpu.finditcampus.domain.model.MatchSuggestion
import com.lpu.finditcampus.domain.repository.ChatRepository
import com.lpu.finditcampus.domain.repository.MatchRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class MatchesViewModel(
    private val matchRepository: MatchRepository,
    private val chatRepository: ChatRepository? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow(MatchesUiState(isLoading = true))
    val uiState: StateFlow<MatchesUiState> = _uiState.asStateFlow()

    private var observeJob: Job? = null

    init {
        observeMatches(isRefresh = false)
    }

    fun refresh() {
        viewModelScope.launch {
            _uiState.update { it.copy(isRefreshing = true, errorMessage = null) }
            var reconcileError: String? = null
            matchRepository.reconcileMatches().collect { res ->
                if (res is Resource.Error) {
                    reconcileError = res.message
                }
            }
            observeMatches(isRefresh = true, pendingError = reconcileError)
        }
    }

    fun dismissError() {
        _uiState.update { it.copy(errorMessage = null, actionMessage = null) }
    }

    fun dismissMatch(matchId: String) {
        if (_uiState.value.dismissingMatchId != null) return
        viewModelScope.launch {
            matchRepository.dismissMatch(matchId).collect { res ->
                when (res) {
                    is Resource.Loading -> _uiState.update {
                        it.copy(dismissingMatchId = matchId, errorMessage = null)
                    }
                    is Resource.Success -> _uiState.update { state ->
                        state.copy(
                            dismissingMatchId = null,
                            suggestions = state.suggestions.filterNot { it.match.matchId == matchId },
                            actionMessage = "Match suggestion dismissed."
                        )
                    }
                    is Resource.Error -> _uiState.update {
                        it.copy(dismissingMatchId = null, errorMessage = res.message)
                    }
                }
            }
        }
    }

    fun openChat(suggestion: MatchSuggestion, onReady: (String) -> Unit) {
        val repo = chatRepository ?: return
        if (_uiState.value.isOpeningChat) return
        viewModelScope.launch {
            _uiState.update { it.copy(isOpeningChat = true, errorMessage = null) }
            repo.ensureConversation(
                foundItemId = suggestion.match.foundItemId,
                lostItemId = suggestion.match.lostItemId,
                matchId = suggestion.match.matchId
            ).collect { res ->
                when (res) {
                    is Resource.Loading -> _uiState.update { it.copy(isOpeningChat = true) }
                    is Resource.Success -> {
                        _uiState.update { it.copy(isOpeningChat = false) }
                        onReady(res.data)
                    }
                    is Resource.Error -> _uiState.update {
                        it.copy(isOpeningChat = false, errorMessage = res.message)
                    }
                }
            }
        }
    }

    private fun observeMatches(isRefresh: Boolean, pendingError: String? = null) {
        observeJob?.cancel()
        var activePendingError = pendingError
        observeJob = viewModelScope.launch {
            if (isRefresh) {
                _uiState.update { it.copy(isRefreshing = true, errorMessage = activePendingError) }
            } else {
                _uiState.update { it.copy(isLoading = true, errorMessage = activePendingError) }
            }

            matchRepository.observeMatchSuggestions().collect { result ->
                when (result) {
                    is Resource.Loading -> {
                        _uiState.update { state ->
                            state.copy(
                                isLoading = !isRefresh && state.suggestions.isEmpty(),
                                isRefreshing = isRefresh,
                                errorMessage = activePendingError
                            )
                        }
                    }

                    is Resource.Success -> {
                        val surfacedError = activePendingError
                        activePendingError = null
                        _uiState.update {
                            MatchesUiState(
                                suggestions = result.data,
                                isLoading = false,
                                isRefreshing = false,
                                errorMessage = surfacedError
                            )
                        }
                    }

                    is Resource.Error -> {
                        _uiState.update { state ->
                            state.copy(
                                isLoading = false,
                                isRefreshing = false,
                                errorMessage = result.message
                            )
                        }
                    }
                }
            }
        }
    }
}
