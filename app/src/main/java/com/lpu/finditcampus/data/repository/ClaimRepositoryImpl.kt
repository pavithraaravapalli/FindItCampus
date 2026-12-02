package com.lpu.finditcampus.data.repository

import com.lpu.finditcampus.core.common.Resource
import com.lpu.finditcampus.data.remote.CloudFunctionClient
import com.lpu.finditcampus.data.remote.FirebaseAuthSource
import com.lpu.finditcampus.data.remote.FirestoreClaimSource
import com.lpu.finditcampus.domain.model.ClaimStatus
import com.lpu.finditcampus.domain.model.ItemClaim
import com.lpu.finditcampus.domain.model.RecoveryEvent
import com.lpu.finditcampus.domain.repository.ClaimRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

class ClaimRepositoryImpl(
    private val authSource: FirebaseAuthSource,
    private val claimSource: FirestoreClaimSource,
    private val functionClient: CloudFunctionClient
) : ClaimRepository {

    override fun observeMyClaims(): Flow<Resource<List<ItemClaim>>> {
        val currentUserId = authSource.currentUserId
        if (currentUserId.isNullOrBlank()) {
            return flow {
                emit(Resource.Error("You must be signed in to view claims."))
            }
        }
        return claimSource.observeClaimsForUser(currentUserId)
    }

    override fun observeClaimById(claimId: String): Flow<Resource<ItemClaim>> {
        if (authSource.currentUserId.isNullOrBlank()) {
            return flow {
                emit(Resource.Error("You must be signed in to view claim details."))
            }
        }
        return claimSource.observeClaimById(claimId)
    }

    override fun observeRecoveryTimeline(itemId: String): Flow<Resource<List<RecoveryEvent>>> {
        return claimSource.observeRecoveryTimeline(itemId)
    }

    override fun submitClaim(
        foundItemId: String,
        lostItemId: String?,
        matchId: String?,
        verificationPrompt: String,
        privateAnswer: String
    ): Flow<Resource<ItemClaim>> = flow {
        emit(Resource.Loading)
        try {
            val uid = authSource.currentUserId
                ?: throw IllegalStateException("You must be signed in to submit a claim.")

            val payload = buildMap<String, Any?> {
                put("foundItemId", foundItemId)
                if (!lostItemId.isNullOrBlank()) put("lostItemId", lostItemId)
                if (!matchId.isNullOrBlank()) put("matchId", matchId)
                put("verificationPrompt", verificationPrompt.trim())
                put("privateAnswer", privateAnswer.trim())
            }

            val response = functionClient.postMap("api/claims/submit", payload)
            @Suppress("UNCHECKED_CAST")
            val claimMap = response["claim"] as? Map<String, Any?> ?: emptyMap()

            val finderId = (claimMap["finderId"] as? String).orEmpty()
            val created = ItemClaim(
                claimId = (claimMap["claimId"] as? String).orEmpty(),
                matchId = (claimMap["matchId"] as? String)?.takeIf { it.isNotBlank() },
                lostItemId = (claimMap["lostItemId"] as? String)?.takeIf { it.isNotBlank() },
                foundItemId = (claimMap["foundItemId"] as? String)?.ifBlank { foundItemId } ?: foundItemId,
                claimantId = (claimMap["claimantId"] as? String)?.ifBlank { uid } ?: uid,
                finderId = finderId,
                participantIds = listOfNotNull(
                    uid,
                    finderId.takeIf { it.isNotBlank() }
                ),
                verificationPrompt = verificationPrompt.trim(),
                privateAnswer = privateAnswer.trim(),
                status = ClaimStatus.fromString((claimMap["status"] as? String) ?: "PENDING")
            )
            emit(Resource.Success(created))
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            emit(Resource.Error(e.localizedMessage ?: "Failed to submit claim.", e))
        }
    }

    override fun reviewClaim(
        claimId: String,
        action: String,
        verificationPrompt: String?,
        reviewNote: String?
    ): Flow<Resource<Unit>> = flow {
        emit(Resource.Loading)
        try {
            authSource.currentUserId
                ?: throw IllegalStateException("You must be signed in.")

            val payload = buildMap<String, Any?> {
                put("claimId", claimId)
                put("action", action)
                if (!verificationPrompt.isNullOrBlank()) {
                    put("verificationPrompt", verificationPrompt.trim())
                }
                if (!reviewNote.isNullOrBlank()) {
                    put("reviewNote", reviewNote.trim())
                }
            }
            functionClient.postMap("api/claims/review", payload)
            emit(Resource.Success(Unit))
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            emit(Resource.Error(e.localizedMessage ?: "Failed to review claim.", e))
        }
    }

    override fun respondToClaimReview(
        claimId: String,
        privateAnswer: String
    ): Flow<Resource<Unit>> = flow {
        emit(Resource.Loading)
        try {
            authSource.currentUserId
                ?: throw IllegalStateException("You must be signed in.")

            val trimmed = privateAnswer.trim()
            if (trimmed.length < 5) {
                throw IllegalArgumentException(
                    "Please enter at least 5 characters of updated verification proof."
                )
            }

            functionClient.postMap(
                "api/claims/respond",
                mapOf(
                    "claimId" to claimId,
                    "privateAnswer" to trimmed
                )
            )
            emit(Resource.Success(Unit))
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            emit(Resource.Error(e.localizedMessage ?: "Failed to submit follow-up response.", e))
        }
    }

    override fun cancelClaim(claimId: String): Flow<Resource<Unit>> = flow {
        emit(Resource.Loading)
        try {
            authSource.currentUserId
                ?: throw IllegalStateException("You must be signed in.")
            functionClient.postMap("api/claims/cancel", mapOf("claimId" to claimId))
            emit(Resource.Success(Unit))
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            emit(Resource.Error(e.localizedMessage ?: "Failed to cancel claim.", e))
        }
    }

    override fun completeHandover(claimId: String): Flow<Resource<Unit>> = flow {
        emit(Resource.Loading)
        try {
            authSource.currentUserId
                ?: throw IllegalStateException("You must be signed in.")
            functionClient.postMap("api/claims/handover", mapOf("claimId" to claimId))
            emit(Resource.Success(Unit))
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            emit(Resource.Error(e.localizedMessage ?: "Failed to complete handover.", e))
        }
    }
}
