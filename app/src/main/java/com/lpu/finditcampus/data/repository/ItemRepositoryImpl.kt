package com.lpu.finditcampus.data.repository

import android.content.Context
import android.net.Uri
import com.lpu.finditcampus.core.common.Constants
import com.lpu.finditcampus.core.common.Resource
import com.lpu.finditcampus.data.local.PendingSyncQueue
import com.lpu.finditcampus.data.local.PendingSyncStorage
import com.lpu.finditcampus.data.local.dao.ItemDao
import com.lpu.finditcampus.data.local.mapper.ItemEntityMapper
import com.lpu.finditcampus.data.remote.CloudFunctionClient
import com.lpu.finditcampus.data.remote.FirebaseAuthSource
import com.lpu.finditcampus.data.remote.FirestoreItemSource
import com.lpu.finditcampus.data.remote.FirebaseStorageSource
import com.lpu.finditcampus.data.remote.ImageKitWorkerClient
import com.lpu.finditcampus.domain.model.CampusLocation
import com.lpu.finditcampus.domain.model.Item
import com.lpu.finditcampus.domain.model.ItemCategory
import com.lpu.finditcampus.domain.model.ItemImage
import com.lpu.finditcampus.domain.model.ItemStatus
import com.lpu.finditcampus.domain.model.ItemType
import com.lpu.finditcampus.domain.repository.FeedPageInfo
import com.lpu.finditcampus.domain.repository.ItemRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

class ItemRepositoryImpl(
    private val context: Context?,
    private val authSource: FirebaseAuthSource,
    private val firestoreSource: FirestoreItemSource,
    private val storageSource: FirebaseStorageSource,
    private val itemDao: ItemDao,
    private val imageKitClient: ImageKitWorkerClient? = null,
    private val functionClient: CloudFunctionClient? = null,
    pendingSyncStorage: PendingSyncStorage? = null
) : ItemRepository {

    private val pendingMatchQueue = PendingSyncQueue.forContext(
        context = context,
        prefsName = "findit_pending_match_syncs",
        key = "pending_match_ops",
        overrideStorage = pendingSyncStorage
    )

    override fun createItem(
        title: String,
        description: String,
        category: ItemCategory,
        type: ItemType,
        location: CampusLocation,
        reportedDate: Long,
        imageUri: Uri?
    ): Flow<Resource<Item>> = createItemWithImages(
        title = title,
        description = description,
        category = category,
        type = type,
        location = location,
        reportedDate = reportedDate,
        imageUris = listOfNotNull(imageUri)
    )

    override fun createItemWithImages(
        title: String,
        description: String,
        category: ItemCategory,
        type: ItemType,
        location: CampusLocation,
        reportedDate: Long,
        imageUris: List<Uri>
    ): Flow<Resource<Item>> = createItemWithTrackedImageLoader(
        title = title,
        description = description,
        category = category,
        type = type,
        location = location,
        reportedDate = reportedDate,
        uploadImages = { currentUserId, onUploaded ->
            uploadItemImagesTracked(
                ownerId = currentUserId,
                imageUris = imageUris,
                maxAllowed = Constants.MAX_ITEM_IMAGES,
                onUploaded = onUploaded
            )
        }
    )

    internal fun createItemWithImageLoader(
        title: String,
        description: String,
        category: ItemCategory,
        type: ItemType,
        location: CampusLocation,
        reportedDate: Long,
        uploadImages: suspend (ownerId: String) -> List<ItemImage>
    ): Flow<Resource<Item>> = createItemWithTrackedImageLoader(
        title = title,
        description = description,
        category = category,
        type = type,
        location = location,
        reportedDate = reportedDate,
        uploadImages = { ownerId, onUploaded ->
            val result = uploadImages(ownerId)
            result.forEach(onUploaded)
            result
        }
    )

    internal fun createItemWithTrackedImageLoader(
        title: String,
        description: String,
        category: ItemCategory,
        type: ItemType,
        location: CampusLocation,
        reportedDate: Long,
        uploadImages: suspend (ownerId: String, onUploaded: (ItemImage) -> Unit) -> List<ItemImage>
    ): Flow<Resource<Item>> = flow {
        emit(Resource.Loading)
        val uploadedSoFar = mutableListOf<ItemImage>()
        var firestorePersisted = false
        try {
            val currentUserId = authSource.currentUserId
                ?: throw IllegalStateException("You must be signed in to submit a report.")

            val uploadedImages = uploadImages(currentUserId) { image ->
                uploadedSoFar.add(image)
            }
            if (uploadedImages.size > Constants.MAX_ITEM_IMAGES) {
                throw IllegalArgumentException("At most ${Constants.MAX_ITEM_IMAGES} photos can be attached to a report.")
            }

            // Generate the canonical Firestore document ID once so Room and Firestore
            // always share the exact same itemId (prevents duplicate rows on sync).
            val canonicalId = firestoreSource.generateItemId()
            val now = System.currentTimeMillis()

            val newItem = Item(
                itemId = canonicalId,
                ownerId = currentUserId,
                title = title.trim(),
                description = description.trim(),
                category = category,
                type = type,
                images = uploadedImages,
                location = location,
                reportedDate = reportedDate,
                status = ItemStatus.ACTIVE,
                createdAt = now,
                updatedAt = now
            )

            // Persist to Firestore first so one submission creates one report and errors surface.
            // If Firestore creation fails after upload, roll back uploaded files to avoid orphans.
            val persistedItem = firestoreSource.createItem(newItem)
            firestorePersisted = true

            // Cache the persisted item in Room using the identical Firestore itemId.
            itemDao.insertItem(ItemEntityMapper.fromDomain(persistedItem))

            // Trigger AI matching & REPORT_PUBLISHED milestone asynchronously/safely with durable retry queue.
            syncItemLifecycle(persistedItem.itemId, "CREATED")

            emit(Resource.Success(persistedItem))
        } catch (e: Exception) {
            if (!firestorePersisted && uploadedSoFar.isNotEmpty()) {
                rollbackUploadedImages(uploadedSoFar)
            }
            if (e is kotlinx.coroutines.CancellationException) throw e
            emit(Resource.Error(e.localizedMessage ?: "Failed to submit item report.", e))
        }
    }

    override fun getItemById(itemId: String): Flow<Resource<Item>> = flow {
        emit(Resource.Loading)
        try {
            // First check local Room cache for fast response
            val localEntity = itemDao.getItemById(itemId).firstOrNull()
            if (localEntity != null) {
                emit(Resource.Success(ItemEntityMapper.toDomain(localEntity)))
            }

            // Distinguish remote deletion (null response) from offline/network error.
            var remoteFetchSucceeded = false
            val remoteItem = try {
                firestoreSource.getItemById(itemId).also { remoteFetchSucceeded = true }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                null
            }

            if (remoteItem != null) {
                itemDao.insertItem(ItemEntityMapper.fromDomain(remoteItem))
                emit(Resource.Success(remoteItem))
            } else if (remoteFetchSucceeded) {
                // Report was deleted remotely -> reconcile Room cache immediately.
                itemDao.deleteItemById(itemId)
                emit(Resource.Error("Report not found or was deleted."))
            } else if (localEntity == null) {
                emit(Resource.Error("Report not found."))
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            val localEntity = itemDao.getItemById(itemId).firstOrNull()
            if (localEntity == null) {
                emit(Resource.Error(e.localizedMessage ?: "Failed to load report details.", e))
            }
        }
    }

    override fun getMyReports(ownerId: String): Flow<Resource<List<Item>>> = flow {
        emit(Resource.Loading)
        try {
            val localEntities = itemDao.getUserItems(ownerId).firstOrNull() ?: emptyList()
            val localItems = localEntities.map { ItemEntityMapper.toDomain(it) }
            if (localItems.isNotEmpty()) {
                emit(Resource.Success(localItems))
            }

            runCatching {
                val remoteItems = firestoreSource.getMyReports(ownerId)
                reconcileUserItemsInRoom(ownerId, remoteItems)
                val updatedEntities = itemDao.getUserItems(ownerId).firstOrNull() ?: emptyList()
                emit(Resource.Success(updatedEntities.map { ItemEntityMapper.toDomain(it) }))
            }.onFailure { err ->
                if (err is kotlinx.coroutines.CancellationException) throw err
                if (localItems.isEmpty()) {
                    emit(
                        Resource.Error(
                            err.localizedMessage ?: "Failed to retrieve your reports.",
                            err
                        )
                    )
                }
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            emit(Resource.Error(e.localizedMessage ?: "Failed to retrieve your reports.", e))
        }
    }

    override fun updateItem(
        itemId: String,
        title: String,
        description: String,
        category: ItemCategory,
        location: CampusLocation,
        reportedDate: Long
    ): Flow<Resource<Item>> = flow {
        emit(Resource.Loading)
        try {
            val currentUserId = authSource.currentUserId
                ?: throw IllegalStateException("You must be signed in to modify a report.")

            // 1. Check local Room cache to preserve immutable fields (type, images, status, createdAt)
            val localEntity = itemDao.getItemById(itemId).firstOrNull()
            val existing = localEntity?.let { ItemEntityMapper.toDomain(it) }
                ?: runCatching { firestoreSource.getItemById(itemId) }.getOrNull()

            val remoteUpdated = firestoreSource.updateItem(
                itemId = itemId,
                ownerId = existing?.ownerId ?: currentUserId,
                title = title,
                description = description,
                category = category,
                location = location,
                reportedDate = reportedDate
            )

            val updated = existing?.copy(
                title = remoteUpdated.title,
                description = remoteUpdated.description,
                category = remoteUpdated.category,
                location = remoteUpdated.location,
                reportedDate = reportedDate,
                updatedAt = System.currentTimeMillis()
            ) ?: remoteUpdated.copy(reportedDate = reportedDate)

            // 2. Update Room cache with the persisted fields
            itemDao.insertItem(ItemEntityMapper.fromDomain(updated))
            syncItemLifecycle(itemId, "UPDATED")

            emit(Resource.Success(updated))
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            emit(Resource.Error(e.localizedMessage ?: "Failed to update report.", e))
        }
    }

    override fun updateItemWithImages(
        itemId: String,
        title: String,
        description: String,
        category: ItemCategory,
        location: CampusLocation,
        reportedDate: Long,
        retainedImages: List<ItemImage>,
        newImageUris: List<Uri>
    ): Flow<Resource<Item>> = updateItemWithTrackedImageLoader(
        itemId = itemId,
        title = title,
        description = description,
        category = category,
        location = location,
        reportedDate = reportedDate,
        retainedImages = retainedImages,
        uploadNewImages = { ownerId, onUploaded ->
            val maxNewSlots = (Constants.MAX_ITEM_IMAGES - retainedImages.size).coerceAtLeast(0)
            uploadItemImagesTracked(
                ownerId = ownerId,
                imageUris = newImageUris,
                maxAllowed = maxNewSlots,
                onUploaded = onUploaded
            )
        }
    )

    internal fun updateItemWithImageLoader(
        itemId: String,
        title: String,
        description: String,
        category: ItemCategory,
        location: CampusLocation,
        reportedDate: Long,
        retainedImages: List<ItemImage>,
        uploadNewImages: suspend (ownerId: String) -> List<ItemImage>
    ): Flow<Resource<Item>> = updateItemWithTrackedImageLoader(
        itemId = itemId,
        title = title,
        description = description,
        category = category,
        location = location,
        reportedDate = reportedDate,
        retainedImages = retainedImages,
        uploadNewImages = { ownerId, onUploaded ->
            val result = uploadNewImages(ownerId)
            result.forEach(onUploaded)
            result
        }
    )

    internal fun updateItemWithTrackedImageLoader(
        itemId: String,
        title: String,
        description: String,
        category: ItemCategory,
        location: CampusLocation,
        reportedDate: Long,
        retainedImages: List<ItemImage>,
        uploadNewImages: suspend (ownerId: String, onUploaded: (ItemImage) -> Unit) -> List<ItemImage>
    ): Flow<Resource<Item>> = flow {
        emit(Resource.Loading)
        val uploadedNewImages = mutableListOf<ItemImage>()
        var firestorePersisted = false
        try {
            val currentUserId = authSource.currentUserId
                ?: throw IllegalStateException("You must be signed in to modify a report.")

            if (retainedImages.size > Constants.MAX_ITEM_IMAGES) {
                throw IllegalArgumentException("At most ${Constants.MAX_ITEM_IMAGES} photos can be attached to a report.")
            }

            val localEntity = itemDao.getItemById(itemId).firstOrNull()
            val existing = runCatching { firestoreSource.getItemById(itemId) }.getOrNull()
                ?: localEntity?.let { ItemEntityMapper.toDomain(it) }
            val existingImages = existing?.images.orEmpty()

            val uploaded = uploadNewImages(existing?.ownerId ?: currentUserId) { image ->
                uploadedNewImages.add(image)
            }
            if (uploadedNewImages.isEmpty() && uploaded.isNotEmpty()) {
                uploadedNewImages.addAll(uploaded)
            }

            val finalImages = (retainedImages + uploadedNewImages).distinctBy { it.stableKey }
            if (finalImages.size > Constants.MAX_ITEM_IMAGES) {
                throw IllegalArgumentException("At most ${Constants.MAX_ITEM_IMAGES} photos can be attached to a report.")
            }

            val remoteUpdated = firestoreSource.updateItemWithImages(
                itemId = itemId,
                ownerId = existing?.ownerId ?: currentUserId,
                title = title,
                description = description,
                category = category,
                location = location,
                reportedDate = reportedDate,
                updatedImages = finalImages
            )
            firestorePersisted = true

            // Safely delete images that were removed or replaced once Firestore update succeeds.
            val finalKeys = finalImages.map { it.stableKey }.filter { it.isNotBlank() }.toSet()
            for (oldImage in existingImages) {
                if (oldImage.stableKey.isNotBlank() && oldImage.stableKey !in finalKeys) {
                    runCatching { deleteRemoteImage(oldImage) }
                }
            }

            val updated = existing?.copy(
                title = remoteUpdated.title,
                description = remoteUpdated.description,
                category = remoteUpdated.category,
                location = remoteUpdated.location,
                reportedDate = reportedDate,
                images = finalImages,
                updatedAt = System.currentTimeMillis()
            ) ?: remoteUpdated.copy(reportedDate = reportedDate, images = finalImages)

            itemDao.insertItem(ItemEntityMapper.fromDomain(updated))
            syncItemLifecycle(itemId, "UPDATED")
            emit(Resource.Success(updated))
        } catch (e: Exception) {
            if (!firestorePersisted && uploadedNewImages.isNotEmpty()) {
                rollbackUploadedImages(uploadedNewImages)
            }
            if (e is kotlinx.coroutines.CancellationException) throw e
            emit(Resource.Error(e.localizedMessage ?: "Failed to update report images.", e))
        }
    }

    override fun markItemAsRecovered(itemId: String): Flow<Resource<Unit>> = flow {
        emit(Resource.Loading)
        try {
            val currentUserId = authSource.currentUserId
                ?: throw IllegalStateException("You must be signed in.")

            val cached = itemDao.getItemById(itemId).firstOrNull()
            val currentItem = runCatching { firestoreSource.getItemById(itemId) }.getOrNull()
                ?: cached?.let { ItemEntityMapper.toDomain(it) }

            if (currentItem != null) {
                if (currentItem.status == ItemStatus.CLAIM_PENDING) {
                    throw IllegalStateException(
                        "This report has an active verification claim. Complete or reject the claim from Claim Details instead."
                    )
                }
                if (!currentItem.status.canClientTransitionTo(ItemStatus.RECOVERED)) {
                    throw IllegalStateException(
                        "Report cannot be marked recovered from ${currentItem.status.name} status."
                    )
                }
            }

            firestoreSource.markItemAsRecovered(itemId, currentUserId)

            if (cached != null) {
                itemDao.insertItem(cached.copy(status = ItemStatus.RECOVERED.name, updatedAt = System.currentTimeMillis()))
            }

            syncItemLifecycle(itemId, "STATUS_CHANGED")

            emit(Resource.Success(Unit))
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            emit(Resource.Error(e.localizedMessage ?: "Failed to mark item as recovered.", e))
        }
    }

    override fun deleteItem(itemId: String): Flow<Resource<Unit>> = flow {
        emit(Resource.Loading)
        try {
            val currentUserId = authSource.currentUserId
                ?: throw IllegalStateException("You must be signed in.")

            val cachedImages = itemDao.getItemById(itemId).firstOrNull()
                ?.let { ItemEntityMapper.toDomain(it).images }
                .orEmpty()

            val remoteImages = if (functionClient != null) {
                val existingRemoteImages = runCatching {
                    firestoreSource.getItemById(itemId)?.images.orEmpty()
                }.getOrDefault(emptyList())
                functionClient.postMap(
                    "api/items/cleanup",
                    mapOf("itemId" to itemId)
                )
                existingRemoteImages
            } else {
                firestoreSource.deleteItem(itemId, currentUserId)
            }

            itemDao.deleteItemById(itemId)
            clearQueuedItemOperations(itemId)

            val imagesToDelete = (remoteImages + cachedImages)
                .distinctBy { it.stableKey }
                .filter { it.fileId.isNotBlank() || it.storagePath.isNotBlank() }

            for (image in imagesToDelete) {
                runCatching { deleteRemoteImage(image) }
            }

            emit(Resource.Success(Unit))
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            emit(Resource.Error(e.localizedMessage ?: "Failed to delete report.", e))
        }
    }

    override fun getFeedItems(forceRefresh: Boolean): Flow<Resource<List<Item>>> = flow {
        emit(Resource.Loading)

        // Read local cache first
        val cachedEntities = itemDao.getAllItems().firstOrNull() ?: emptyList()
        if (cachedEntities.isNotEmpty()) {
            emit(Resource.Success(cachedEntities.map { ItemEntityMapper.toDomain(it) }))
        }

        // Fetch from Firestore if cache empty or refresh requested
        if (cachedEntities.isEmpty() || forceRefresh) {
            try {
                val pageLimit = 30
                val remoteItems = firestoreSource.getFeedPage(limit = pageLimit.toLong())
                reconcileFeedWindowInRoom(remoteItems, pageLimit)
                emit(Resource.Success(remoteItems))
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                // If offline and have cache, keep showing cache without failing
                if (cachedEntities.isEmpty()) {
                    emit(Resource.Error(e.localizedMessage ?: "Failed to refresh feed.", e))
                }
            }
        }
    }

    override fun observeRemoteFeedSync(pageSize: Int): Flow<Resource<FeedPageInfo>> = flow {
        emit(Resource.Loading)
        try {
            firestoreSource.observeRecentFeedItems(limit = pageSize.toLong()).collect { remoteItems ->
                reconcileFeedWindowInRoom(remoteItems, pageSize)
                emit(
                    Resource.Success(
                        FeedPageInfo(
                            hasMore = remoteItems.size >= pageSize,
                            oldestReportedDate = remoteItems.minOfOrNull { it.reportedDate }
                        )
                    )
                )
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            emit(Resource.Error(e.localizedMessage ?: "Live feed sync paused.", e))
        }
    }

    override fun loadMoreFeedItems(lastReportedDate: Long, pageSize: Int): Flow<Resource<FeedPageInfo>> = flow {
        emit(Resource.Loading)
        try {
            val olderItems = firestoreSource.getFeedPage(
                limit = pageSize.toLong(),
                lastReportedDate = lastReportedDate
            )
            if (olderItems.isNotEmpty()) {
                itemDao.insertItems(olderItems.map { ItemEntityMapper.fromDomain(it) })
            }
            emit(
                Resource.Success(
                    FeedPageInfo(
                        hasMore = olderItems.size >= pageSize,
                        oldestReportedDate = olderItems.minOfOrNull { it.reportedDate } ?: lastReportedDate
                    )
                )
            )
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            emit(Resource.Error(e.localizedMessage ?: "Failed to load more items.", e))
        }
    }

    private suspend fun reconcileUserItemsInRoom(ownerId: String, remoteItems: List<Item>) {
        val remoteIds = remoteItems.map { it.itemId }.toSet()
        val existingIds = itemDao.getUserItemIds(ownerId)
        val staleIds = existingIds.filterNot { it in remoteIds }
        deleteIdsInChunks(staleIds)
        if (remoteItems.isNotEmpty()) {
            itemDao.insertItems(remoteItems.map { ItemEntityMapper.fromDomain(it) })
        }
    }

    private suspend fun reconcileFeedWindowInRoom(remoteItems: List<Item>, pageLimit: Int) {
        val remoteIds = remoteItems.map { it.itemId }.toSet()
        val existingIdsToCheck = if (remoteItems.size < pageLimit) {
            itemDao.getAllItemIds()
        } else {
            val minDate = remoteItems.minOf { it.reportedDate }
            itemDao.getItemIdsNewerThan(minDate)
        }
        val staleIds = existingIdsToCheck.filterNot { it in remoteIds }
        deleteIdsInChunks(staleIds)
        if (remoteItems.isNotEmpty()) {
            itemDao.insertItems(remoteItems.map { ItemEntityMapper.fromDomain(it) })
        }
    }

    private suspend fun deleteIdsInChunks(ids: List<String>) {
        if (ids.isEmpty()) return
        for (chunk in ids.chunked(400)) {
            itemDao.deleteItemsByIds(chunk)
        }
    }

    override fun searchFeedItems(
        query: String,
        type: ItemType?,
        category: ItemCategory?,
        locationId: String?,
        status: ItemStatus?,
        startDateMillis: Long?,
        endDateExclusiveMillis: Long?
    ): Flow<List<Item>> {
        return itemDao.searchAndFilterItems(
            query = query.trim(),
            type = type?.name,
            category = category?.name,
            locationId = locationId,
            status = status?.name,
            startDateMillis = startDateMillis,
            endDateExclusiveMillis = endDateExclusiveMillis
        ).map { entities ->
            entities.map { ItemEntityMapper.toDomain(it) }
        }
    }

    override suspend fun uploadItemImage(ownerId: String, imageUri: Uri): ItemImage {
        val appContext = context
            ?: throw IllegalStateException("Application context unavailable for image upload.")
        return imageKitClient?.uploadImage(
            context = appContext,
            imageUri = imageUri,
            purpose = Constants.WORKER_PURPOSE_ITEM
        ) ?: storageSource.uploadItemImage(appContext, ownerId, imageUri)
    }

    private suspend fun uploadItemImagesTracked(
        ownerId: String,
        imageUris: List<Uri>,
        maxAllowed: Int,
        onUploaded: (ItemImage) -> Unit
    ): List<ItemImage> {
        if (imageUris.isEmpty()) return emptyList()
        if (imageUris.size > maxAllowed) {
            throw IllegalArgumentException(
                "At most ${Constants.MAX_ITEM_IMAGES} photos can be attached to a report."
            )
        }
        val uploaded = mutableListOf<ItemImage>()
        for (uri in imageUris) {
            val itemImage = uploadItemImage(ownerId, uri)
            uploaded.add(itemImage)
            onUploaded(itemImage)
        }
        return uploaded
    }

    private suspend fun deleteRemoteImage(image: ItemImage) {
        if (image.fileId.isNotBlank() && imageKitClient != null) {
            imageKitClient.deleteImage(
                fileId = image.fileId,
                purpose = Constants.WORKER_PURPOSE_ITEM,
                ignoreNotFound = true
            )
        } else if (image.storagePath.isNotBlank()) {
            storageSource.deleteImageByPath(image.storagePath)
        }
    }

    private suspend fun rollbackUploadedImages(images: List<ItemImage>) {
        withContext(NonCancellable) {
            for (image in images) {
                if (image.fileId.isNotBlank() || image.storagePath.isNotBlank()) {
                    runCatching { deleteRemoteImage(image) }
                }
            }
        }
    }

    override suspend fun deleteUserReportsAndImages(ownerId: String) {
        val cleanOwnerId = ownerId.trim()
        require(cleanOwnerId.isNotEmpty()) {
            "Owner ID cannot be empty."
        }
        val signedInUid = authSource.currentUserId?.trim()
        if (signedInUid != cleanOwnerId) {
            throw IllegalStateException("You can only delete your own reports and images.")
        }

        // STEP 1: Collect report image metadata BEFORE deleting Firestore docs so ImageKit fileIds
        // are still available if ImageKit cleanup fails and account deletion must abort safely.
        val imagesBeforeFirestoreDelete = firestoreSource.collectUserReportImages(cleanOwnerId)

        // STEP 2: Strictly delete owned ImageKit-backed report images while Firebase Auth token and
        // metadata remain intact; abort before deleting Firestore/Auth if any deletion fails.
        if (imageKitClient != null) {
            val ownedImageKitFileIds = imagesBeforeFirestoreDelete
                .filter { isOwnedMediaPath(it.storagePath, cleanOwnerId, Constants.WORKER_PURPOSE_ITEM) }
                .mapNotNull { it.fileId.trim().takeIf { id -> id.isNotEmpty() } }
                .distinct()
            for (fileId in ownedImageKitFileIds) {
                imageKitClient.deleteImage(
                    fileId = fileId,
                    purpose = Constants.WORKER_PURPOSE_ITEM,
                    ignoreNotFound = true
                )
            }
        }

        // STEP 3: Delete Firestore reports for this user.
        val deletedDocImages = firestoreSource.deleteUserReports(cleanOwnerId)
        val allImages = (imagesBeforeFirestoreDelete + deletedDocImages).distinctBy { it.stableKey }

        // STEP 4: Clean up any owned legacy Firebase Storage objects (blank fileId) safely.
        for (image in allImages) {
            if (
                image.fileId.isBlank() &&
                image.storagePath.isNotBlank() &&
                isOwnedMediaPath(image.storagePath, cleanOwnerId)
            ) {
                runCatching { storageSource.deleteImageByPath(image.storagePath) }
            }
        }
        runCatching { storageSource.deleteUserImages(cleanOwnerId) }

        // STEP 5: Delete only this student's local Room reports.
        itemDao.deleteItemsByOwnerId(cleanOwnerId)
    }

    override suspend fun reconcilePendingMatchSyncs(): Int {
        val client = functionClient ?: return 0
        if (authSource.currentUserId.isNullOrBlank()) return 0
        val entries = pendingMatchQueue.snapshot()
        var reconciled = 0
        for (raw in entries) {
            val parts = raw.split('|')
            if (parts.size < 2) {
                pendingMatchQueue.remove(raw)
                continue
            }
            val op = parts[0]
            val targetId = parts[1]
            val ok = try {
                when (op) {
                    "PROCESS" -> {
                        val ev = parts.getOrElse(2) { "UPDATED" }
                        client.postMap(
                            "api/matches/process",
                            mapOf("itemId" to targetId, "event" to ev)
                        )
                        true
                    }
                    "CLEANUP" -> {
                        client.postMap("api/items/cleanup", mapOf("itemId" to targetId))
                        true
                    }
                    else -> false
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                false
            }
            if (ok) {
                pendingMatchQueue.remove(raw)
                reconciled++
            }
        }
        return reconciled
    }

    internal fun pendingMatchSyncCount(): Int = pendingMatchQueue.size()

    internal fun clearPendingMatchSyncs() {
        pendingMatchQueue.clear()
    }

    private suspend fun syncItemLifecycle(itemId: String, event: String) {
        val client = functionClient ?: return
        val cleanId = itemId.trim()
        if (cleanId.isEmpty()) return
        try {
            client.postMap(
                "api/matches/process",
                mapOf("itemId" to cleanId, "event" to event)
            )
            clearQueuedProcessOperations(cleanId)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            pendingMatchQueue.enqueue("PROCESS|$cleanId|$event")
        }
    }

    private fun clearQueuedProcessOperations(itemId: String) {
        for (entry in pendingMatchQueue.snapshot()) {
            if (entry.startsWith("PROCESS|$itemId|")) {
                pendingMatchQueue.remove(entry)
            }
        }
    }

    private fun clearQueuedItemOperations(itemId: String) {
        for (entry in pendingMatchQueue.snapshot()) {
            if (entry.startsWith("PROCESS|$itemId|") || entry == "CLEANUP|$itemId") {
                pendingMatchQueue.remove(entry)
            }
        }
    }
}
