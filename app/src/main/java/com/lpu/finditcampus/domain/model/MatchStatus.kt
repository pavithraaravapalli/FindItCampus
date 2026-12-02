package com.lpu.finditcampus.domain.model

enum class MatchStatus {
    SUGGESTED,
    INVALIDATED,
    DISMISSED,
    UNKNOWN;

    companion object {
        fun fromString(value: String): MatchStatus =
            entries.find { it.name.equals(value, ignoreCase = true) } ?: UNKNOWN
    }
}
