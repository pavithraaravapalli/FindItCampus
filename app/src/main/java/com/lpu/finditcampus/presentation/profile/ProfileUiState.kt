package com.lpu.finditcampus.presentation.profile

data class ProfileUiState(
    val fullName: String = "",
    val email: String = "",
    val profileImageUrl: String? = null,
    val isEmailVerified: Boolean = false,
    val isEditing: Boolean = false,
    val editedFullName: String = "",
    val editedFullNameError: String? = null,
    val isLoading: Boolean = false,
    val isUpdatingProfile: Boolean = false,
    val isUpdatingAvatar: Boolean = false,
    val isDeletingAccount: Boolean = false,
    val isLoggedOut: Boolean = false,
    val isAccountDeleted: Boolean = false,
    val showDeleteConfirmDialog: Boolean = false,
    val deletePasswordInput: String = "",
    val deletePasswordError: String? = null,
    val isAdmin: Boolean = false,
    val generalMessage: String? = null,
    val generalError: String? = null
)
