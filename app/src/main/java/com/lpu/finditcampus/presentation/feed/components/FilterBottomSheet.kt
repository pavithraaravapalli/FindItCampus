package com.lpu.finditcampus.presentation.feed.components

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lpu.finditcampus.core.components.FindItButton
import com.lpu.finditcampus.domain.model.CampusLocation
import com.lpu.finditcampus.domain.model.ItemCategory
import com.lpu.finditcampus.domain.model.ItemStatus

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FilterBottomSheet(
    selectedCategory: ItemCategory?,
    selectedLocation: CampusLocation?,
    selectedStatus: ItemStatus?,
    availableLocations: List<CampusLocation>,
    onCategorySelected: (ItemCategory?) -> Unit,
    onLocationSelected: (CampusLocation?) -> Unit,
    onStatusSelected: (ItemStatus?) -> Unit,
    onClearFilters: () -> Unit,
    onDismiss: () -> Unit,
    selectedDatePresetDays: Int?,
    hasDateFilter: Boolean,
    onDatePresetSelected: (Int) -> Unit,
    onCustomDateRangeSelected: (Long, Long) -> Unit,
    onClearDateFilter: () -> Unit,
    modifier: Modifier = Modifier
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var showDateRangePicker by remember { mutableStateOf(false) }
    val dateRangePickerState = rememberDateRangePickerState()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp)
                .verticalScroll(rememberScrollState())
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Filter Feed",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )

                TextButton(onClick = onClearFilters) {
                    Text("Reset All")
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // Category Filter Section
            Text(
                text = "Category",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = selectedCategory == null,
                    onClick = { onCategorySelected(null) },
                    label = { Text("All") },
                    colors = FilterChipDefaults.filterChipColors()
                )
                ItemCategory.entries.forEach { category ->
                    FilterChip(
                        selected = selectedCategory == category,
                        onClick = {
                            onCategorySelected(if (selectedCategory == category) null else category)
                        },
                        label = { Text(category.displayName) }
                    )
                }
            }

            Spacer(modifier = Modifier.height(20.dp))
            // Date Filter Section
            Text(
                text = "Reported Date",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = !hasDateFilter,
                    onClick = onClearDateFilter,
                    label = { Text("All Dates") }
                )

                FilterChip(
                    selected = selectedDatePresetDays == 1,
                    onClick = { onDatePresetSelected(1) },
                    label = { Text("Today") }
                )

                FilterChip(
                    selected = selectedDatePresetDays == 7,
                    onClick = { onDatePresetSelected(7) },
                    label = { Text("Last 7 Days") }
                )

                FilterChip(
                    selected = selectedDatePresetDays == 30,
                    onClick = { onDatePresetSelected(30) },
                    label = { Text("Last 30 Days") }
                )

                FilterChip(
                    selected = hasDateFilter && selectedDatePresetDays == null,
                    onClick = { showDateRangePicker = true },
                    label = { Text("Custom Range") }
                )
            }

            Spacer(modifier = Modifier.height(20.dp))

            // Campus Location Section
            Text(
                text = "Campus Location",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = selectedLocation == null,
                    onClick = { onLocationSelected(null) },
                    label = { Text("All Campus") }
                )
                availableLocations.forEach { loc ->
                    FilterChip(
                        selected = selectedLocation?.campusLocationId == loc.campusLocationId,
                        onClick = {
                            onLocationSelected(
                                if (selectedLocation?.campusLocationId == loc.campusLocationId) null else loc
                            )
                        },
                        label = { Text(loc.name) }
                    )
                }
            }

            Spacer(modifier = Modifier.height(20.dp))

            // Status Section
            Text(
                text = "Item Status",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(8.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = selectedStatus == null,
                    onClick = { onStatusSelected(null) },
                    label = { Text("All Statuses") }
                )
                ItemStatus.entries.forEach { status ->
                    FilterChip(
                        selected = selectedStatus == status,
                        onClick = {
                            onStatusSelected(if (selectedStatus == status) null else status)
                        },
                        label = { Text(status.name.replace("_", " ")) }
                    )
                }
            }

            Spacer(modifier = Modifier.height(28.dp))

            // Apply Button
            FindItButton(
                text = "Apply Filters",
                onClick = onDismiss
            )
        }
    }

    if (showDateRangePicker) {
        DatePickerDialog(
            onDismissRequest = {
                showDateRangePicker = false
            },
            confirmButton = {
                TextButton(
                    enabled = dateRangePickerState.selectedStartDateMillis != null &&
                        dateRangePickerState.selectedEndDateMillis != null,
                    onClick = {
                        val start = dateRangePickerState.selectedStartDateMillis
                        val end = dateRangePickerState.selectedEndDateMillis

                        if (start != null && end != null) {
                            onCustomDateRangeSelected(start, end)
                            showDateRangePicker = false
                        }
                    }
                ) {
                    Text("Apply")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showDateRangePicker = false
                    }
                ) {
                    Text("Cancel")
                }
            }
        ) {
            DateRangePicker(
                state = dateRangePickerState,
                title = {
                    Text("Select report date range")
                },
                showModeToggle = true
            )
        }
    }
}
