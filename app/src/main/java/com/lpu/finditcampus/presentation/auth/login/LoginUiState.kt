package com.lpu.finditcampus.presentation.auth.login

data class LoginUiState(
    val email: String = "",
    val emailError: String? = null,
    val password: String = "",
    val passwordError: String? = null,
    val isLoading: Boolean = false,
    val generalError: String? = null,
    val isLoginSuccessful: Boolean = false,
    val isEmailUnverified: Boolean = false,
    val verificationEmailResent: Boolean = false,
    val isResendingVerification: Boolean = false
)
