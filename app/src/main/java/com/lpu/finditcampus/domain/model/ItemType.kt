package com.lpu.finditcampus.domain.model

enum class ItemType {
    LOST,
    FOUND;

    companion object {
        fun fromString(value: String): ItemType =
            entries.find { it.name.equals(value, ignoreCase = true) } ?: LOST
    }
}
