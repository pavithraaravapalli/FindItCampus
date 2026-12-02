package com.lpu.finditcampus.domain.model

/**
 * Shared Item Domain Model across Developer 1 and Developer 2.
 *
 * Serialization Strategy for aiAttributes:
 * - In Firestore: Stored as a native nested Map (Map<String, Any>).
 * - In Room: Serialized to/from JSON String using RoomTypeConverter.
 * - This allows Developer 2 to freely populate AI metadata (e.g., visual tags,
 *   confidence scores, embedding vectors) without modifying the shared Item model.
 *
 * Privacy Rule:
 * Private student information (such as personal email or phone number) MUST NEVER
 * be written to this model. Only ownerId (Firebase UID) is stored.
 */
data class Item(
    val itemId: String = "",
    val ownerId: String = "",
    val title: String = "",
    val description: String = "",
    val category: ItemCategory = ItemCategory.OTHER,
    val type: ItemType = ItemType.LOST,
    val images: List<ItemImage> = emptyList(),
    val location: CampusLocation = CampusLocation(),
    val reportedDate: Long = System.currentTimeMillis(),
    val status: ItemStatus = ItemStatus.ACTIVE,
    val createdAt: Long? = null,
    val updatedAt: Long? = null,
    val schemaVersion: Int = 1,
    val aiAttributes: Map<String, Any>? = null
)
