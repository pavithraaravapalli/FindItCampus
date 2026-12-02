package com.lpu.finditcampus.domain.repository

import com.lpu.finditcampus.core.common.Resource
import com.lpu.finditcampus.domain.model.AbuseReason
import com.lpu.finditcampus.domain.model.AbuseReport
import com.lpu.finditcampus.domain.model.AbuseTargetType
import com.lpu.finditcampus.domain.model.HelpDeskInfo
import kotlinx.coroutines.flow.Flow

interface ModerationRepository {
    fun submitAbuseReport(
        targetType: AbuseTargetType,
        targetId: String,
        reason: AbuseReason,
        details: String
    ): Flow<Resource<Unit>>

    fun observeOpenReports(): Flow<Resource<List<AbuseReport>>>

    fun moderateReport(
        reportId: String,
        action: String,
        moderatorNote: String? = null
    ): Flow<Resource<Unit>>

    suspend fun hasAdminClaim(): Boolean
}

interface HelpDeskRepository {
    fun observeHelpDeskInfo(): Flow<HelpDeskInfo>
}
