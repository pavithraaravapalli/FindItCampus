package com.lpu.finditcampus.presentation.feed

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lpu.finditcampus.core.common.Resource
import com.lpu.finditcampus.domain.model.CampusLocation
import com.lpu.finditcampus.domain.model.ItemCategory
import com.lpu.finditcampus.domain.model.ItemStatus
import com.lpu.finditcampus.domain.model.ItemType
import com.lpu.finditcampus.domain.repository.ItemRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Calendar

@OptIn(ExperimentalCoroutinesApi::class)
class FeedViewModel(
    private val itemRepository: ItemRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(FeedUiState())
    val uiState: StateFlow<FeedUiState> = _uiState.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    private val _selectedTab = MutableStateFlow(ItemType.LOST)
    private val _selectedCategory = MutableStateFlow<ItemCategory?>(null)
    private val _selectedLocation = MutableStateFlow<CampusLocation?>(null)
    private val _selectedStatus = MutableStateFlow<ItemStatus?>(null)
    private val _selectedDateRange = MutableStateFlow<DateRange?>(null)
    private val _selectedDatePresetDays = MutableStateFlow<Int?>(null)
    private val _hasDateFilter = MutableStateFlow(false)

    val selectedDatePresetDays: StateFlow<Int?> =
        _selectedDatePresetDays.asStateFlow()

    val hasDateFilter: StateFlow<Boolean> =
        _hasDateFilter.asStateFlow()

    private var oldestRemoteReportedDate: Long? = null
    private var liveSyncJob: Job? = null

    init {
        // Real-time Firestore feed sync + fallback initial sync into Room cache
        startLiveFeedSync()
        refreshFeed(isInitial = true)

        // Reactively query Room DB on any query or filter change
        viewModelScope.launch {
            combine(
                _searchQuery,
                _selectedTab,
                _selectedCategory,
                _selectedLocation,
                _selectedStatus
            ) { query, tab, category, location, status ->
                FilterParams(query, tab, category, location, status)
            }
                .combine(_selectedDateRange) { params, dateRange ->
                    params to dateRange
                }
                .flatMapLatest { (params, dateRange) ->
                    itemRepository.searchFeedItems(
                        query = params.query,
                        type = params.tab,
                        category = params.category,
                        locationId = params.location?.campusLocationId,
                        status = params.status,
                        startDateMillis = dateRange?.startDateMillis,
                        endDateExclusiveMillis = dateRange?.endDateExclusiveMillis
                    )
                }
                .collect { filteredList ->
                    _uiState.update {
                        it.copy(items = filteredList, isLoading = false)
                    }
                }
        }
    }

    fun onSearchQueryChange(query: String) {
        _searchQuery.value = query
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun onTabChange(tab: ItemType) {
        _selectedTab.value = tab
        _uiState.update { it.copy(selectedTab = tab) }
    }

    fun onCategoryFilter(category: ItemCategory?) {
        _selectedCategory.value = category
        _uiState.update { it.copy(selectedCategory = category) }
    }

    fun onLocationFilter(location: CampusLocation?) {
        _selectedLocation.value = location
        _uiState.update { it.copy(selectedLocation = location) }
    }

    fun onStatusFilter(status: ItemStatus?) {
        _selectedStatus.value = status
        _uiState.update { it.copy(selectedStatus = status) }
    }

    fun clearFilters() {
        _selectedCategory.value = null
        _selectedLocation.value = null
        _selectedStatus.value = null
        _selectedDateRange.value = null
        _selectedDatePresetDays.value = null
        _hasDateFilter.value = false
        _uiState.update {
            it.copy(
                selectedCategory = null,
                selectedLocation = null,
                selectedStatus = null,
                hasDateFilter = false,
                dateFilterLabel = null
            )
        }
    }

    fun openFilterSheet() {
        _uiState.update { it.copy(showFilterSheet = true) }
    }

    fun dismissFilterSheet() {
        _uiState.update { it.copy(showFilterSheet = false) }
    }

    fun refreshFeed(isInitial: Boolean = false) {
        viewModelScope.launch {
            if (!isInitial) {
                _uiState.update { it.copy(isRefreshing = true, generalError = null) }
            }
            itemRepository.getFeedItems(forceRefresh = true).collect { result ->
                if (result is Resource.Success) {
                    val fetched = result.data
                    oldestRemoteReportedDate = fetched.minOfOrNull { it.reportedDate }
                    _uiState.update {
                        it.copy(
                            hasMoreItems = fetched.size >= 30,
                            isLoading = false
                        )
                    }
                } else if (result is Resource.Error && !isInitial) {
                    _uiState.update { it.copy(generalError = result.message) }
                }
            }
            _uiState.update { it.copy(isRefreshing = false, isLoading = false) }
        }
    }

    private fun startLiveFeedSync() {
        liveSyncJob?.cancel()
        liveSyncJob = viewModelScope.launch {
            itemRepository.observeRemoteFeedSync(pageSize = 30).collect { res ->
                if (res is Resource.Success) {
                    val info = res.data
                    val cursor = info.oldestReportedDate
                    if (cursor != null) {
                        val currentOldest = oldestRemoteReportedDate
                        oldestRemoteReportedDate = if (currentOldest == null) {
                            cursor
                        } else {
                            minOf(currentOldest, cursor)
                        }
                    }
                    _uiState.update { it.copy(hasMoreItems = it.hasMoreItems || info.hasMore) }
                }
            }
        }
    }

    fun loadMoreFeed() {
        val state = _uiState.value
        val cursor = oldestRemoteReportedDate ?: state.items.minOfOrNull { it.reportedDate } ?: return
        if (state.isLoadingMore || !state.hasMoreItems) return
        viewModelScope.launch {
            itemRepository.loadMoreFeedItems(lastReportedDate = cursor, pageSize = 30).collect { res ->
                when (res) {
                    is Resource.Loading -> _uiState.update { it.copy(isLoadingMore = true) }
                    is Resource.Success -> {
                        val nextOldest = res.data.oldestReportedDate
                        if (nextOldest != null) {
                            oldestRemoteReportedDate = nextOldest
                        }
                        _uiState.update {
                            it.copy(
                                isLoadingMore = false,
                                hasMoreItems = res.data.hasMore
                            )
                        }
                    }
                    is Resource.Error -> _uiState.update {
                        it.copy(isLoadingMore = false, generalError = res.message)
                    }
                }
            }
        }
    }

    fun dismissError() {
        _uiState.update { it.copy(generalError = null) }
    }

    fun onDatePresetSelected(days: Int) {
        require(days > 0) { "Days must be greater than zero." }

        val calendar = Calendar.getInstance()

        // Beginning of today
        calendar.set(Calendar.HOUR_OF_DAY, 0)
        calendar.set(Calendar.MINUTE, 0)
        calendar.set(Calendar.SECOND, 0)
        calendar.set(Calendar.MILLISECOND, 0)

        val endDate = calendar.clone() as Calendar
        endDate.add(Calendar.DAY_OF_YEAR, 1)

        val startDate = calendar.clone() as Calendar
        startDate.add(Calendar.DAY_OF_YEAR, -(days - 1))

        _selectedDateRange.value = DateRange(
            startDateMillis = startDate.timeInMillis,
            endDateExclusiveMillis = endDate.timeInMillis
        )
        _selectedDatePresetDays.value = days
        _hasDateFilter.value = true

        _uiState.update {
            it.copy(
                hasDateFilter = true,
                dateFilterLabel = when (days) {
                    1 -> "Today"
                    7 -> "Last 7 Days"
                    30 -> "Last 30 Days"
                    else -> "Last $days Days"
                }
            )
        }
    }

    fun onCustomDateRangeSelected(
        startDateMillis: Long,
        endDateMillis: Long
    ) {
        require(startDateMillis <= endDateMillis) {
            "Start date cannot be after end date."
        }

        val startDate = Calendar.getInstance().apply {
            timeInMillis = startDateMillis
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }

        val endDate = Calendar.getInstance().apply {
            timeInMillis = endDateMillis
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            add(Calendar.DAY_OF_YEAR, 1)
        }

        _selectedDateRange.value = DateRange(
            startDateMillis = startDate.timeInMillis,
            endDateExclusiveMillis = endDate.timeInMillis
        )
        _selectedDatePresetDays.value = null
        _hasDateFilter.value = true

        val formatter = java.text.SimpleDateFormat(
            "dd MMM yyyy",
            java.util.Locale.getDefault()
        )

        val dateLabel = "${formatter.format(java.util.Date(startDate.timeInMillis))} - ${
            formatter.format(java.util.Date(endDate.timeInMillis - 1))
        }"

        _uiState.update {
            it.copy(
                hasDateFilter = true,
                dateFilterLabel = dateLabel
            )
        }
    }

    fun clearDateFilter() {
        _selectedDateRange.value = null
        _selectedDatePresetDays.value = null
        _hasDateFilter.value = false

        _uiState.update {
            it.copy(
                hasDateFilter = false,
                dateFilterLabel = null
            )
        }
    }

    private data class FilterParams(
        val query: String,
        val tab: ItemType,
        val category: ItemCategory?,
        val location: CampusLocation?,
        val status: ItemStatus?
    )

    private data class DateRange(
        val startDateMillis: Long,
        val endDateExclusiveMillis: Long
    )
}
