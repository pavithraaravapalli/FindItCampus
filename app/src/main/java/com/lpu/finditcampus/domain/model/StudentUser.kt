package com.lpu.finditcampus.domain.model

/**
 * Shared student profile contract.
 * Private account details (such as email) are kept isolated in the private user collection
 * and never exposed through public lost/found item documents.
 */
data class StudentUser(
    val uid: String = "",
    val fullName: String = "",
    val email: String = "",
    val profileImageUrl: String? = null,
    val profileImageFileId: String? = null,
    val profileImagePath: String? = null,
    val isEmailVerified: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)
