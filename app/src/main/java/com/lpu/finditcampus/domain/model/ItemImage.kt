package com.lpu.finditcampus.domain.model

data class ItemImage(
    val url: String = "",
    val storagePath: String = "",
    val fileId: String = ""
) {
    /**
     * Stable identifier across ImageKit uploads (fileId) and legacy Firebase Storage records.
     */
    val stableKey: String
        get() = fileId.ifBlank { storagePath.ifBlank { url } }
}
