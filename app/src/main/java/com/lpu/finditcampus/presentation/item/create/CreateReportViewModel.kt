package com.lpu.finditcampus.presentation.item.create

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lpu.finditcampus.core.common.Constants
import com.lpu.finditcampus.core.common.Resource
import com.lpu.finditcampus.domain.model.CampusLocation
import com.lpu.finditcampus.domain.model.ItemCategory
import com.lpu.finditcampus.domain.model.ItemType
import com.lpu.finditcampus.domain.repository.ItemRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class CreateReportViewModel(
    private val itemRepository: ItemRepository,
    initialType: ItemType = ItemType.LOST
) : ViewModel() {

    private val _uiState = MutableStateFlow(CreateReportUiState(type = initialType))
    val uiState: StateFlow<CreateReportUiState> = _uiState.asStateFlow()

    fun onTitleChange(title: String) {
        _uiState.update { it.copy(title = title, titleError = null, generalError = null) }
    }

    fun onDescriptionChange(description: String) {
        _uiState.update { it.copy(description = description, descriptionError = null, generalError = null) }
    }

    fun onCategoryChange(category: ItemCategory) {
        _uiState.update { it.copy(category = category) }
    }

    fun onTypeChange(type: ItemType) {
        _uiState.update { it.copy(type = type) }
    }

    fun onImageSelected(uri: Uri?) {
        _uiState.update { it.copy(selectedImageUri = uri, imageError = null) }
    }

    fun onImageRemoved() {
        _uiState.update { it.copy(selectedImageUri = null) }
    }

    fun onLocationSelected(location: CampusLocation) {
        _uiState.update { it.copy(selectedLocation = location) }
    }

    fun onReportedDateChange(dateMillis: Long) {
        _uiState.update { it.copy(reportedDate = dateMillis) }
    }

    fun submitReport() {
        val state = _uiState.value
        if (state.isLoading || state.isSubmittedSuccessfully) {
            return
        }

        var hasError = false
        var titleErr: String? = null
        var descErr: String? = null

        val cleanTitle = state.title.trim()
        val cleanDescription = state.description.trim()

        if (cleanTitle.isEmpty()) {
            titleErr = "Item name is required."
            hasError = true
        } else if (cleanTitle.length < 3) {
            titleErr = "Item name must be at least 3 characters."
            hasError = true
        } else if (cleanTitle.length > Constants.MAX_ITEM_TITLE_LENGTH) {
            titleErr = "Item name must be ${Constants.MAX_ITEM_TITLE_LENGTH} characters or less."
            hasError = true
        }

        if (cleanDescription.isEmpty()) {
            descErr = "Description is required to help identify the item."
            hasError = true
        } else if (cleanDescription.length < 10) {
            descErr = "Please provide more details (at least 10 characters)."
            hasError = true
        } else if (cleanDescription.length > Constants.MAX_ITEM_DESCRIPTION_LENGTH) {
            descErr = "Description must be ${Constants.MAX_ITEM_DESCRIPTION_LENGTH} characters or less."
            hasError = true
        }

        if (hasError) {
            _uiState.update { it.copy(titleError = titleErr, descriptionError = descErr) }
            return
        }

        _uiState.update { it.copy(isLoading = true, generalError = null) }

        viewModelScope.launch {
            itemRepository.createItem(
                title = state.title,
                description = state.description,
                category = state.category,
                type = state.type,
                location = state.selectedLocation,
                reportedDate = state.reportedDate,
                imageUri = state.selectedImageUri
            ).collect { result ->
                when (result) {
                    is Resource.Loading -> {
                        _uiState.update { it.copy(isLoading = true, generalError = null) }
                    }
                    is Resource.Success -> {
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                isSubmittedSuccessfully = true
                            )
                        }
                    }
                    is Resource.Error -> {
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                generalError = result.message
                            )
                        }
                    }
                }
            }
        }
    }

    fun dismissError() {
        _uiState.update { it.copy(generalError = null) }
    }
}
