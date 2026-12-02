
package com.lpu.finditcampus.presentation.feed

import com.lpu.finditcampus.domain.model.CampusLocation
import com.lpu.finditcampus.domain.model.CampusLocations
import com.lpu.finditcampus.domain.model.Item
import com.lpu.finditcampus.domain.model.ItemCategory
import com.lpu.finditcampus.domain.model.ItemStatus
import com.lpu.finditcampus.domain.model.ItemType

data class FeedUiState(
    val searchQuery: String = "",
    val selectedTab: ItemType = ItemType.LOST,
    val selectedCategory: ItemCategory? = null,
    val selectedLocation: CampusLocation? = null,
    val selectedStatus: ItemStatus? = null,

    // Date filter
    val hasDateFilter: Boolean = false,
    val dateFilterLabel: String? = null,

    val availableLocations: List<CampusLocation> = CampusLocations.predefined,
    val items: List<Item> = emptyList(),
    val isLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val isLoadingMore: Boolean = false,
    val hasMoreItems: Boolean = false,
    val generalError: String? = null,
    val showFilterSheet: Boolean = false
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
