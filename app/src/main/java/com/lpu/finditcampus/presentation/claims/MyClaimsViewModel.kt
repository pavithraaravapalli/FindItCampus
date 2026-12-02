package com.lpu.finditcampus.presentation.claims

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lpu.finditcampus.core.common.Resource
import com.lpu.finditcampus.domain.model.ItemClaim
import com.lpu.finditcampus.domain.repository.AuthRepository
import com.lpu.finditcampus.domain.repository.ClaimRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class MyClaimsUiState(
    val claims: List<ItemClaim> = emptyList(),
    val currentUserId: String = "",
    val isLoading: Boolean = true,
    val errorMessage: String? = null
)

class MyClaimsViewModel(
    private val authRepository: AuthRepository,
    private val claimRepository: ClaimRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        MyClaimsUiState(currentUserId = authRepository.currentUser.value?.uid.orEmpty())
    )
    val uiState: StateFlow<MyClaimsUiState> = _uiState.asStateFlow()

    private var observeJob: Job? = null

    init {
        refresh()
    }

    fun refresh() {
        observeJob?.cancel()
        observeJob = viewModelScope.launch {
            claimRepository.observeMyClaims().collect { result ->
                when (result) {
                    is Resource.Loading -> _uiState.update {
                        it.copy(isLoading = true, errorMessage = null)
                    }
                    is Resource.Success -> _uiState.update {
                        MyClaimsUiState(
                            claims = result.data,
                            currentUserId = authRepository.currentUser.value?.uid.orEmpty(),
                            isLoading = false,
                            errorMessage = null
                        )
                    }
                    is Resource.Error -> _uiState.update {
                        it.copy(isLoading = false, errorMessage = result.message)
                    }
                }
            }
        }
    }
}
