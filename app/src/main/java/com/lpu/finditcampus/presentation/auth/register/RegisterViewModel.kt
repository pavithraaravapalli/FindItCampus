package com.lpu.finditcampus.presentation.auth.register

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lpu.finditcampus.core.common.Resource
import com.lpu.finditcampus.core.validation.InputValidator
import com.lpu.finditcampus.domain.repository.AuthRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class RegisterViewModel(
    private val authRepository: AuthRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(RegisterUiState())
    val uiState: StateFlow<RegisterUiState> = _uiState.asStateFlow()

    fun onFullNameChange(name: String) {
        _uiState.update { it.copy(fullName = name, fullNameError = null, generalError = null) }
    }

    fun onEmailChange(email: String) {
        _uiState.update { it.copy(email = email, emailError = null, generalError = null) }
    }

    fun onPasswordChange(password: String) {
        _uiState.update { it.copy(password = password, passwordError = null, generalError = null) }
    }

    fun onConfirmPasswordChange(confirm: String) {
        _uiState.update { it.copy(confirmPassword = confirm, confirmPasswordError = null, generalError = null) }
    }

    fun register() {
        val state = _uiState.value
        val nameValidation = InputValidator.validateFullName(state.fullName)
        val emailValidation = InputValidator.validateEmail(state.email)
        val passwordValidation = InputValidator.validatePassword(state.password)
        val confirmValidation = InputValidator.validateConfirmPassword(state.password, state.confirmPassword)

        if (!nameValidation.isValid || !emailValidation.isValid || !passwordValidation.isValid || !confirmValidation.isValid) {
            _uiState.update {
                it.copy(
                    fullNameError = nameValidation.errorMessage,
                    emailError = emailValidation.errorMessage,
                    passwordError = passwordValidation.errorMessage,
                    confirmPasswordError = confirmValidation.errorMessage
                )
            }
            return
        }

        viewModelScope.launch {
            authRepository.register(state.fullName, state.email, state.password).collect { result ->
                when (result) {
                    is Resource.Loading -> {
                        _uiState.update { it.copy(isLoading = true, generalError = null) }
                    }
                    is Resource.Success -> {
                        _uiState.update {
                            it.copy(
                                isLoading = false,
                                isRegistrationSuccessful = true,
                                verificationEmailSent = true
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
