package com.lpu.finditcampus.presentation.item.edit

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lpu.finditcampus.core.common.Constants
import com.lpu.finditcampus.core.common.Resource
import com.lpu.finditcampus.domain.model.CampusLocation
import com.lpu.finditcampus.domain.model.ItemCategory
import com.lpu.finditcampus.domain.model.ItemImage
import com.lpu.finditcampus.domain.repository.AuthRepository
import com.lpu.finditcampus.domain.repository.ItemRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class EditReportViewModel(
    private val itemId: String,
    private val authRepository: AuthRepository,
    private val itemRepository: ItemRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(EditReportUiState())
    val uiState: StateFlow<EditReportUiState> = _uiState.asStateFlow()

    init {
        loadItem()
    }

    private fun loadItem() {
        viewModelScope.launch {
            itemRepository.getItemById(itemId).collect { result ->
                when (result) {
                    is Resource.Loading -> {
                        _uiState.update { it.copy(isLoading = true, generalError = null) }
                    }
                    is Resource.Success -> {
                        val item = result.data
                        val currentUid = authRepository.currentUser.value?.uid ?: item.ownerId
                        if (currentUid != item.ownerId) {
                            _uiState.update {
                                it.copy(
                                    isLoading = false,
                                    generalError = "Unauthorized: Only the report creator can edit this report."
                                )
                            }
                        } else if (_uiState.value.initialItem == null) {
                            _uiState.update {
                                it.copy(
                                    isLoading = false,
                                    initialItem = item,
                                    title = item.title,
                                    description = item.description,
                                    category = item.category,
                                    selectedLocation = item.location,
                                    reportedDate = item.reportedDate,
                                    retainedImages = item.images,
                                    pendingNewImageUris = emptyList(),
                                    imageError = null
                                )
                            }
                        } else {
                            _uiState.update { it.copy(isLoading = false) }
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

    fun onTitleChange(title: String) {
        _uiState.update { it.copy(title = title, titleError = null) }
    }

    fun onDescriptionChange(description: String) {
        _uiState.update { it.copy(description = description, descriptionError = null) }
    }

    fun onCategoryChange(category: ItemCategory) {
        _uiState.update { it.copy(category = category) }
    }

    fun onLocationChange(location: CampusLocation) {
        _uiState.update { it.copy(selectedLocation = location) }
    }

    fun onReportedDateChange(dateMillis: Long) {
        _uiState.update { it.copy(reportedDate = dateMillis) }
    }

    fun addNewImages(uris: List<Uri>) {
        if (uris.isEmpty()) return
        _uiState.update { state ->
            val availableSlots = (Constants.MAX_ITEM_IMAGES - state.retainedImages.size).coerceAtLeast(0)
            val combinedPending = (state.pendingNewImageUris + uris).distinct()
            if (combinedPending.size > availableSlots) {
                state.copy(
                    pendingNewImageUris = combinedPending.take(availableSlots),
                    imageError = "Maximum ${Constants.MAX_ITEM_IMAGES} photographs per report."
                )
            } else {
                state.copy(
                    pendingNewImageUris = combinedPending,
                    imageError = null
                )
            }
        }
    }

    fun replaceAllWithImage(uri: Uri) {
        _uiState.update {
            it.copy(
                retainedImages = emptyList(),
                pendingNewImageUris = listOf(uri),
                imageError = null
            )
        }
    }

    fun removeRetainedImage(image: ItemImage) {
        _uiState.update { state ->
            state.copy(
                retainedImages = state.retainedImages.filterNot {
                    it.stableKey == image.stableKey
                },
                imageError = null
            )
        }
    }

    fun removePendingImage(uri: Uri) {
        _uiState.update { state ->
            state.copy(
                pendingNewImageUris = state.pendingNewImageUris.filterNot { it == uri },
                imageError = null
            )
        }
    }

    fun saveChanges() {
        val state = _uiState.value
        if (state.isUpdating || state.isUpdatedSuccessfully) {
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
        } else if (cleanTitle.length > Constants.MAX_ITEM_TITLE_LENGTH) {
            titleErr = "Item name must be ${Constants.MAX_ITEM_TITLE_LENGTH} characters or less."
            hasError = true
        }

        if (cleanDescription.isEmpty()) {
            descErr = "Description is required."
            hasError = true
        } else if (cleanDescription.length > Constants.MAX_ITEM_DESCRIPTION_LENGTH) {
            descErr = "Description must be ${Constants.MAX_ITEM_DESCRIPTION_LENGTH} characters or less."
            hasError = true
        }

        if (hasError) {
            _uiState.update { it.copy(titleError = titleErr, descriptionError = descErr) }
            return
        }

        _uiState.update { it.copy(isUpdating = true, generalError = null) }

        viewModelScope.launch {
            val initialImages = state.initialItem?.images.orEmpty()
            val imagesChanged =
                state.pendingNewImageUris.isNotEmpty() || state.retainedImages != initialImages

            val updateFlow = if (imagesChanged) {
                itemRepository.updateItemWithImages(
                    itemId = itemId,
                    title = state.title,
                    description = state.description,
                    category = state.category,
                    location = state.selectedLocation,
                    reportedDate = state.reportedDate,
                    retainedImages = state.retainedImages,
                    newImageUris = state.pendingNewImageUris
                )
            } else {
                itemRepository.updateItem(
                    itemId = itemId,
                    title = state.title,
                    description = state.description,
                    category = state.category,
                    location = state.selectedLocation,
                    reportedDate = state.reportedDate
                )
            }

            updateFlow.collect { result ->
                when (result) {
                    is Resource.Loading -> {
                        _uiState.update { it.copy(isUpdating = true, generalError = null) }
                    }
                    is Resource.Success -> {
                        _uiState.update {
                            it.copy(
                                isUpdating = false,
                                isUpdatedSuccessfully = true
                            )
                        }
                    }
                    is Resource.Error -> {
                        _uiState.update {
                            it.copy(
                                isUpdating = false,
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
