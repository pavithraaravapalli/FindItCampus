package com.lpu.finditcampus.data.remote.dto

import com.google.firebase.firestore.ServerTimestamp
import com.lpu.finditcampus.domain.model.AbuseReason
import com.lpu.finditcampus.domain.model.AbuseReport
import com.lpu.finditcampus.domain.model.AbuseReportStatus
import com.lpu.finditcampus.domain.model.AbuseTargetType
import com.lpu.finditcampus.domain.model.HelpDeskInfo
import java.util.Date

data class AbuseReportDto(
    val reportId: String = "",
    val reporterId: String = "",
    val targetType: String = AbuseTargetType.ITEM.name,
    val targetId: String = "",
    val reason: String = AbuseReason.OTHER.name,
    val details: String = "",
    val status: String = AbuseReportStatus.OPEN.name,
    val actionTaken: String? = null,
    val moderatorNote: String? = null,
    @ServerTimestamp
    val createdAt: Date? = null,
    @ServerTimestamp
    val updatedAt: Date? = null
) {
    fun toDomain(documentId: String = ""): AbuseReport {
        val parsedType = AbuseTargetType.entries
            .find { it.name.equals(targetType, ignoreCase = true) }
            ?: AbuseTargetType.ITEM
        val parsedReason = AbuseReason.entries
            .find { it.name.equals(reason, ignoreCase = true) }
            ?: AbuseReason.OTHER
        return AbuseReport(
            reportId = documentId.ifBlank { reportId },
            reporterId = reporterId.trim(),
            targetType = parsedType,
            targetId = targetId.trim(),
            reason = parsedReason,
            details = details.trim(),
            status = AbuseReportStatus.fromString(status),
            actionTaken = actionTaken?.trim()?.takeIf { it.isNotBlank() },
            moderatorNote = moderatorNote?.trim()?.takeIf { it.isNotBlank() },
            createdAt = createdAt?.time,
            updatedAt = updatedAt?.time
        )
    }
}

data class HelpDeskConfigDto(
    val officeName: String = "",
    val officeLocation: String = "",
    val officeHours: String = "",
    val supportEmail: String = "",
    val supportPhone: String = ""
) {
    fun toDomain(): HelpDeskInfo {
        val defaults = HelpDeskInfo()
        return HelpDeskInfo(
            officeName = officeName.trim().ifBlank { defaults.officeName },
            officeLocation = officeLocation.trim().ifBlank { defaults.officeLocation },
            officeHours = officeHours.trim().ifBlank { defaults.officeHours },
            supportEmail = supportEmail.trim().ifBlank { defaults.supportEmail },
            supportPhone = supportPhone.trim().ifBlank { defaults.supportPhone }
        )
    }
}
