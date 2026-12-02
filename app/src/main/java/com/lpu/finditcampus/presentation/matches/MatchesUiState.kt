package com.lpu.finditcampus.presentation.matches

import com.lpu.finditcampus.domain.model.MatchSuggestion

data class MatchesUiState(
    val suggestions: List<MatchSuggestion> = emptyList(),
    val isLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val isOpeningChat: Boolean = false,
    val dismissingMatchId: String? = null,
    val actionMessage: String? = null,
    val errorMessage: String? = null
)
