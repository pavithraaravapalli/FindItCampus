package com.lpu.finditcampus.data.repository

import com.lpu.finditcampus.core.common.Constants
import com.lpu.finditcampus.core.common.Resource
import com.lpu.finditcampus.data.remote.CloudFunctionClient
import com.lpu.finditcampus.data.remote.FirebaseAuthSource
import com.lpu.finditcampus.data.remote.FirestoreModerationSource
import com.lpu.finditcampus.domain.model.AbuseReason
import com.lpu.finditcampus.domain.model.AbuseReport
import com.lpu.finditcampus.domain.model.AbuseTargetType
import com.lpu.finditcampus.domain.model.HelpDeskInfo
import com.lpu.finditcampus.domain.repository.HelpDeskRepository
import com.lpu.finditcampus.domain.repository.ModerationRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

class ModerationRepositoryImpl(
    private val authSource: FirebaseAuthSource,
    private val moderationSource: FirestoreModerationSource,
    private val functionClient: CloudFunctionClient
) : ModerationRepository {

    override fun submitAbuseReport(
        targetType: AbuseTargetType,
        targetId: String,
        reason: AbuseReason,
        details: String
    ): Flow<Resource<Unit>> = flow {
        emit(Resource.Loading)
        try {
            val uid = authSource.currentUserId
                ?: throw IllegalStateException("You must be signed in to report abuse.")
            val cleanTargetId = targetId.trim()
            if (cleanTargetId.isEmpty()) {
                throw IllegalArgumentException("Target ID is required.")
            }
            val cleanDetails = details.trim()
            if (cleanDetails.length > Constants.MAX_ABUSE_DETAILS_LENGTH) {
                throw IllegalArgumentException(
                    "Details must be ${Constants.MAX_ABUSE_DETAILS_LENGTH} characters or less."
                )
            }
            moderationSource.submitAbuseReport(uid, targetType, cleanTargetId, reason, cleanDetails)
            emit(Resource.Success(Unit))
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            emit(Resource.Error(e.localizedMessage ?: "Could not submit safety report.", e))
        }
    }

    override fun observeOpenReports(): Flow<Resource<List<AbuseReport>>> {
        if (authSource.currentUserId.isNullOrBlank()) {
            return flow { emit(Resource.Error("You must be signed in.")) }
        }
        return moderationSource.observeOpenReports()
    }

    override fun moderateReport(
        reportId: String,
        action: String,
        moderatorNote: String?
    ): Flow<Resource<Unit>> = flow {
        emit(Resource.Loading)
        try {
            authSource.currentUserId
                ?: throw IllegalStateException("You must be signed in.")
            val payload = buildMap<String, Any?> {
                put("reportId", reportId.trim())
                put("action", action)
                if (!moderatorNote.isNullOrBlank()) {
                    put("moderatorNote", moderatorNote.trim())
                }
            }
            var completed = false
            for (pass in 1..MAX_MODERATION_PASSES) {
                val response = functionClient.postMap("api/moderation/report", payload)
                val hasMore = when (val v = response["hasMore"]) {
                    is Boolean -> v
                    is String -> v.equals("true", ignoreCase = true)
                    else -> false
                }
                if (!hasMore) {
                    completed = true
                    break
                }
            }
            if (!completed) {
                throw IllegalStateException("Moderation cleanup is incomplete. Please try again.")
            }
            emit(Resource.Success(Unit))
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            emit(Resource.Error(e.localizedMessage ?: "Failed to process moderation action.", e))
        }
    }

    override suspend fun hasAdminClaim(): Boolean {
        return moderationSource.hasAdminClaim()
    }

    private companion object {
        const val MAX_MODERATION_PASSES = 10
    }
}

class HelpDeskRepositoryImpl(
    private val moderationSource: FirestoreModerationSource
) : HelpDeskRepository {
    override fun observeHelpDeskInfo(): Flow<HelpDeskInfo> =
        moderationSource.observeHelpDeskConfig()
}
