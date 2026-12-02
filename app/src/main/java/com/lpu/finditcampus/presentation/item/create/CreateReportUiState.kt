package com.lpu.finditcampus.presentation.item.create

import android.net.Uri
import com.lpu.finditcampus.domain.model.CampusLocation
import com.lpu.finditcampus.domain.model.CampusLocations
import com.lpu.finditcampus.domain.model.ItemCategory
import com.lpu.finditcampus.domain.model.ItemType

data class CreateReportUiState(
    val title: String = "",
    val titleError: String? = null,
    val description: String = "",
    val descriptionError: String? = null,
    val category: ItemCategory = ItemCategory.ELECTRONICS,
    val type: ItemType = ItemType.LOST,
    val selectedImageUri: Uri? = null,
    val imageError: String? = null,
    val selectedLocation: CampusLocation = CampusLocations.predefined.first(),
    val reportedDate: Long = System.currentTimeMillis(),
    val availableLocations: List<CampusLocation> = CampusLocations.predefined,
    val isLoading: Boolean = false,
    val isSubmittedSuccessfully: Boolean = false,
    val generalError: String? = null
)
