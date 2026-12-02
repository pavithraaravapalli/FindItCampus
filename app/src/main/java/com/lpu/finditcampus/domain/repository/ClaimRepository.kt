package com.lpu.finditcampus.domain.repository

import com.lpu.finditcampus.core.common.Resource
import com.lpu.finditcampus.domain.model.ItemClaim
import com.lpu.finditcampus.domain.model.RecoveryEvent
import kotlinx.coroutines.flow.Flow

interface ClaimRepository {
    fun observeMyClaims(): Flow<Resource<List<ItemClaim>>>

    fun observeClaimById(claimId: String): Flow<Resource<ItemClaim>>

    fun observeRecoveryTimeline(itemId: String): Flow<Resource<List<RecoveryEvent>>>

    fun submitClaim(
        foundItemId: String,
        lostItemId: String?,
        matchId: String?,
        verificationPrompt: String,
        privateAnswer: String
    ): Flow<Resource<ItemClaim>>

    fun reviewClaim(
        claimId: String,
        action: String,
        verificationPrompt: String? = null,
        reviewNote: String? = null
    ): Flow<Resource<Unit>>

    fun respondToClaimReview(
        claimId: String,
        privateAnswer: String
    ): Flow<Resource<Unit>>

    fun cancelClaim(claimId: String): Flow<Resource<Unit>>

    fun completeHandover(claimId: String): Flow<Resource<Unit>>
}
