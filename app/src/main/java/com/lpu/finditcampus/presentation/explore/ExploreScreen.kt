package com.lpu.finditcampus.presentation.explore

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Support
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lpu.finditcampus.core.common.ReportedDateUtils
import com.lpu.finditcampus.core.common.Resource
import com.lpu.finditcampus.core.components.FindItTopBar
import com.lpu.finditcampus.core.components.LoadingIndicator
import com.lpu.finditcampus.core.theme.BrandNavy
import com.lpu.finditcampus.core.theme.BrandOrange
import com.lpu.finditcampus.core.theme.WarmWhite
import com.lpu.finditcampus.domain.model.CampusLocation
import com.lpu.finditcampus.domain.model.CampusLocations
import com.lpu.finditcampus.domain.model.Item
import com.lpu.finditcampus.domain.model.ItemCategory
import com.lpu.finditcampus.domain.model.ItemStatus
import com.lpu.finditcampus.domain.model.ItemType
import com.lpu.finditcampus.domain.repository.ItemRepository
import com.lpu.finditcampus.presentation.feed.components.FeedItemCard
import com.lpu.finditcampus.presentation.feed.components.FilterBottomSheet
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Calendar
import java.util.Locale

enum class ExploreSortOrder(val label: String) {
    NEWEST("Newest"),
    OLDEST("Oldest"),
    TITLE_AZ("Title A–Z")
}

private data class ExploreFilterParams(
    val query: String = "",
    val type: ItemType? = null,
    val category: ItemCategory? = null,
    val location: CampusLocation? = null,
    val status: ItemStatus? = null,
    val datePresetDays: Int? = null,
    val startDateMillis: Long? = null,
    val endDateExclusiveMillis: Long? = null,
    val dateFilterLabel: String? = null,
    val sortOrder: ExploreSortOrder = ExploreSortOrder.NEWEST
)

data class ExploreUiState(
    val searchQuery: String = "",
    val selectedTypeFilter: ItemType? = null,
    val selectedCategory: ItemCategory? = null,
    val selectedLocation: CampusLocation? = null,
    val selectedStatus: ItemStatus? = null,
    val selectedDatePresetDays: Int? = null,
    val hasDateFilter: Boolean = false,
    val dateFilterLabel: String? = null,
    val sortOrder: ExploreSortOrder = ExploreSortOrder.NEWEST,
    val availableLocations: List<CampusLocation> = CampusLocations.predefined,
    val items: List<Item> = emptyList(),
    val zoneCounts: Map<String, Int> = emptyMap(),
    val totalActiveBeforeZoneCount: Int = 0,
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    val isLoadingMore: Boolean = false,
    val hasMoreItems: Boolean = false,
    val showFilterSheet: Boolean = false,
    val errorMessage: String? = null
) {
    val activeFilterCount: Int
        get() {
            var count = 0
            if (selectedCategory != null) count++
            if (selectedLocation != null) count++
            if (selectedStatus != null) count++
            if (hasDateFilter) count++
            return count
        }
}

@OptIn(ExperimentalCoroutinesApi::class)
class ExploreViewModel(
    private val itemRepository: ItemRepository
) : ViewModel() {

    private val filterParams = MutableStateFlow(ExploreFilterParams())
    private val _uiState = MutableStateFlow(ExploreUiState())
    val uiState: StateFlow<ExploreUiState> = _uiState.asStateFlow()

    private var remoteSyncJob: Job? = null
    private var oldestRemoteCursor: Long? = null

    init {
        observeFilteredItems()
        observeZoneCounts()
        refresh()
    }

    private fun observeFilteredItems() {
        viewModelScope.launch {
            filterParams
                .flatMapLatest { params ->
                    itemRepository.searchFeedItems(
                        query = params.query,
                        type = params.type,
                        category = params.category,
                        locationId = params.location?.campusLocationId,
                        status = params.status,
                        startDateMillis = params.startDateMillis,
                        endDateExclusiveMillis = params.endDateExclusiveMillis
                    ).combine(MutableStateFlow(params)) { rawItems, currentParams ->
                        val visible = if (currentParams.status == null) {
                            rawItems.filter {
                                it.status == ItemStatus.ACTIVE || it.status == ItemStatus.CLAIM_PENDING
                            }
                        } else {
                            rawItems
                        }
                        sortItems(visible, currentParams.sortOrder)
                    }
                }
                .collect { sortedItems ->
                    _uiState.update { state ->
                        state.copy(
                            items = sortedItems,
                            isLoading = false
                        )
                    }
                }
        }
    }

    private fun observeZoneCounts() {
        viewModelScope.launch {
            filterParams
                .flatMapLatest { params ->
                    itemRepository.searchFeedItems(
                        query = params.query,
                        type = params.type,
                        category = params.category,
                        locationId = null,
                        status = params.status,
                        startDateMillis = params.startDateMillis,
                        endDateExclusiveMillis = params.endDateExclusiveMillis
                    ).combine(MutableStateFlow(params)) { rawItems, currentParams ->
                        if (currentParams.status == null) {
                            rawItems.filter {
                                it.status == ItemStatus.ACTIVE || it.status == ItemStatus.CLAIM_PENDING
                            }
                        } else {
                            rawItems
                        }
                    }
                }
                .collect { zoneEligible ->
                    _uiState.update { state ->
                        state.copy(
                            zoneCounts = zoneEligible.groupingBy { it.location.campusLocationId }.eachCount(),
                            totalActiveBeforeZoneCount = zoneEligible.size
                        )
                    }
                }
        }
    }

    fun refresh() {
        remoteSyncJob?.cancel()
        remoteSyncJob = viewModelScope.launch {
            _uiState.update { it.copy(isRefreshing = true, errorMessage = null) }
            // Force a fresh remote pull first so Room cache picks up latest reports & image URLs
            itemRepository.getFeedItems(forceRefresh = true).collect { feedRes ->
                when (feedRes) {
                    is Resource.Loading -> Unit
                    is Resource.Success -> {
                        oldestRemoteCursor = feedRes.data.minOfOrNull { it.reportedDate }
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                isRefreshing = false,
                                hasMoreItems = feedRes.data.size >= 30,
                                errorMessage = null
                            )
                        }
                    }
                    is Resource.Error -> {
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                isRefreshing = false,
                                errorMessage = feedRes.message
                            )
                        }
                    }
                }
            }

            itemRepository.observeRemoteFeedSync(pageSize = 30).collect { syncRes ->
                when (syncRes) {
                    is Resource.Loading -> Unit
                    is Resource.Success -> {
                        val cursor = syncRes.data.oldestReportedDate
                        if (cursor != null) {
                            oldestRemoteCursor = cursor
                        }
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                isRefreshing = false,
                                hasMoreItems = if (cursor != null) syncRes.data.hasMore else it.hasMoreItems,
                                errorMessage = null
                            )
                        }
                    }
                    is Resource.Error -> {
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                isRefreshing = false,
                                errorMessage = syncRes.message
                            )
                        }
                    }
                }
            }
        }
    }

    fun loadMore() {
        val cursor = oldestRemoteCursor ?: return
        val current = _uiState.value
        if (current.isLoadingMore || !current.hasMoreItems) return

        viewModelScope.launch {
            itemRepository.loadMoreFeedItems(lastReportedDate = cursor, pageSize = 30).collect { res ->
                when (res) {
                    is Resource.Loading -> _uiState.update { it.copy(isLoadingMore = true) }
                    is Resource.Success -> {
                        oldestRemoteCursor = res.data.oldestReportedDate ?: cursor
                        _uiState.update {
                            it.copy(
                                isLoadingMore = false,
                                hasMoreItems = res.data.hasMore
                            )
                        }
                    }
                    is Resource.Error -> {
                        _uiState.update {
                            it.copy(isLoadingMore = false, errorMessage = res.message)
                        }
                    }
                }
            }
        }
    }

    fun onSearchQueryChange(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
        filterParams.update { it.copy(query = query) }
    }

    fun onTypeFilterSelected(type: ItemType?) {
        _uiState.update { it.copy(selectedTypeFilter = type) }
        filterParams.update { it.copy(type = type) }
    }

    fun onCategorySelected(category: ItemCategory?) {
        _uiState.update { it.copy(selectedCategory = category) }
        filterParams.update { it.copy(category = category) }
    }

    fun onLocationSelected(location: CampusLocation?) {
        _uiState.update { it.copy(selectedLocation = location) }
        filterParams.update { it.copy(location = location) }
    }

    fun onZoneIdToggle(locationId: String?) {
        val match = locationId?.let { id ->
            _uiState.value.availableLocations.firstOrNull { it.campusLocationId == id }
        }
        val next = if (_uiState.value.selectedLocation?.campusLocationId == match?.campusLocationId) {
            null
        } else {
            match
        }
        onLocationSelected(next)
    }

    fun onStatusSelected(status: ItemStatus?) {
        _uiState.update { it.copy(selectedStatus = status) }
        filterParams.update { it.copy(status = status) }
    }

    fun onSortOrderSelected(order: ExploreSortOrder) {
        _uiState.update { it.copy(sortOrder = order) }
        filterParams.update { it.copy(sortOrder = order) }
    }

    fun onDatePresetSelected(days: Int) {
        val cal = Calendar.getInstance()
        cal.set(Calendar.HOUR_OF_DAY, 23)
        cal.set(Calendar.MINUTE, 59)
        cal.set(Calendar.SECOND, 59)
        cal.set(Calendar.MILLISECOND, 999)
        val endExclusive = cal.timeInMillis + 1L

        val startCal = Calendar.getInstance().apply {
            add(Calendar.DAY_OF_YEAR, -days + 1)
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val label = when (days) {
            1 -> "Today"
            7 -> "Last 7 days"
            30 -> "Last 30 days"
            else -> "Last $days days"
        }
        _uiState.update {
            it.copy(
                selectedDatePresetDays = days,
                hasDateFilter = true,
                dateFilterLabel = label
            )
        }
        filterParams.update {
            it.copy(
                datePresetDays = days,
                startDateMillis = startCal.timeInMillis,
                endDateExclusiveMillis = endExclusive,
                dateFilterLabel = label
            )
        }
    }

    fun onCustomDateRangeSelected(startUtcMillis: Long, endUtcMillis: Long) {
        val startLocal = startOfDayMillis(ReportedDateUtils.utcPickerMillisToLocalDayMillis(startUtcMillis))
        val endLocalExclusive = startOfDayMillis(ReportedDateUtils.utcPickerMillisToLocalDayMillis(endUtcMillis)) + 86_400_000L
        val label = "${ReportedDateUtils.formatReportedDate(startLocal, "dd MMM", Locale.getDefault())} – " +
            ReportedDateUtils.formatReportedDate(endLocalExclusive - 1L, "dd MMM", Locale.getDefault())

        _uiState.update {
            it.copy(
                selectedDatePresetDays = null,
                hasDateFilter = true,
                dateFilterLabel = label
            )
        }
        filterParams.update {
            it.copy(
                datePresetDays = null,
                startDateMillis = startLocal,
                endDateExclusiveMillis = endLocalExclusive,
                dateFilterLabel = label
            )
        }
    }

    fun clearDateFilter() {
        _uiState.update {
            it.copy(
                selectedDatePresetDays = null,
                hasDateFilter = false,
                dateFilterLabel = null
            )
        }
        filterParams.update {
            it.copy(
                datePresetDays = null,
                startDateMillis = null,
                endDateExclusiveMillis = null,
                dateFilterLabel = null
            )
        }
    }

    fun clearFilters() {
        _uiState.update {
            it.copy(
                selectedCategory = null,
                selectedLocation = null,
                selectedStatus = null,
                selectedDatePresetDays = null,
                hasDateFilter = false,
                dateFilterLabel = null
            )
        }
        filterParams.update {
            it.copy(
                category = null,
                location = null,
                status = null,
                datePresetDays = null,
                startDateMillis = null,
                endDateExclusiveMillis = null,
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

    private fun startOfDayMillis(millis: Long): Long {
        val cal = Calendar.getInstance().apply {
            timeInMillis = millis
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return cal.timeInMillis
    }

    private fun sortItems(items: List<Item>, order: ExploreSortOrder): List<Item> {
        return when (order) {
            ExploreSortOrder.NEWEST -> items.sortedByDescending { it.reportedDate }
            ExploreSortOrder.OLDEST -> items.sortedBy { it.reportedDate }
            ExploreSortOrder.TITLE_AZ -> items.sortedBy { it.title.lowercase(Locale.getDefault()) }
        }
    }
}

@Composable
fun ExploreScreen(
    exploreViewModel: ExploreViewModel,
    onNavigateToDetail: (String) -> Unit,
    onNavigateToHelpDesk: () -> Unit,
    onNavigateToCreate: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val uiState by exploreViewModel.uiState.collectAsStateWithLifecycle()

    if (uiState.showFilterSheet) {
        FilterBottomSheet(
            selectedCategory = uiState.selectedCategory,
            selectedLocation = uiState.selectedLocation,
            selectedStatus = uiState.selectedStatus,
            availableLocations = uiState.availableLocations,
            onCategorySelected = exploreViewModel::onCategorySelected,
            onLocationSelected = exploreViewModel::onLocationSelected,
            onStatusSelected = exploreViewModel::onStatusSelected,
            onClearFilters = exploreViewModel::clearFilters,
            onDismiss = exploreViewModel::dismissFilterSheet,
            selectedDatePresetDays = uiState.selectedDatePresetDays,
            hasDateFilter = uiState.hasDateFilter,
            onDatePresetSelected = exploreViewModel::onDatePresetSelected,
            onCustomDateRangeSelected = exploreViewModel::onCustomDateRangeSelected,
            onClearDateFilter = exploreViewModel::clearDateFilter
        )
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            FindItTopBar(
                title = "Explore Campus Reports",
                canNavigateBack = false,
                onNavigateBack = {},
                actions = {
                    IconButton(onClick = exploreViewModel::openFilterSheet) {
                        BadgedBox(
                            badge = {
                                if (uiState.activeFilterCount > 0) {
                                    Badge { Text(uiState.activeFilterCount.toString()) }
                                }
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Default.FilterList,
                                contentDescription = "Filter reports"
                            )
                        }
                    }
                    IconButton(onClick = exploreViewModel::refresh) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Refresh reports"
                        )
                    }
                }
            )
        },
        floatingActionButton = {
            if (onNavigateToCreate != null) {
                FloatingActionButton(
                    onClick = onNavigateToCreate,
                    containerColor = BrandOrange,
                    contentColor = WarmWhite
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = "Create report"
                    )
                }
            }
        },
        containerColor = MaterialTheme.colorScheme.background
    ) { paddingValues ->
        if (uiState.isLoading && uiState.items.isEmpty()) {
            LoadingIndicator(modifier = Modifier.padding(paddingValues))
            return@Scaffold
        }

        if (uiState.errorMessage != null && uiState.items.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = uiState.errorMessage ?: "Unable to load campus reports.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error
                )
                Spacer(modifier = Modifier.height(8.dp))
                TextButton(onClick = exploreViewModel::refresh) { Text("Retry") }
            }
            return@Scaffold
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "search_bar") {
                OutlinedTextField(
                    value = uiState.searchQuery,
                    onValueChange = exploreViewModel::onSearchQueryChange,
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("Search lost or found items, locations...") },
                    leadingIcon = {
                        Icon(imageVector = Icons.Default.Search, contentDescription = null)
                    },
                    trailingIcon = {
                        if (uiState.searchQuery.isNotBlank()) {
                            IconButton(onClick = { exploreViewModel.onSearchQueryChange("") }) {
                                Icon(imageVector = Icons.Default.Close, contentDescription = "Clear search")
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(14.dp)
                )
            }

            item(key = "type_and_sort_row") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        item(key = "type_all") {
                            FilterChip(
                                selected = uiState.selectedTypeFilter == null,
                                onClick = { exploreViewModel.onTypeFilterSelected(null) },
                                label = { Text("All") }
                            )
                        }
                        item(key = "type_lost") {
                            FilterChip(
                                selected = uiState.selectedTypeFilter == ItemType.LOST,
                                onClick = { exploreViewModel.onTypeFilterSelected(ItemType.LOST) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = BrandOrange,
                                    selectedLabelColor = WarmWhite
                                ),
                                label = { Text("Lost") }
                            )
                        }
                        item(key = "type_found") {
                            FilterChip(
                                selected = uiState.selectedTypeFilter == ItemType.FOUND,
                                onClick = { exploreViewModel.onTypeFilterSelected(ItemType.FOUND) },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = BrandNavy,
                                    selectedLabelColor = WarmWhite
                                ),
                                label = { Text("Found") }
                            )
                        }
                        items(ExploreSortOrder.entries, key = { it.name }) { order ->
                            FilterChip(
                                selected = uiState.sortOrder == order,
                                onClick = { exploreViewModel.onSortOrderSelected(order) },
                                label = { Text(order.label) }
                            )
                        }
                    }
                }
            }

            if (uiState.activeFilterCount > 0) {
                item(key = "active_filters_row") {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        uiState.selectedCategory?.let { cat ->
                            item(key = "filter_cat") {
                                FilterChip(
                                    selected = true,
                                    onClick = { exploreViewModel.onCategorySelected(null) },
                                    trailingIcon = {
                                        Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                                    },
                                    label = { Text(cat.displayName) }
                                )
                            }
                        }
                        uiState.selectedStatus?.let { status ->
                            item(key = "filter_status") {
                                FilterChip(
                                    selected = true,
                                    onClick = { exploreViewModel.onStatusSelected(null) },
                                    trailingIcon = {
                                        Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                                    },
                                    label = { Text(status.name) }
                                )
                            }
                        }
                        uiState.dateFilterLabel?.let { dateLabel ->
                            item(key = "filter_date") {
                                FilterChip(
                                    selected = true,
                                    onClick = exploreViewModel::clearDateFilter,
                                    trailingIcon = {
                                        Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                                    },
                                    label = { Text(dateLabel) }
                                )
                            }
                        }
                        item(key = "filter_clear_all") {
                            TextButton(onClick = exploreViewModel::clearFilters) {
                                Text("Clear All")
                            }
                        }
                    }
                }
            }

            item(key = "zone_chips") {
                Column {
                    Text(
                        text = "Filter by LPU Campus Zone",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(modifier = Modifier.height(6.dp))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        item(key = "zone_all") {
                            FilterChip(
                                selected = uiState.selectedLocation == null,
                                onClick = { exploreViewModel.onLocationSelected(null) },
                                label = { Text("All Zones (${uiState.totalActiveBeforeZoneCount})") }
                            )
                        }
                        items(CampusLocations.predefined, key = { it.campusLocationId }) { loc ->
                            val count = uiState.zoneCounts[loc.campusLocationId] ?: 0
                            FilterChip(
                                selected = uiState.selectedLocation?.campusLocationId == loc.campusLocationId,
                                onClick = { exploreViewModel.onZoneIdToggle(loc.campusLocationId) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.LocationOn,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                },
                                label = { Text("${loc.area} ($count)") }
                            )
                        }
                    }
                }
            }

            item(key = "helpdesk_banner") {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onNavigateToHelpDesk),
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
                    )
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Support,
                            contentDescription = null,
                            tint = BrandOrange
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Campus Lost & Found Help Desk",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "Safe campus meetup landmarks and handover checklist",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            if (uiState.items.isEmpty()) {
                item(key = "empty_zone") {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(
                                text = "No matching campus reports found.",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "Try adjusting your search keywords, campus zone, or filters.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (uiState.searchQuery.isNotBlank() || uiState.activeFilterCount > 0 || uiState.selectedTypeFilter != null) {
                                TextButton(onClick = {
                                    exploreViewModel.onSearchQueryChange("")
                                    exploreViewModel.onTypeFilterSelected(null)
                                    exploreViewModel.clearFilters()
                                }) {
                                    Text("Reset Filters")
                                }
                            }
                        }
                    }
                }
            } else {
                items(uiState.items, key = { it.itemId }) { item ->
                    FeedItemCard(
                        item = item,
                        onClick = { onNavigateToDetail(item.itemId) }
                    )
                }

                if (uiState.hasMoreItems) {
                    item(key = "load_more") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            OutlinedButton(
                                onClick = exploreViewModel::loadMore,
                                enabled = !uiState.isLoadingMore
                            ) {
                                if (uiState.isLoadingMore) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                }
                                Text(if (uiState.isLoadingMore) "Loading..." else "Load More Reports")
                            }
                        }
                    }
                }
            }
        }
    }
}
