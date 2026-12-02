package com.lpu.finditcampus.data.remote.dto

import com.google.firebase.firestore.ServerTimestamp
import com.lpu.finditcampus.domain.model.CampusLocation
import com.lpu.finditcampus.domain.model.Item
import com.lpu.finditcampus.domain.model.ItemCategory
import com.lpu.finditcampus.domain.model.ItemImage
import com.lpu.finditcampus.domain.model.ItemStatus
import com.lpu.finditcampus.domain.model.ItemType
import java.util.Date

data class ItemDto(
    val itemId: String = "",
    val ownerId: String = "",
    val title: String = "",
    val description: String = "",
    val category: String = ItemCategory.OTHER.name,
    val type: String = ItemType.LOST.name,
    val images: List<Map<String, String>> = emptyList(),
    val campusLocationId: String = "",
    val locationName: String = "",
    val locationArea: String = "",
    val latitude: Double? = null,
    val longitude: Double? = null,
    val reportedDate: Long = 0L,
    val status: String = ItemStatus.ACTIVE.name,
    @ServerTimestamp
    val createdAt: Date? = null,
    @ServerTimestamp
    val updatedAt: Date? = null,
    val schemaVersion: Int = 1,
    val aiAttributes: Map<String, Any>? = null
) {
    fun toDomain(): Item {
        return Item(
            itemId = itemId,
            ownerId = ownerId,
            title = title,
            description = description,
            category = ItemCategory.fromString(category),
            type = ItemType.fromString(type),
            images = images.mapNotNull { map ->
                val url = map["url"].orEmpty().trim()
                val storagePath = (map["storagePath"] ?: map["filePath"]).orEmpty().trim()
                val fileId = map["fileId"].orEmpty().trim()
                if (url.isBlank() && storagePath.isBlank() && fileId.isBlank()) {
                    null
                } else {
                    ItemImage(
                        url = url,
                        storagePath = storagePath,
                        fileId = fileId
                    )
                }
            },
            location = CampusLocation(
                campusLocationId = campusLocationId,
                name = locationName,
                area = locationArea,
                latitude = latitude,
                longitude = longitude
            ),
            reportedDate = reportedDate,
            status = ItemStatus.fromString(status),
            createdAt = createdAt?.time,
            updatedAt = updatedAt?.time,
            schemaVersion = schemaVersion,
            aiAttributes = aiAttributes
        )
    }

    companion object {
        fun fromDomain(item: Item): ItemDto {
            return ItemDto(
                itemId = item.itemId,
                ownerId = item.ownerId,
                title = item.title,
                description = item.description,
                category = item.category.name,
                type = item.type.name,
                images = item.images.map { imageToMap(it) },
                campusLocationId = item.location.campusLocationId,
                locationName = item.location.name,
                locationArea = item.location.area,
                latitude = item.location.latitude,
                longitude = item.location.longitude,
                reportedDate = item.reportedDate,
                status = item.status.name,
                createdAt = item.createdAt?.let { Date(it) },
                updatedAt = item.updatedAt?.let { Date(it) },
                schemaVersion = item.schemaVersion,
                aiAttributes = item.aiAttributes
            )
        }

        fun imageToMap(image: ItemImage): Map<String, String> = mapOf(
            "url" to image.url,
            "storagePath" to image.storagePath,
            "fileId" to image.fileId
        )
    }
}
