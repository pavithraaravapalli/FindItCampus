package com.lpu.finditcampus

import com.lpu.finditcampus.core.components.primaryImageUrl
import com.lpu.finditcampus.data.local.FindItDatabase
import com.lpu.finditcampus.data.local.entity.ItemEntity
import com.lpu.finditcampus.data.local.mapper.ItemEntityMapper
import com.lpu.finditcampus.data.remote.dto.ItemDto
import com.lpu.finditcampus.domain.model.CampusLocation
import com.lpu.finditcampus.domain.model.Item
import com.lpu.finditcampus.domain.model.ItemCategory
import com.lpu.finditcampus.domain.model.ItemImage
import com.lpu.finditcampus.domain.model.ItemStatus
import com.lpu.finditcampus.domain.model.ItemType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ItemMapperAndFilterTest {

    @Test
    fun testDomainToEntityAndBack() {
        val originalItem = Item(
            itemId = "item_001",
            ownerId = "student_uid_123",
            title = "Blue Dell Laptop Backpack",
            description = "Left on 3rd floor Block 34 bench near room 302",
            category = ItemCategory.BAGS,
            type = ItemType.LOST,
            images = listOf(
                ItemImage(url = "https://storage.findit.campus/backpack.jpg", storagePath = "items/item_001/backpack.jpg")
            ),
            location = CampusLocation(
                campusLocationId = "loc_academic",
                name = "Academic Blocks (Block 25 to 38)",
                area = "Academic"
            ),
            reportedDate = 1700000000000L,
            status = ItemStatus.ACTIVE,
            createdAt = 1700000000000L,
            updatedAt = 1700000000000L,
            schemaVersion = 1,
            aiAttributes = null
        )

        // Map to Room Entity
        val entity = ItemEntityMapper.fromDomain(originalItem)
        assertEquals("item_001", entity.itemId)
        assertEquals("student_uid_123", entity.ownerId)
        assertEquals("Blue Dell Laptop Backpack", entity.title)
        assertEquals("BAGS", entity.category)
        assertEquals("LOST", entity.type)
        assertEquals("https://storage.findit.campus/backpack.jpg", entity.imageUrl)
        assertEquals("loc_academic", entity.campusLocationId)
        assertEquals("ACTIVE", entity.status)

        // Map back to Domain
        val domainItem = ItemEntityMapper.toDomain(entity)
        assertEquals(originalItem.itemId, domainItem.itemId)
        assertEquals(originalItem.ownerId, domainItem.ownerId)
        assertEquals(originalItem.title, domainItem.title)
        assertEquals(originalItem.description, domainItem.description)
        assertEquals(originalItem.category, domainItem.category)
        assertEquals(originalItem.type, domainItem.type)
        assertEquals(1, domainItem.images.size)
        assertEquals(originalItem.images.first().url, domainItem.images.first().url)
        assertEquals(originalItem.location.campusLocationId, domainItem.location.campusLocationId)
        assertEquals(originalItem.status, domainItem.status)
    }

    @Test
    fun testEmptyImagesMapping() {
        val entityWithoutImage = ItemEntity(
            itemId = "item_002",
            ownerId = "student_uid_456",
            title = "Silver Student ID Card",
            description = "Found near central library turnstile",
            category = "ID_CARDS",
            type = "FOUND",
            imageUrl = "",
            storagePath = "",
            campusLocationId = "loc_library",
            locationName = "Central Library (Block 13)",
            locationArea = "Library",
            latitude = null,
            longitude = null,
            reportedDate = 1700001000000L,
            status = "ACTIVE",
            createdAt = 1700001000000L,
            updatedAt = 1700001000000L,
            schemaVersion = 1,
            aiAttributesJson = null
        )

        val domainItem = ItemEntityMapper.toDomain(entityWithoutImage)
        assertTrue(domainItem.images.isEmpty())
        assertEquals(ItemCategory.ID_CARDS, domainItem.category)
        assertEquals(ItemType.FOUND, domainItem.type)
    }

    @Test
    fun testFeedFilteringLogic() {
        val testItems = listOf(
            Item(
                itemId = "1",
                title = "Calculus Textbook",
                description = "Thomas Calculus 14th edition with notes",
                category = ItemCategory.BOOKS_AND_NOTES,
                type = ItemType.LOST,
                location = CampusLocation("loc_academic", "Block 34", "Academic"),
                status = ItemStatus.ACTIVE
            ),
            Item(
                itemId = "2",
                title = "Scientific Calculator Casio fx-991EX",
                description = "Black scientific calculator left in lab",
                category = ItemCategory.ELECTRONICS,
                type = ItemType.LOST,
                location = CampusLocation("loc_academic", "Block 34", "Academic"),
                status = ItemStatus.ACTIVE
            ),
            Item(
                itemId = "3",
                title = "Hostel Key with Red Lanyard",
                description = "Room 412 BH-3 key",
                category = ItemCategory.KEYS,
                type = ItemType.FOUND,
                location = CampusLocation("loc_hostel_bh", "BH-3", "Hostels"),
                status = ItemStatus.ACTIVE
            ),
            Item(
                itemId = "4",
                title = "Wireless Earbuds Case",
                description = "Boat black case found in UniMall food court",
                category = ItemCategory.ELECTRONICS,
                type = ItemType.FOUND,
                location = CampusLocation("loc_food_court", "UniMall", "Dining"),
                status = ItemStatus.CLAIM_PENDING
            )
        )

        // 1. Filter by Tab (ItemType.LOST)
        val lostItems = testItems.filter { it.type == ItemType.LOST }
        assertEquals(2, lostItems.size)

        // 2. Filter by Category (ELECTRONICS)
        val electronics = testItems.filter { it.category == ItemCategory.ELECTRONICS }
        assertEquals(2, electronics.size)

        // 3. Search query matching title or description
        val searchQuery = "calcul"
        val searchResults = testItems.filter {
            it.title.contains(searchQuery, ignoreCase = true) ||
            it.description.contains(searchQuery, ignoreCase = true)
        }
        assertEquals(2, searchResults.size) // Calculus Textbook & Calculator

        // 4. Combined Filter: Found + Active
        val foundActive = testItems.filter {
            it.type == ItemType.FOUND && it.status == ItemStatus.ACTIVE
        }
        assertEquals(1, foundActive.size)
        assertEquals("3", foundActive.first().itemId)
    }

    @Test
    fun testMultiImageRoundTripAndLegacyMigrationV1ToV2Compatibility() {
        val multiImageItem = Item(
            itemId = "multi_img_1",
            ownerId = "student_1",
            title = "Camera Bag",
            description = "Canon DSLR inside grey bag",
            category = ItemCategory.BAGS,
            type = ItemType.FOUND,
            images = listOf(
                ItemImage("https://cdn.example/1.jpg?token=a&x=\"1\"", "item_images/student_1/1.jpg"),
                ItemImage("https://cdn.example/2.png", "item_images/student_1/2.png"),
                ItemImage("https://cdn.example/3.webp", "item_images/student_1/3.webp")
            ),
            location = CampusLocation("loc_1", "Block 34", "Academic"),
            reportedDate = 1700000000000L,
            status = ItemStatus.ACTIVE
        )

        val entity = ItemEntityMapper.fromDomain(multiImageItem)
        val restored = ItemEntityMapper.toDomain(entity)

        assertEquals(3, restored.images.size)
        assertEquals(multiImageItem.images, restored.images)
        assertEquals("https://cdn.example/1.jpg?token=a&x=\"1\"", entity.imageUrl)

        // Legacy v1 entity (imagesJson empty/default, scalar fields populated before MIGRATION_1_2 SQL runs)
        val v1Entity = entity.copy(imagesJson = "[]")
        val legacyRestored = ItemEntityMapper.toDomain(v1Entity)
        assertEquals(1, legacyRestored.images.size)
        assertEquals("item_images/student_1/1.jpg", legacyRestored.images.first().storagePath)

        // Verify Room schema migration versions (no destructive fallback)
        assertEquals(1, FindItDatabase.MIGRATION_1_2.startVersion)
        assertEquals(2, FindItDatabase.MIGRATION_1_2.endVersion)
    }

    @Test
    fun testImageKitFileIdRoundTripInRoomAndItemDtoPlusLegacyCompatibility() {
        val mixedItem = Item(
            itemId = "ik_item_1",
            ownerId = "student_1",
            title = "Water Bottle",
            description = "Blue insulated bottle",
            category = ItemCategory.OTHER,
            type = ItemType.FOUND,
            images = listOf(
                ItemImage(
                    url = "https://ik.imagekit.io/campus/item_images/student_1/a.jpg",
                    storagePath = "/item_images/student_1/a.jpg",
                    fileId = "ik_file_abc"
                ),
                ItemImage(
                    url = "https://firebasestorage.googleapis.com/v0/b/x/o/legacy.jpg",
                    storagePath = "item_images/student_1/legacy.jpg"
                )
            ),
            location = CampusLocation("loc_1", "Block 34", "Academic"),
            reportedDate = 1700000000000L,
            status = ItemStatus.ACTIVE
        )

        val entity = ItemEntityMapper.fromDomain(mixedItem)
        val restoredFromRoom = ItemEntityMapper.toDomain(entity)
        assertEquals(mixedItem.images, restoredFromRoom.images)
        assertEquals("ik_file_abc", restoredFromRoom.images[0].fileId)
        assertEquals("", restoredFromRoom.images[1].fileId)

        // Legacy Room cached JSON without fileId field still decodes cleanly
        val legacyCachedJson = """[{"url":"https://cdn.example/old.jpg","storagePath":"item_images/u/old.jpg"}]"""
        val decodedLegacy = ItemEntityMapper.decodeImagesJson(legacyCachedJson)
        assertEquals(1, decodedLegacy.size)
        assertEquals("", decodedLegacy.first().fileId)

        // ItemDto Firestore serialization/deserialization round-trip preserves fileId & legacy entries
        val dto = ItemDto.fromDomain(mixedItem)
        val restoredFromDto = dto.toDomain()
        assertEquals(mixedItem.images, restoredFromDto.images)
    }

    @Test
    fun testPrimaryImageUrlSkipsBlankEntriesAndItemDtoTrimsFields() {
        val itemWithBlankLead = Item(
            itemId = "img_trim_1",
            ownerId = "u1",
            title = "Laptop",
            images = listOf(
                ItemImage(url = "   ", storagePath = "/item_images/u1/empty.jpg"),
                ItemImage(url = " https://ik.imagekit.io/demo/item_images/u1/real.jpg ", storagePath = "/item_images/u1/real.jpg")
            )
        )
        assertEquals("https://ik.imagekit.io/demo/item_images/u1/real.jpg", itemWithBlankLead.primaryImageUrl())

        val dto = ItemDto(
            itemId = "dto_1",
            ownerId = "u1",
            title = "Headphones",
            images = listOf(
                mapOf("url" to "", "storagePath" to "", "fileId" to ""),
                mapOf(
                    "url" to " https://ik.imagekit.io/demo/item_images/u1/hp.jpg ",
                    "filePath" to " /item_images/u1/hp.jpg ",
                    "fileId" to " ik_hp_1 "
                )
            )
        )
        val domain = dto.toDomain()
        assertEquals(1, domain.images.size)
        assertEquals("https://ik.imagekit.io/demo/item_images/u1/hp.jpg", domain.images.first().url)
        assertEquals("/item_images/u1/hp.jpg", domain.images.first().storagePath)
        assertEquals("ik_hp_1", domain.images.first().fileId)
    }
}
