package com.lpu.finditcampus.presentation.feed

import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.lpu.finditcampus.core.components.LoadingIndicator
import com.lpu.finditcampus.domain.model.ItemType
import com.lpu.finditcampus.presentation.feed.components.FeedItemCard
import com.lpu.finditcampus.presentation.feed.components.FilterBottomSheet

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FeedScreen(
    viewModel: FeedViewModel,
    onNavigateToDetail: (String) -> Unit,
    onNavigateToCreate: () -> Unit,
    onNavigateToMyReports: () -> Unit,
    onNavigateToProfile: () -> Unit,
    modifier: Modifier = Modifier,
    onNavigateToMatches: () -> Unit = {},
    onNavigateToNotifications: () -> Unit = {},
    unreadNotificationsCount: Int = 0,
    showTopBarQuickNavIcons: Boolean = false
) {
    val uiState by viewModel.uiState.collectAsState()
    val selectedDatePresetDays by viewModel.selectedDatePresetDays.collectAsState()
    val hasDateFilter by viewModel.hasDateFilter.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(uiState.generalError) {
        uiState.generalError?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.dismissError()
        }
    }

    Scaffold(
        modifier = modifier,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "FindIt Campus",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Lovely Professional University",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    if (uiState.isRefreshing) {
                        CircularProgressIndicator(
                            modifier = Modifier
                                .padding(end = 12.dp)
                                .size(20.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        IconButton(onClick = { viewModel.refreshFeed() }) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "Refresh Feed"
                            )
                        }
                    }

                    IconButton(onClick = onNavigateToNotifications) {
                        if (unreadNotificationsCount > 0) {
                            BadgedBox(
                                badge = {
                                    Badge {
                                        Text(
                                            if (unreadNotificationsCount > 9) {
                                                "9+"
                                            } else {
                                                unreadNotificationsCount.toString()
                                            }
                                        )
                                    }
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Notifications,
                                    contentDescription = "Notifications"
                                )
                            }
                        } else {
                            Icon(
                                imageVector = Icons.Default.Notifications,
                                contentDescription = "Notifications"
                            )
                        }
                    }

                    if (showTopBarQuickNavIcons) {
                        IconButton(onClick = onNavigateToMatches) {
                            Icon(
                                imageVector = Icons.Default.AutoAwesome,
                                contentDescription = "AI Match Suggestions"
                            )
                        }

                        IconButton(onClick = onNavigateToMyReports) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.List,
                                contentDescription = "My Reports"
                            )
                        }

                        IconButton(onClick = onNavigateToProfile) {
                            Icon(
                                imageVector = Icons.Default.AccountCircle,
                                contentDescription = "Student Profile"
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = onNavigateToCreate,
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary
            ) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = "Report Item"
                )
            }
        }
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            // Search Bar & Filter trigger
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = uiState.searchQuery,
                    onValueChange = viewModel::onSearchQueryChange,
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("Search items, brand, details...") },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = "Search"
                        )
                    },
                    trailingIcon = {
                        if (uiState.searchQuery.isNotEmpty()) {
                            IconButton(onClick = { viewModel.onSearchQueryChange("") }) {
                                Icon(
                                    imageVector = Icons.Default.Clear,
                                    contentDescription = "Clear search"
                                )
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MaterialTheme.colorScheme.primary,
                        unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant
                    )
                )

                Spacer(modifier = Modifier.width(8.dp))

                IconButton(onClick = { viewModel.openFilterSheet() }) {
                    BadgedBox(
                        badge = {
                            if (uiState.activeFilterCount > 0) {
                                Badge {
                                    Text(uiState.activeFilterCount.toString())
                                }
                            }
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Default.FilterList,
                            contentDescription = "Filter Feed"
                        )
                    }
                }
            }

            // Lost / Found Tab Row
            TabRow(
                selectedTabIndex = if (uiState.selectedTab == ItemType.LOST) 0 else 1,
                containerColor = MaterialTheme.colorScheme.surface
            ) {
                Tab(
                    selected = uiState.selectedTab == ItemType.LOST,
                    onClick = { viewModel.onTabChange(ItemType.LOST) },
                    text = {
                        Text(
                            text = "Lost Items",
                            fontWeight = if (uiState.selectedTab == ItemType.LOST) FontWeight.Bold else FontWeight.Normal
                        )
                    }
                )
                Tab(
                    selected = uiState.selectedTab == ItemType.FOUND,
                    onClick = { viewModel.onTabChange(ItemType.FOUND) },
                    text = {
                        Text(
                            text = "Found Items",
                            fontWeight = if (uiState.selectedTab == ItemType.FOUND) FontWeight.Bold else FontWeight.Normal
                        )
                    }
                )
            }

            // Active Filters Chips (Removable directly from feed header)
            if (uiState.activeFilterCount > 0) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    uiState.selectedCategory?.let { category ->
                        InputChip(
                            selected = true,
                            onClick = { viewModel.onCategoryFilter(null) },
                            label = { Text("Category: ${category.displayName}") },
                            trailingIcon = {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Remove category filter",
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        )
                    }

                    uiState.selectedLocation?.let { location ->
                        InputChip(
                            selected = true,
                            onClick = { viewModel.onLocationFilter(null) },
                            label = { Text("Location: ${location.name}") },
                            trailingIcon = {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Remove location filter",
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        )
                    }

                    uiState.selectedStatus?.let { status ->
                        InputChip(
                            selected = true,
                            onClick = { viewModel.onStatusFilter(null) },
                            label = { Text("Status: ${status.name}") },
                            trailingIcon = {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Remove status filter",
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        )
                    }

                    TextButton(onClick = { viewModel.clearFilters() }) {
                        Text("Clear All", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }

            // Main Items Feed List
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .weight(1f)
            ) {
                if (uiState.isLoading && uiState.items.isEmpty()) {
                    LoadingIndicator()
                } else if (uiState.items.isEmpty()) {
                    EmptyFeedView(
                        isFiltered = uiState.searchQuery.isNotBlank() || uiState.activeFilterCount > 0,
                        itemType = uiState.selectedTab,
                        onClearFilters = {
                            viewModel.onSearchQueryChange("")
                            viewModel.clearFilters()
                        }
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(
                            items = uiState.items,
                            key = { it.itemId }
                        ) { item ->
                            FeedItemCard(
                                item = item,
                                onClick = { onNavigateToDetail(item.itemId) }
                            )
                        }
                        if (uiState.hasMoreItems) {
                            item(key = "load_more_footer") {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 8.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    if (uiState.isLoadingMore) {
                                        CircularProgressIndicator(modifier = Modifier.size(24.dp))
                                    } else {
                                        OutlinedButton(onClick = viewModel::loadMoreFeed) {
                                            Text("Load Older Reports")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Filter Modal Bottom Sheet
    if (uiState.showFilterSheet) {
        FilterBottomSheet(
            selectedCategory = uiState.selectedCategory,
            selectedLocation = uiState.selectedLocation,
            selectedStatus = uiState.selectedStatus,
            selectedDatePresetDays = selectedDatePresetDays,
            hasDateFilter = hasDateFilter,
            availableLocations = uiState.availableLocations,

            onCategorySelected = viewModel::onCategoryFilter,
            onLocationSelected = viewModel::onLocationFilter,
            onStatusSelected = viewModel::onStatusFilter,

            onDatePresetSelected = viewModel::onDatePresetSelected,
            onCustomDateRangeSelected = viewModel::onCustomDateRangeSelected,
            onClearDateFilter = viewModel::clearDateFilter,

            onClearFilters = viewModel::clearFilters,
            onDismiss = viewModel::dismissFilterSheet
        )
    }
}

@Composable
private fun EmptyFeedView(
    isFiltered: Boolean,
    itemType: ItemType,
    onClearFilters: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Card(
            shape = RoundedCornerShape(24.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
            ),
            modifier = Modifier.size(80.dp)
        ) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.SearchOff,
                    contentDescription = null,
                    modifier = Modifier.size(40.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                )
            }
        }

        Spacer(modifier = Modifier.height(18.dp))

        Text(
            text = if (isFiltered) "No matching items found" else "No ${itemType.name.lowercase()} items yet",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = if (isFiltered) {
                "Try adjusting your search terms or clearing some filters to see more results."
            } else {
                "Be the first to report a ${itemType.name.lowercase()} item on campus."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )

        if (isFiltered) {
            Spacer(modifier = Modifier.height(14.dp))
            TextButton(onClick = onClearFilters) {
                Text("Clear All Filters")
            }
        }
    }
}
