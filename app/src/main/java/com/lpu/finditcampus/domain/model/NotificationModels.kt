package com.lpu.finditcampus.domain.model

enum class NotificationType(val label: String) {
    MATCH("AI Match"),
    CHAT("Chat Message"),
    CLAIM("Ownership Claim"),
    RECOVERY_STATUS("Recovery Status"),
    MODERATION("Moderation"),
    UNKNOWN("Alert");

    companion object {
        fun fromString(value: String): NotificationType =
            entries.find { it.name.equals(value, ignoreCase = true) } ?: UNKNOWN
    }
}

data class AppNotification(
    val notificationId: String = "",
    val userId: String = "",
    val type: NotificationType = NotificationType.UNKNOWN,
    val title: String = "",
    val body: String = "",
    val deepLinkRoute: String = "",
    val targetId: String = "",
    val read: Boolean = false,
    val createdAt: Long? = null
)

data class NotificationPreferences(
    val matchesEnabled: Boolean = true,
    val chatEnabled: Boolean = true,
    val claimsEnabled: Boolean = true,
    val statusEnabled: Boolean = true
)
