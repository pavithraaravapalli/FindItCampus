package com.lpu.finditcampus.domain.model

enum class ClaimStatus(val label: String) {
    PENDING("Pending"),
    UNDER_REVIEW("Under Review"),
    APPROVED("Approved"),
    REJECTED("Rejected"),
    CANCELLED("Cancelled"),
    COMPLETED("Completed"),
    UNKNOWN("Unknown");

    val isActive: Boolean
        get() = this == PENDING || this == UNDER_REVIEW || this == APPROVED

    companion object {
        fun fromString(value: String): ClaimStatus =
            entries.find { it.name.equals(value, ignoreCase = true) } ?: UNKNOWN
    }
}
