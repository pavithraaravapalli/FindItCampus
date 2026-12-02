package com.lpu.finditcampus

import com.lpu.finditcampus.core.common.Resource
import com.lpu.finditcampus.data.local.InMemoryPendingSyncStorage
import com.lpu.finditcampus.data.local.dao.ItemDao
import com.lpu.finditcampus.data.local.entity.ItemEntity
import com.lpu.finditcampus.data.remote.CloudFunctionClient
import com.lpu.finditcampus.data.remote.FirebaseAuthSource
import com.lpu.finditcampus.data.remote.FirebaseStorageSource
import com.lpu.finditcampus.data.remote.FirestoreItemSource
import com.lpu.finditcampus.data.repository.ItemRepositoryImpl
import com.lpu.finditcampus.domain.model.CampusLocation
import com.lpu.finditcampus.domain.model.Item
import com.lpu.finditcampus.domain.model.ItemCategory
import com.lpu.finditcampus.domain.model.ItemType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ItemSyncLifecycleAndReconciliationTest {

    @Test
    fun testCreateUpdateRecoverAndDeleteTriggerWorkerEndpoints() = runBlocking {
        val called = mutableListOf<Pair<String, Map<String, Any?>>>()
        val fnClient = object : CloudFunctionClient() {
            override suspend fun postMap(functionName: String, payload: Map<String, Any?>): Map<String, Any?> {
                called.add(functionName to payload)
                return mapOf("processed" to true, "cleaned" to true)
            }
        }
        val dao = InMemoryItemDao()
        val repo = ItemRepositoryImpl(
            context = null,
            authSource = FakeOwnerAuth("owner_1"),
            firestoreSource = FakeLifecycleFirestoreSource("item_abc"),
            storageSource = FirebaseStorageSource(storage = null),
            itemDao = dao,
            functionClient = fnClient
        )

        val loc = CampusLocation("loc_lib", "Library", "Library")
        val createRes = repo.createItem(
            title = "Black Bag",
            description = "Found near gate",
            category = ItemCategory.BAGS,
            type = ItemType.FOUND,
            location = loc,
            reportedDate = 1000L,
            imageUri = null
        ).toList().last()
        assertTrue(createRes is Resource.Success)
        assertEquals("api/matches/process", called[0].first)
        assertEquals("item_abc", called[0].second["itemId"])
        assertEquals("CREATED", called[0].second["event"])

        val updateRes = repo.updateItem(
            itemId = "item_abc",
            title = "Black Dell Bag",
            description = "Near gate 2",
            category = ItemCategory.BAGS,
            location = loc,
            reportedDate = 2000L
        ).toList().last()
        assertTrue(updateRes is Resource.Success)
        assertEquals("api/matches/process", called[1].first)
        assertEquals("UPDATED", called[1].second["event"])

        val recoverRes = repo.markItemAsRecovered("item_abc").toList().last()
        assertTrue(recoverRes is Resource.Success)
        assertEquals("api/matches/process", called[2].first)
        assertEquals("STATUS_CHANGED", called[2].second["event"])

        val deleteRes = repo.deleteItem("item_abc").toList().last()
        assertTrue(deleteRes is Resource.Success)
        assertEquals("api/items/cleanup", called[3].first)
        assertEquals("item_abc", called[3].second["itemId"])
        assertFalse(dao.items.value.containsKey("item_abc"))
    }

    @Test
    fun testFailedMatchSyncPersistsInQueueAndReconcilesAfterRestart() = runBlocking {
        val sharedStorage = InMemoryPendingSyncStorage()
        val offlineClient = object : CloudFunctionClient() {
            override suspend fun postMap(functionName: String, payload: Map<String, Any?>): Map<String, Any?> {
                throw IllegalStateException("Offline")
            }
        }
        val firstRepo = ItemRepositoryImpl(
            context = null,
            authSource = FakeOwnerAuth("owner_1"),
            firestoreSource = FakeLifecycleFirestoreSource("item_offline_1"),
            storageSource = FirebaseStorageSource(storage = null),
            itemDao = InMemoryItemDao(),
            functionClient = offlineClient,
            pendingSyncStorage = sharedStorage
        )

        val loc = CampusLocation("loc_lib", "Library", "Library")
        val created = firstRepo.createItem(
            title = "Casio Watch",
            description = "Digital wristwatch",
            category = ItemCategory.ACCESSORIES,
            type = ItemType.LOST,
            location = loc,
            reportedDate = 1000L,
            imageUri = null
        ).toList().last()

        // Report creation itself succeeds locally/in Firestore while Worker sync is queued cleanly
        assertTrue(created is Resource.Success)
        assertEquals(1, firstRepo.pendingMatchSyncCount())

        // Recreate repository with persisted storage & online Worker client
        val retriedCalls = mutableListOf<Pair<String, Map<String, Any?>>>()
        val onlineClient = object : CloudFunctionClient() {
            override suspend fun postMap(functionName: String, payload: Map<String, Any?>): Map<String, Any?> {
                retriedCalls.add(functionName to payload)
                return mapOf("processed" to true)
            }
        }
        val restartedRepo = ItemRepositoryImpl(
            context = null,
            authSource = FakeOwnerAuth("owner_1"),
            firestoreSource = FakeLifecycleFirestoreSource("item_offline_1"),
            storageSource = FirebaseStorageSource(storage = null),
            itemDao = InMemoryItemDao(),
            functionClient = onlineClient,
            pendingSyncStorage = sharedStorage
        )

        val count = restartedRepo.reconcilePendingMatchSyncs()
        assertEquals(1, count)
        assertEquals(0, restartedRepo.pendingMatchSyncCount())
        assertEquals("api/matches/process", retriedCalls.single().first)
        assertEquals("item_offline_1", retriedCalls.single().second["itemId"])
        assertEquals("CREATED", retriedCalls.single().second["event"])
    }

    private class FakeOwnerAuth(private val uid: String?) : FirebaseAuthSource(auth = null) {
        override val currentUserId: String? get() = uid
    }

    private class FakeLifecycleFirestoreSource(private val fixedId: String) : FirestoreItemSource(firestore = null) {
        private var stored: Item? = null
        override fun generateItemId(): String = fixedId
        override suspend fun createItem(item: Item): Item {
            stored = item
            return item
        }
        override suspend fun getItemById(itemId: String): Item? = stored?.takeIf { it.itemId == itemId }
        override suspend fun updateItem(
            itemId: String,
            ownerId: String,
            title: String,
            description: String,
            category: ItemCategory,
            location: CampusLocation,
            reportedDate: Long
        ): Item {
            val next = (stored ?: Item(itemId = itemId, ownerId = ownerId)).copy(
                title = title,
                description = description,
                category = category,
                location = location,
                reportedDate = reportedDate
            )
            stored = next
            return next
        }
        override suspend fun markItemAsRecovered(itemId: String, ownerId: String) {}
    }

    private class InMemoryItemDao : ItemDao {
        val items = MutableStateFlow<Map<String, ItemEntity>>(emptyMap())
        override suspend fun insertItems(items: List<ItemEntity>) {
            this.items.value = this.items.value + items.associateBy { it.itemId }
        }
        override suspend fun insertItem(item: ItemEntity) {
            this.items.value = this.items.value + (item.itemId to item)
        }
        override fun getAllItems(): Flow<List<ItemEntity>> = items.map { it.values.toList() }
        override fun getItemsByType(type: String): Flow<List<ItemEntity>> = items.map { it.values.filter { e -> e.type == type } }
        override fun searchAndFilterItems(
            query: String,
            type: String?,
            category: String?,
            locationId: String?,
            status: String?,
            startDateMillis: Long?,
            endDateExclusiveMillis: Long?
        ): Flow<List<ItemEntity>> = items.map { it.values.toList() }
        override fun getItemById(itemId: String): Flow<ItemEntity?> = items.map { it[itemId] }
        override fun getUserItems(ownerId: String): Flow<List<ItemEntity>> = items.map { it.values.filter { e -> e.ownerId == ownerId } }
        override suspend fun getUserItemIds(ownerId: String): List<String> = items.value.values.filter { it.ownerId == ownerId }.map { it.itemId }
        override suspend fun getAllItemIds(): List<String> = items.value.keys.toList()
        override suspend fun getItemIdsNewerThan(minReportedDate: Long): List<String> = items.value.values.filter { it.reportedDate > minReportedDate }.map { it.itemId }
        override suspend fun deleteItemsByIds(itemIds: List<String>) { items.value = items.value - itemIds.toSet() }
        override suspend fun deleteItemById(itemId: String) { items.value = items.value - itemId }
        override suspend fun clearAll() { items.value = emptyMap() }
        override suspend fun deleteItemsByOwnerId(ownerId: String) {
            items.value = items.value.filterValues { it.ownerId != ownerId }
        }
    }
}
