package com.lpu.finditcampus.data.remote

import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.lpu.finditcampus.core.common.Constants
import com.lpu.finditcampus.data.remote.dto.ItemDto
import com.lpu.finditcampus.domain.model.CampusLocation
import com.lpu.finditcampus.domain.model.Item
import com.lpu.finditcampus.domain.model.ItemCategory
import com.lpu.finditcampus.domain.model.ItemImage
import com.lpu.finditcampus.domain.model.ItemStatus
import com.lpu.finditcampus.domain.model.ItemType
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldPath

open class FirestoreItemSource(
    private val firestore: FirebaseFirestore? = runCatching {
        FirebaseFirestore.getInstance()
    }.getOrNull()
) {
    private val firebaseStore: FirebaseFirestore
        get() = firestore ?: throw IllegalStateException("Firebase Firestore unavailable.")

    private val itemsCollection
        get() = firebaseStore.collection(Constants.ITEMS_COLLECTION)

    open fun generateItemId(): String = itemsCollection.document().id

    open suspend fun createItem(item: Item): Item {
        val generatedId = item.itemId.takeIf { it.isNotBlank() } ?: generateItemId()
        val docRef = itemsCollection.document(generatedId)

        val itemWithId = item.copy(itemId = generatedId)
        val dto = ItemDto.fromDomain(itemWithId)

        val itemMap = hashMapOf<String, Any?>(
            "itemId" to generatedId,
            "ownerId" to dto.ownerId,
            "title" to dto.title,
            "description" to dto.description,
            "category" to dto.category,
            "type" to dto.type,
            "images" to dto.images,
            "campusLocationId" to dto.campusLocationId,
            "locationName" to dto.locationName,
            "locationArea" to dto.locationArea,
            "latitude" to dto.latitude,
            "longitude" to dto.longitude,
            "reportedDate" to dto.reportedDate,
            "status" to dto.status,
            "schemaVersion" to dto.schemaVersion,
            "aiAttributes" to dto.aiAttributes,
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        )

        kotlinx.coroutines.withTimeout(15000L) {
            docRef.set(itemMap).await()
        }

        return itemWithId
    }

    open suspend fun getItemById(itemId: String): Item? {
        val snapshot = itemsCollection.document(itemId).get().await()
        return if (snapshot.exists()) {
            snapshot.toObject(ItemDto::class.java)?.toDomain()
        } else null
    }

    open suspend fun getMyReports(ownerId: String): List<Item> {
        val snapshot = itemsCollection
            .whereEqualTo("ownerId", ownerId)
            .get()
            .await()

        return snapshot.documents
            .mapNotNull { doc ->
                doc.toObject(ItemDto::class.java)?.toDomain()
            }
            .sortedByDescending { it.reportedDate }
    }

    open suspend fun getRecentFeedItems(limit: Long = 100): List<Item> {
        return getFeedPage(limit = limit, lastReportedDate = null)
    }

    open suspend fun getFeedPage(limit: Long = 30, lastReportedDate: Long? = null): List<Item> {
        var query: Query = itemsCollection
            .orderBy("reportedDate", Query.Direction.DESCENDING)
        if (lastReportedDate != null) {
            query = query.startAfter(lastReportedDate)
        }
        val snapshot = query.limit(limit).get().await()

        return snapshot.documents.mapNotNull { doc ->
            doc.toObject(ItemDto::class.java)?.toDomain()
        }
    }

    open fun observeRecentFeedItems(limit: Long = 30): Flow<List<Item>> = callbackFlow {
        val listener = itemsCollection
            .orderBy("reportedDate", Query.Direction.DESCENDING)
            .limit(limit)
            .addSnapshotListener { snapshot, error ->
                if (error != null) {
                    close(error)
                    return@addSnapshotListener
                }
                val items = snapshot?.documents?.mapNotNull { doc ->
                    doc.toObject(ItemDto::class.java)?.toDomain()
                }.orEmpty()
                trySend(items)
            }
        awaitClose { listener.remove() }
    }

    open suspend fun updateItem(
        itemId: String,
        ownerId: String,
        title: String,
        description: String,
        category: ItemCategory,
        location: CampusLocation,
        reportedDate: Long
    ): Item = updateItemWithImages(
        itemId = itemId,
        ownerId = ownerId,
        title = title,
        description = description,
        category = category,
        location = location,
        reportedDate = reportedDate,
        updatedImages = null
    )

    open suspend fun updateItemWithImages(
        itemId: String,
        ownerId: String,
        title: String,
        description: String,
        category: ItemCategory,
        location: CampusLocation,
        reportedDate: Long,
        updatedImages: List<ItemImage>?
    ): Item {
        val docRef = itemsCollection.document(itemId)

        val updates = hashMapOf<String, Any?>(
            "title" to title.trim(),
            "description" to description.trim(),
            "category" to category.name,
            "campusLocationId" to location.campusLocationId,
            "locationName" to location.name,
            "locationArea" to location.area,
            "latitude" to location.latitude,
            "longitude" to location.longitude,
            "reportedDate" to reportedDate,
            "updatedAt" to FieldValue.serverTimestamp()
        )
        if (updatedImages != null) {
            updates["images"] = updatedImages.map { ItemDto.imageToMap(it) }
        }

        kotlinx.coroutines.withTimeout(15000L) {
            docRef.set(updates, com.google.firebase.firestore.SetOptions.merge()).await()
        }

        val persisted = runCatching {
            kotlinx.coroutines.withTimeout(10000L) {
                docRef.get().await().toObject(ItemDto::class.java)?.toDomain()
            }
        }.getOrNull()

        return persisted ?: throw IllegalStateException(
            "Updated report '$itemId' could not be reloaded from Firestore."
        )
    }

    open suspend fun markItemAsRecovered(itemId: String, ownerId: String) {
        val docRef = itemsCollection.document(itemId)
        kotlinx.coroutines.withTimeout(15000L) {
            docRef.set(
                mapOf(
                    "status" to ItemStatus.RECOVERED.name,
                    "updatedAt" to FieldValue.serverTimestamp()
                ),
                com.google.firebase.firestore.SetOptions.merge()
            ).await()
        }
    }

    open suspend fun deleteItem(itemId: String, ownerId: String): List<ItemImage> {
        val docRef = itemsCollection.document(itemId)
        val existingImages = runCatching {
            val snap = kotlinx.coroutines.withTimeout(10000L) { docRef.get().await() }
            snap.toObject(ItemDto::class.java)?.toDomain()?.images.orEmpty()
        }.getOrDefault(emptyList())

        kotlinx.coroutines.withTimeout(15000L) {
            docRef.delete().await()
        }
        return existingImages
    }

    open suspend fun collectUserReportImages(ownerId: String): List<ItemImage> {
        require(ownerId.isNotBlank()) {
            "Owner ID cannot be empty."
        }
        return processUserReports(ownerId, deleteDocs = false)
    }

    open suspend fun deleteUserReports(ownerId: String): List<ItemImage> {
        require(ownerId.isNotBlank()) {
            "Owner ID cannot be empty."
        }
        return processUserReports(ownerId, deleteDocs = true)
    }

    private suspend fun processUserReports(
        ownerId: String,
        deleteDocs: Boolean
    ): List<ItemImage> {
        val allImages = mutableListOf<ItemImage>()

        // Fetch this user's reports in batches of 500
        val baseQuery = itemsCollection
            .whereEqualTo("ownerId", ownerId)
            .orderBy(FieldPath.documentId())
            .limit(500)

        var lastDocument: DocumentSnapshot? = null

        while (true) {
            val query = if (lastDocument == null) {
                baseQuery
            } else {
                baseQuery.startAfter(lastDocument)
            }

            val snapshot = query.get().await()

            if (snapshot.isEmpty) break

            val batch = if (deleteDocs) firebaseStore.batch() else null

            for (doc in snapshot.documents) {
                val item = doc.toObject(ItemDto::class.java)?.toDomain()
                    ?: throw IllegalStateException(
                        "Unable to read report ${doc.id}. Aborting account cleanup."
                    )
                if (item.ownerId.isNotBlank() && item.ownerId != ownerId) {
                    continue
                }

                allImages.addAll(item.images)
                batch?.delete(doc.reference)
            }

            // Commit this batch before fetching the next page
            batch?.commit()?.await()

            lastDocument = snapshot.documents.last()

            if (snapshot.size() < 500) break
        }

        return allImages
    }
}
