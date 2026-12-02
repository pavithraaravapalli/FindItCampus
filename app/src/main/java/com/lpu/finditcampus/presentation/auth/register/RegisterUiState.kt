package com.lpu.finditcampus.presentation.auth.register

data class RegisterUiState(
    val fullName: String = "",
    val fullNameError: String? = null,
    val email: String = "",
    val emailError: String? = null,
    val password: String = "",
    val passwordError: String? = null,
    val confirmPassword: String = "",
    val confirmPasswordError: String? = null,
    val isLoading: Boolean = false,
    val generalError: String? = null,
    val isRegistrationSuccessful: Boolean = false,
    val verificationEmailSent: Boolean = false
)
