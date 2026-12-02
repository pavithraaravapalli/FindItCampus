package com.lpu.finditcampus.domain.model

data class RecoveryEvent(
    val eventId: String = "",
    val itemId: String = "",
    val eventType: String = "",
    val title: String = "",
    val description: String = "",
    val actorRole: String = "SYSTEM",
    val createdAt: Long? = null
)
