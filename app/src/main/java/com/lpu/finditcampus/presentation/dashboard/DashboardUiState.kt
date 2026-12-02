package com.lpu.finditcampus.presentation.dashboard

import com.lpu.finditcampus.domain.model.AppNotification
import com.lpu.finditcampus.domain.model.Item
import com.lpu.finditcampus.domain.model.ItemClaim
import com.lpu.finditcampus.domain.model.MatchSuggestion

data class DashboardUiState(
    val userName: String = "",
    val firstName: String = "",
    val myLostCount: Int = 0,
    val myFoundCount: Int = 0,
    val pendingClaimsCount: Int = 0,
    val successfulReunionsCount: Int = 0,
    val recentReports: List<Item> = emptyList(),
    val recentClaims: List<ItemClaim> = emptyList(),
    val matchHighlights: List<MatchSuggestion> = emptyList(),
    val recentNotifications: List<AppNotification> = emptyList(),
    val unreadNotificationsCount: Int = 0,
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    val errorMessage: String? = null
)
