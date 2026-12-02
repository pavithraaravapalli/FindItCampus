package com.lpu.finditcampus.domain.model

enum class AbuseTargetType {
    ITEM,
    CHAT,
    CLAIM
}

enum class AbuseReason(val label: String) {
    SPAM("Spam or irrelevant post"),
    FAKE_CLAIM("Suspected fake ownership claim"),
    HARASSMENT("Harassment or abusive messages"),
    SCAM_OR_PHISHING("Fee demand, scam, or phishing"),
    INAPPROPRIATE("Inappropriate content"),
    OTHER("Other safety concern")
}

enum class AbuseReportStatus(val label: String) {
    OPEN("Open"),
    RESOLVED("Resolved"),
    DISMISSED("Dismissed"),
    UNKNOWN("Unknown");

    companion object {
        fun fromString(value: String): AbuseReportStatus =
            entries.find { it.name.equals(value, ignoreCase = true) } ?: UNKNOWN
    }
}

data class AbuseReport(
    val reportId: String = "",
    val reporterId: String = "",
    val targetType: AbuseTargetType = AbuseTargetType.ITEM,
    val targetId: String = "",
    val reason: AbuseReason = AbuseReason.OTHER,
    val details: String = "",
    val status: AbuseReportStatus = AbuseReportStatus.OPEN,
    val actionTaken: String? = null,
    val moderatorNote: String? = null,
    val createdAt: Long? = null,
    val updatedAt: Long? = null
)

data class HelpDeskInfo(
    val officeName: String = "Central Campus Lost & Found Desk",
    val officeLocation: String = "Not configured yet — check official LPU student portal announcements.",
    val officeHours: String = "Not configured yet — check official campus administration timings.",
    val supportEmail: String = "Not configured yet",
    val supportPhone: String = "Not configured yet",
    val safetyTips: List<String> = DEFAULT_SAFETY_TIPS,
    val verificationGuidelines: List<String> = DEFAULT_VERIFICATION_GUIDELINES
) {
    companion object {
        val DEFAULT_SAFETY_TIPS = listOf(
            "Meet only in busy, well-lit public campus areas such as Central Library, UniCentre, or Main Gate.",
            "Never pay finder fees, deposits, or transfers before physically inspecting and verifying your item.",
            "Use FindIt Campus in-app chat to coordinate handover instead of sharing private personal contacts prematurely.",
            "If anyone pressures you for money or sends suspicious links, block the thread and report abuse immediately."
        )

        val DEFAULT_VERIFICATION_GUIDELINES = listOf(
            "AI similarity scores indicate text clues only—they never prove legal ownership.",
            "Always confirm unique non-public details (serial digits, wallpaper, keychain, inside marks, contents).",
            "Bring your student ID when meeting to hand over or collect high-value electronics or official documents."
        )
    }
}
