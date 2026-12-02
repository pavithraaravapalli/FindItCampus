package com.lpu.finditcampus.presentation.item.edit

import android.net.Uri
import com.lpu.finditcampus.domain.model.CampusLocation
import com.lpu.finditcampus.domain.model.CampusLocations
import com.lpu.finditcampus.domain.model.Item
import com.lpu.finditcampus.domain.model.ItemCategory
import com.lpu.finditcampus.domain.model.ItemImage

data class EditReportUiState(
    val initialItem: Item? = null,
    val title: String = "",
    val titleError: String? = null,
    val description: String = "",
    val descriptionError: String? = null,
    val category: ItemCategory = ItemCategory.OTHER,
    val selectedLocation: CampusLocation = CampusLocations.predefined.first(),
    val reportedDate: Long = System.currentTimeMillis(),
    val retainedImages: List<ItemImage> = emptyList(),
    val pendingNewImageUris: List<Uri> = emptyList(),
    val imageError: String? = null,
    val availableLocations: List<CampusLocation> = CampusLocations.predefined,
    val isLoading: Boolean = false,
    val isUpdating: Boolean = false,
    val isUpdatedSuccessfully: Boolean = false,
    val generalError: String? = null
) {
    val totalImageCount: Int
        get() = retainedImages.size + pendingNewImageUris.size
}
