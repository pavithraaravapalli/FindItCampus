package com.lpu.finditcampus.data.local.mapper

import com.lpu.finditcampus.data.local.entity.ItemEntity
import com.lpu.finditcampus.domain.model.CampusLocation
import com.lpu.finditcampus.domain.model.Item
import com.lpu.finditcampus.domain.model.ItemCategory
import com.lpu.finditcampus.domain.model.ItemImage
import com.lpu.finditcampus.domain.model.ItemStatus
import com.lpu.finditcampus.domain.model.ItemType
import org.json.JSONObject

object ItemEntityMapper {

    fun toDomain(entity: ItemEntity): Item {
        val decodedImages = decodeImagesJson(entity.imagesJson)
        val imagesList = when {
            decodedImages.isNotEmpty() -> decodedImages
            entity.imageUrl.isNotBlank() || entity.storagePath.isNotBlank() ->
                listOf(ItemImage(url = entity.imageUrl, storagePath = entity.storagePath))
            else -> emptyList()
        }

        val aiMap = entity.aiAttributesJson?.let { jsonStr ->
            try {
                val json = JSONObject(jsonStr)
                val map = mutableMapOf<String, Any>()
                val keys = json.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    map[key] = json.get(key)
                }
                map
            } catch (_: Exception) {
                null
            }
        }

        return Item(
            itemId = entity.itemId,
            ownerId = entity.ownerId,
            title = entity.title,
            description = entity.description,
            category = ItemCategory.fromString(entity.category),
            type = ItemType.fromString(entity.type),
            images = imagesList,
            location = CampusLocation(
                campusLocationId = entity.campusLocationId,
                name = entity.locationName,
                area = entity.locationArea,
                latitude = entity.latitude,
                longitude = entity.longitude
            ),
            reportedDate = entity.reportedDate,
            status = ItemStatus.fromString(entity.status),
            createdAt = entity.createdAt,
            updatedAt = entity.updatedAt,
            schemaVersion = entity.schemaVersion,
            aiAttributes = aiMap
        )
    }

    fun fromDomain(item: Item): ItemEntity {
        val firstImage = item.images.firstOrNull()
        val aiJsonStr = item.aiAttributes?.let { map ->
            try {
                JSONObject(map).toString()
            } catch (_: Exception) {
                null
            }
        }

        return ItemEntity(
            itemId = item.itemId,
            ownerId = item.ownerId,
            title = item.title,
            description = item.description,
            category = item.category.name,
            type = item.type.name,
            imageUrl = firstImage?.url.orEmpty(),
            storagePath = firstImage?.storagePath.orEmpty(),
            campusLocationId = item.location.campusLocationId,
            locationName = item.location.name,
            locationArea = item.location.area,
            latitude = item.location.latitude,
            longitude = item.location.longitude,
            reportedDate = item.reportedDate,
            status = item.status.name,
            createdAt = item.createdAt,
            updatedAt = item.updatedAt,
            schemaVersion = item.schemaVersion,
            aiAttributesJson = aiJsonStr,
            imagesJson = encodeImagesJson(item.images)
        )
    }

    /**
     * Pure-Kotlin JSON serializer for ItemImage list so JVM unit tests run
     * without Android SDK org.json mocks while remaining valid JSON for Room.
     */
    fun encodeImagesJson(images: List<ItemImage>): String {
        if (images.isEmpty()) return "[]"
        return images.joinToString(prefix = "[", postfix = "]", separator = ",") { img ->
            val urlEscaped = escapeJson(img.url)
            val pathEscaped = escapeJson(img.storagePath)
            val fileIdEscaped = escapeJson(img.fileId)
            """{"url":"$urlEscaped","storagePath":"$pathEscaped","fileId":"$fileIdEscaped"}"""
        }
    }

    fun decodeImagesJson(rawJson: String?): List<ItemImage> {
        val raw = rawJson?.trim().orEmpty()
        if (raw.isEmpty() || raw == "[]") return emptyList()
        val result = mutableListOf<ItemImage>()
        val objectRegex = Regex("""\{([^{}]*)\}""")
        for (match in objectRegex.findAll(raw)) {
            val body = match.groupValues[1]
            val url = extractJsonStringField(body, "url").orEmpty().trim()
            val path = extractJsonStringField(body, "storagePath").orEmpty().trim()
            val fileId = extractJsonStringField(body, "fileId").orEmpty().trim()
            if (url.isNotBlank() || path.isNotBlank() || fileId.isNotBlank()) {
                result.add(ItemImage(url = url, storagePath = path, fileId = fileId))
            }
        }
        return result
    }

    private fun escapeJson(value: String): String {
        val sb = StringBuilder(value.length + 8)
        for (ch in value) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun extractJsonStringField(objectBody: String, fieldName: String): String? {
        val pattern = Regex(""""$fieldName"\s*:\s*"((?:\\.|[^"\\])*)"""")
        val raw = pattern.find(objectBody)?.groupValues?.getOrNull(1) ?: return null
        return unescapeJson(raw)
    }

    private fun unescapeJson(value: String): String {
        val sb = StringBuilder(value.length)
        var i = 0
        while (i < value.length) {
            val ch = value[i]
            if (ch == '\\' && i + 1 < value.length) {
                when (val next = value[i + 1]) {
                    '\\' -> sb.append('\\')
                    '"' -> sb.append('"')
                    'n' -> sb.append('\n')
                    'r' -> sb.append('\r')
                    't' -> sb.append('\t')
                    else -> sb.append(next)
                }
                i += 2
            } else {
                sb.append(ch)
                i++
            }
        }
        return sb.toString()
    }
}
