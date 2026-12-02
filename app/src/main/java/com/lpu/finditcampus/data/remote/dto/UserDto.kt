package com.lpu.finditcampus.data.remote.dto

import com.google.firebase.firestore.ServerTimestamp
import com.lpu.finditcampus.domain.model.StudentUser
import java.util.Date

data class UserDto(
    val uid: String = "",
    val fullName: String = "",
    val email: String = "",
    val profileImageUrl: String? = null,
    val profileImageFileId: String? = null,
    val profileImagePath: String? = null,
    @ServerTimestamp
    val createdAt: Date? = null,
    @ServerTimestamp
    val updatedAt: Date? = null
) {
    fun toDomain(isEmailVerified: Boolean = false): StudentUser {
        return StudentUser(
            uid = uid,
            fullName = fullName,
            email = email,
            profileImageUrl = profileImageUrl,
            profileImageFileId = profileImageFileId,
            profileImagePath = profileImagePath,
            isEmailVerified = isEmailVerified,
            createdAt = createdAt?.time ?: System.currentTimeMillis(),
            updatedAt = updatedAt?.time ?: System.currentTimeMillis()
        )
    }

    companion object {
        fun fromDomain(user: StudentUser): UserDto {
            return UserDto(
                uid = user.uid,
                fullName = user.fullName,
                email = user.email,
                profileImageUrl = user.profileImageUrl,
                profileImageFileId = user.profileImageFileId,
                profileImagePath = user.profileImagePath,
                createdAt = Date(user.createdAt),
                updatedAt = Date(user.updatedAt)
            )
        }
    }
}
