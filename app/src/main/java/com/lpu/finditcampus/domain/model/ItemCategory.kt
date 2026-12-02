package com.lpu.finditcampus.domain.model

enum class ItemCategory(val displayName: String) {
    ELECTRONICS("Electronics"),
    ID_CARDS("ID Cards"),
    BOOKS_AND_NOTES("Books and Notes"),
    BAGS("Bags"),
    CLOTHING("Clothing"),
    ACCESSORIES("Accessories"),
    KEYS("Keys"),
    WALLETS("Wallets"),
    DOCUMENTS("Documents"),
    OTHER("Other");

    companion object {
        fun fromString(value: String): ItemCategory =
            entries.find { it.name.equals(value, ignoreCase = true) } ?: OTHER
    }
}
