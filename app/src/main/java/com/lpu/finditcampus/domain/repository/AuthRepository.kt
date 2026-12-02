package com.lpu.finditcampus.domain.repository

import android.net.Uri
import com.lpu.finditcampus.core.common.Resource
import com.lpu.finditcampus.domain.model.StudentUser
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf

interface AuthRepository {
    val currentUser: StateFlow<StudentUser?>
    val isUserAuthenticated: Boolean

    fun register(fullName: String, email: String, password: String): Flow<Resource<StudentUser>>
    fun login(email: String, password: String): Flow<Resource<StudentUser>>
    fun sendEmailVerification(): Flow<Resource<Unit>>
    fun reloadUser(): Flow<Resource<StudentUser>>
    fun updateProfile(fullName: String, profileImageUrl: String?): Flow<Resource<StudentUser>>
    fun uploadProfileAvatar(imageUri: Uri): Flow<Resource<StudentUser>> =
        flowOf(Resource.Error("Profile avatar upload is unavailable."))
    fun removeProfileAvatar(): Flow<Resource<StudentUser>> =
        flowOf(Resource.Error("Profile avatar removal is unavailable."))
    fun logout()
    fun deleteAccount(password: String): Flow<Resource<Unit>>
}
