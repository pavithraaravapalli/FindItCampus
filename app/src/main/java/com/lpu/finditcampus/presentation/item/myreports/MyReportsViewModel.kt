package com.lpu.finditcampus.presentation.item.myreports

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lpu.finditcampus.core.common.Resource
import com.lpu.finditcampus.domain.model.Item
import com.lpu.finditcampus.domain.repository.AuthRepository
import com.lpu.finditcampus.domain.repository.ItemRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class MyReportsViewModel(
    private val authRepository: AuthRepository,
    private val itemRepository: ItemRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(MyReportsUiState())
    val uiState: StateFlow<MyReportsUiState> = _uiState.asStateFlow()

    init {
        loadMyReports()
    }

    fun loadMyReports() {
        val user = authRepository.currentUser.value
        if (user == null) {
            _uiState.update { it.copy(generalError = "Not signed in.") }
            return
        }

        viewModelScope.launch {
            itemRepository.getMyReports(user.uid).collect { result ->
                when (result) {
                    is Resource.Loading -> {
                        _uiState.update { it.copy(isLoading = true, generalError = null) }
                    }
                    is Resource.Success -> {
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                items = result.data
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

    fun promptDeleteItem(item: Item) {
        _uiState.update { it.copy(itemToDelete = item) }
    }

    fun dismissDeleteItem() {
        _uiState.update { it.copy(itemToDelete = null) }
    }

    fun confirmDeleteItem() {
        val item = _uiState.value.itemToDelete ?: return
        viewModelScope.launch {
            itemRepository.deleteItem(item.itemId).collect { result ->
                when (result) {
                    is Resource.Loading -> {
                        _uiState.update { it.copy(isActionInProgress = true) }
                    }
                    is Resource.Success -> {
                        _uiState.update {
                            it.copy(
                                isActionInProgress = false,
                                itemToDelete = null,
                                generalMessage = "Report deleted successfully."
                            )
                        }
                        loadMyReports()
                    }
                    is Resource.Error -> {
                        _uiState.update {
                            it.copy(
                                isActionInProgress = false,
                                generalError = result.message
                            )
                        }
                    }
                }
            }
        }
    }

    fun markItemAsRecovered(item: Item) {
        viewModelScope.launch {
            itemRepository.markItemAsRecovered(item.itemId).collect { result ->
                when (result) {
                    is Resource.Loading -> {
                        _uiState.update { it.copy(isActionInProgress = true) }
                    }
                    is Resource.Success -> {
                        _uiState.update {
                            it.copy(
                                isActionInProgress = false,
                                generalMessage = "Item marked as recovered!"
                            )
                        }
                        loadMyReports()
                    }
                    is Resource.Error -> {
                        _uiState.update {
                            it.copy(
                                isActionInProgress = false,
                                generalError = result.message
                            )
                        }
                    }
                }
            }
        }
    }

    fun dismissMessages() {
        _uiState.update { it.copy(generalMessage = null, generalError = null) }
    }
}
