package com.lpu.finditcampus.presentation.profile

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.google.firebase.messaging.FirebaseMessaging
import com.lpu.finditcampus.core.common.Resource
import com.lpu.finditcampus.core.notifications.NotificationHelper
import com.lpu.finditcampus.core.validation.InputValidator
import com.lpu.finditcampus.domain.repository.AuthRepository
import com.lpu.finditcampus.domain.repository.ModerationRepository
import com.lpu.finditcampus.domain.repository.NotificationRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull

class ProfileViewModel(
    private val authRepository: AuthRepository,
    private val moderationRepository: ModerationRepository? = null,
    private val notificationRepository: NotificationRepository? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow(ProfileUiState())
    val uiState: StateFlow<ProfileUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            val adminClaim = moderationRepository?.hasAdminClaim() == true
            _uiState.update { it.copy(isAdmin = adminClaim) }
        }
        viewModelScope.launch {
            if (authRepository.isUserAuthenticated) {
                authRepository.reloadUser().collect { _ -> }
            }
        }
        viewModelScope.launch {
            authRepository.currentUser.collect { user ->
                if (user != null) {
                    _uiState.update {
                        it.copy(
                            fullName = user.fullName,
                            email = user.email,
                            profileImageUrl = user.profileImageUrl,
                            isEmailVerified = user.isEmailVerified,
                            editedFullName = user.fullName
                        )
                    }
                }
            }
        }
    }

    fun startEditing() {
        _uiState.update {
            it.copy(
                isEditing = true,
                editedFullName = it.fullName,
                editedFullNameError = null
            )
        }
    }

    fun cancelEditing() {
        _uiState.update {
            it.copy(
                isEditing = false,
                editedFullName = it.fullName,
                editedFullNameError = null
            )
        }
    }

    fun onEditedFullNameChange(name: String) {
        _uiState.update {
            it.copy(
                editedFullName = name,
                editedFullNameError = null
            )
        }
    }

    fun saveProfile() {
        val state = _uiState.value
        val validation = InputValidator.validateFullName(state.editedFullName)
        if (!validation.isValid) {
            _uiState.update { it.copy(editedFullNameError = validation.errorMessage) }
            return
        }

        viewModelScope.launch {
            authRepository.updateProfile(state.editedFullName, state.profileImageUrl).collect { result ->
                when (result) {
                    is Resource.Loading -> {
                        _uiState.update { it.copy(isUpdatingProfile = true, generalError = null) }
                    }
                    is Resource.Success -> {
                        _uiState.update {
                            it.copy(
                                isUpdatingProfile = false,
                                isEditing = false,
                                fullName = result.data.fullName,
                                generalMessage = "Profile updated successfully."
                            )
                        }
                    }
                    is Resource.Error -> {
                        _uiState.update {
                            it.copy(
                                isUpdatingProfile = false,
                                generalError = result.message
                            )
                        }
                    }
                }
            }
        }
    }

    fun uploadAvatar(imageUri: Uri) {
        if (_uiState.value.isUpdatingAvatar) return
        viewModelScope.launch {
            authRepository.uploadProfileAvatar(imageUri).collect { result ->
                when (result) {
                    is Resource.Loading -> _uiState.update {
                        it.copy(isUpdatingAvatar = true, generalError = null)
                    }
                    is Resource.Success -> _uiState.update {
                        it.copy(
                            isUpdatingAvatar = false,
                            profileImageUrl = result.data.profileImageUrl,
                            generalMessage = "Profile photo updated."
                        )
                    }
                    is Resource.Error -> _uiState.update {
                        it.copy(isUpdatingAvatar = false, generalError = result.message)
                    }
                }
            }
        }
    }

    fun removeAvatar() {
        if (_uiState.value.isUpdatingAvatar) return
        viewModelScope.launch {
            authRepository.removeProfileAvatar().collect { result ->
                when (result) {
                    is Resource.Loading -> _uiState.update {
                        it.copy(isUpdatingAvatar = true, generalError = null)
                    }
                    is Resource.Success -> _uiState.update {
                        it.copy(
                            isUpdatingAvatar = false,
                            profileImageUrl = result.data.profileImageUrl,
                            generalMessage = "Profile photo removed."
                        )
                    }
                    is Resource.Error -> _uiState.update {
                        it.copy(isUpdatingAvatar = false, generalError = result.message)
                    }
                }
            }
        }
    }

    fun logout() {
        viewModelScope.launch {
            val uid = authRepository.currentUser.value?.uid
            if (uid != null && notificationRepository != null) {
                withTimeoutOrNull(2000L) {
                    runCatching {
                        val token = FirebaseMessaging.getInstance().token.await()
                        if (!token.isNullOrBlank()) {
                            notificationRepository.unregisterDeviceToken(uid, token)
                        }
                        FirebaseMessaging.getInstance().deleteToken().await()
                    }
                }
            }
            NotificationHelper.clearDisplayedCache()
            authRepository.logout()
            _uiState.update { it.copy(isLoggedOut = true) }
        }
    }

    fun promptDeleteAccount() {
        _uiState.update {
            it.copy(
                showDeleteConfirmDialog = true,
                deletePasswordInput = "",
                deletePasswordError = null
            )
        }
    }

    fun dismissDeleteAccountDialog() {
        _uiState.update {
            it.copy(
                showDeleteConfirmDialog = false,
                deletePasswordInput = "",
                deletePasswordError = null
            )
        }
    }

    fun onDeletePasswordChange(password: String) {
        _uiState.update {
            it.copy(
                deletePasswordInput = password,
                deletePasswordError = null
            )
        }
    }

    fun confirmDeleteAccount() {
        val password = _uiState.value.deletePasswordInput
        if (password.isEmpty()) {
            _uiState.update { it.copy(deletePasswordError = "Password is required for reauthentication.") }
            return
        }

        viewModelScope.launch {
            authRepository.deleteAccount(password).collect { result ->
                when (result) {
                    is Resource.Loading -> {
                        _uiState.update { it.copy(isDeletingAccount = true, deletePasswordError = null) }
                    }
                    is Resource.Success -> {
                        _uiState.update {
                            it.copy(
                                isDeletingAccount = false,
                                showDeleteConfirmDialog = false,
                                isAccountDeleted = true
                            )
                        }
                    }
                    is Resource.Error -> {
                        _uiState.update {
                            it.copy(
                                isDeletingAccount = false,
                                deletePasswordError = result.message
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
