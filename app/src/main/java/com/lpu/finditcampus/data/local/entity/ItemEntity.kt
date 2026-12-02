package com.lpu.finditcampus.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "items")
data class ItemEntity(
    @PrimaryKey
    val itemId: String,
    val ownerId: String,
    val title: String,
    val description: String,
    val category: String,
    val type: String,
    val imageUrl: String,
    val storagePath: String,
    val campusLocationId: String,
    val locationName: String,
    val locationArea: String,
    val latitude: Double?,
    val longitude: Double?,
    val reportedDate: Long,
    val status: String,
    val createdAt: Long?,
    val updatedAt: Long?,
    val schemaVersion: Int,
    val aiAttributesJson: String?,
    val imagesJson: String = "[]"
)
