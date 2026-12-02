package com.lpu.finditcampus.core.validation

import com.lpu.finditcampus.core.common.Constants

object InputValidator {

    fun validateFullName(name: String): ValidationResult {
        val trimmed = name.trim()
        return when {
            trimmed.isEmpty() -> ValidationResult(false, "Full name is required.")
            trimmed.length < 2 -> ValidationResult(false, "Full name must be at least 2 characters.")
            else -> ValidationResult(true)
        }
    }

    fun validateEmail(email: String): ValidationResult {
        val trimmed = email.trim()
        return when {
            trimmed.isEmpty() -> ValidationResult(false, "Student email is required.")
            !LpuEmailValidator.isValidEmailFormat(trimmed) -> ValidationResult(false, "Please enter a valid email format.")
            !LpuEmailValidator.isPermittedStudentEmail(trimmed) -> ValidationResult(
                false,
                "Please enter an approved campus email (e.g., student@lpu.in)."
            )
            else -> ValidationResult(true)
        }
    }

    fun validatePassword(password: String): ValidationResult {
        return when {
            password.isEmpty() -> ValidationResult(false, "Password is required.")
            password.length < Constants.MIN_PASSWORD_LENGTH -> ValidationResult(
                false,
                "Password must be at least ${Constants.MIN_PASSWORD_LENGTH} characters."
            )
            else -> ValidationResult(true)
        }
    }

    fun validateConfirmPassword(password: String, confirm: String): ValidationResult {
        return when {
            confirm.isEmpty() -> ValidationResult(false, "Please confirm your password.")
            password != confirm -> ValidationResult(false, "Passwords do not match.")
            else -> ValidationResult(true)
        }
    }

    data class ValidationResult(
        val isValid: Boolean,
        val errorMessage: String? = null
    )
}
