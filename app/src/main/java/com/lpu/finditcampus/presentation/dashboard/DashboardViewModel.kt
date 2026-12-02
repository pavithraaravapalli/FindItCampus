package com.lpu.finditcampus.presentation.dashboard

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lpu.finditcampus.core.common.Resource
import com.lpu.finditcampus.domain.model.ClaimStatus
import com.lpu.finditcampus.domain.model.Item
import com.lpu.finditcampus.domain.model.ItemClaim
import com.lpu.finditcampus.domain.model.ItemStatus
import com.lpu.finditcampus.domain.model.ItemType
import com.lpu.finditcampus.domain.repository.AuthRepository
import com.lpu.finditcampus.domain.repository.ClaimRepository
import com.lpu.finditcampus.domain.repository.ItemRepository
import com.lpu.finditcampus.domain.repository.MatchRepository
import com.lpu.finditcampus.domain.repository.NotificationRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class DashboardViewModel(
    private val authRepository: AuthRepository,
    private val itemRepository: ItemRepository,
    private val claimRepository: ClaimRepository,
    private val matchRepository: MatchRepository,
    private val notificationRepository: NotificationRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(DashboardUiState())
    val uiState: StateFlow<DashboardUiState> = _uiState.asStateFlow()

    private var userJob: Job? = null
    private var reportsJob: Job? = null
    private var claimsJob: Job? = null
    private var matchesJob: Job? = null
    private var notificationsJob: Job? = null

    private var latestReports: List<Item> = emptyList()
    private var latestClaims: List<ItemClaim> = emptyList()
    private var observedUid: String? = null

    init {
        observeAuthUser()
    }

    fun refresh() {
        val uid = authRepository.currentUser.value?.uid.orEmpty()
        if (uid.isBlank()) return
        _uiState.update { it.copy(isRefreshing = true, errorMessage = null) }
        startUserStreams(uid)
    }

    private fun observeAuthUser() {
        userJob?.cancel()
        userJob = viewModelScope.launch {
            authRepository.currentUser.collect { user ->
                val fullName = user?.fullName.orEmpty().trim()
                val firstName = fullName.split(Regex("\\s+")).firstOrNull().orEmpty()
                _uiState.update {
                    it.copy(
                        userName = fullName,
                        firstName = firstName
                    )
                }

                val uid = user?.uid.orEmpty()
                if (uid.isBlank()) {
                    observedUid = null
                    reportsJob?.cancel()
                    claimsJob?.cancel()
                    matchesJob?.cancel()
                    notificationsJob?.cancel()
                    latestReports = emptyList()
                    latestClaims = emptyList()
                    _uiState.update {
                        it.copy(
                            myLostCount = 0,
                            myFoundCount = 0,
                            pendingClaimsCount = 0,
                            successfulReunionsCount = 0,
                            recentReports = emptyList(),
                            recentClaims = emptyList(),
                            matchHighlights = emptyList(),
                            recentNotifications = emptyList(),
                            unreadNotificationsCount = 0,
                            isLoading = false,
                            isRefreshing = false
                        )
                    }
                } else if (uid != observedUid) {
                    observedUid = uid
                    startUserStreams(uid)
                }
            }
        }
    }

    private fun startUserStreams(uid: String) {
        reportsJob?.cancel()
        reportsJob = viewModelScope.launch {
            itemRepository.getMyReports(uid).collect { res ->
                when (res) {
                    is Resource.Loading -> _uiState.update {
                        it.copy(isLoading = latestReports.isEmpty() && latestClaims.isEmpty(), errorMessage = null)
                    }
                    is Resource.Success -> {
                        latestReports = res.data
                        publishMetrics(isRefreshing = false)
                    }
                    is Resource.Error -> _uiState.update {
                        it.copy(isLoading = false, isRefreshing = false, errorMessage = res.message)
                    }
                }
            }
        }

        claimsJob?.cancel()
        claimsJob = viewModelScope.launch {
            claimRepository.observeMyClaims().collect { res ->
                when (res) {
                    is Resource.Loading -> Unit
                    is Resource.Success -> {
                        latestClaims = res.data
                        publishMetrics(isRefreshing = false)
                    }
                    is Resource.Error -> _uiState.update {
                        it.copy(isLoading = false, isRefreshing = false, errorMessage = res.message)
                    }
                }
            }
        }

        matchesJob?.cancel()
        matchesJob = viewModelScope.launch {
            matchRepository.observeMatchSuggestions().collect { res ->
                when (res) {
                    is Resource.Loading -> Unit
                    is Resource.Success -> _uiState.update {
                        it.copy(
                            matchHighlights = res.data.take(3),
                            isRefreshing = false
                        )
                    }
                    is Resource.Error -> _uiState.update {
                        it.copy(isRefreshing = false)
                    }
                }
            }
        }

        notificationsJob?.cancel()
        notificationsJob = viewModelScope.launch {
            notificationRepository.observeNotifications().collect { res ->
                when (res) {
                    is Resource.Loading -> Unit
                    is Resource.Success -> {
                        val sorted = res.data.sortedByDescending { it.createdAt ?: 0L }
                        _uiState.update {
                            it.copy(
                                recentNotifications = sorted.take(3),
                                unreadNotificationsCount = sorted.count { n -> !n.read },
                                isRefreshing = false
                            )
                        }
                    }
                    is Resource.Error -> _uiState.update {
                        it.copy(isRefreshing = false)
                    }
                }
            }
        }
    }

    private fun publishMetrics(isRefreshing: Boolean) {
        val myLostCount = latestReports.count { it.type == ItemType.LOST }
        val myFoundCount = latestReports.count { it.type == ItemType.FOUND }
        val pendingClaimsCount = latestClaims.count { it.status.isActive }

        val recoveredOwnedIds = latestReports
            .filter { it.status == ItemStatus.RECOVERED }
            .map { it.itemId }
            .toSet()

        val extraClaimReunions = latestClaims.count { claim ->
            claim.status == ClaimStatus.COMPLETED &&
                claim.foundItemId !in recoveredOwnedIds &&
                (claim.lostItemId == null || claim.lostItemId !in recoveredOwnedIds)
        }

        val recentReports = latestReports
            .sortedByDescending { maxOf(it.reportedDate, it.updatedAt ?: 0L) }
            .take(3)

        val recentClaims = latestClaims
            .sortedByDescending { it.updatedAt ?: it.createdAt ?: 0L }
            .take(3)

        _uiState.update {
            it.copy(
                myLostCount = myLostCount,
                myFoundCount = myFoundCount,
                pendingClaimsCount = pendingClaimsCount,
                successfulReunionsCount = recoveredOwnedIds.size + extraClaimReunions,
                recentReports = recentReports,
                recentClaims = recentClaims,
                isLoading = false,
                isRefreshing = isRefreshing
            )
        }
    }

    fun dismissError() {
        _uiState.update { it.copy(errorMessage = null) }
    }
}
