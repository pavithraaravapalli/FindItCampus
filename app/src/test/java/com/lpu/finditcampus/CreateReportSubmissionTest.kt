package com.lpu.finditcampus

import android.net.Uri
import com.lpu.finditcampus.core.common.Resource
import com.lpu.finditcampus.data.local.dao.ItemDao
import com.lpu.finditcampus.data.local.entity.ItemEntity
import com.lpu.finditcampus.data.local.mapper.ItemEntityMapper
import com.lpu.finditcampus.data.remote.FirebaseAuthSource
import com.lpu.finditcampus.data.remote.FirebaseStorageSource
import com.lpu.finditcampus.data.remote.FirestoreItemSource
import com.lpu.finditcampus.data.remote.ImageKitWorkerClient
import com.lpu.finditcampus.data.repository.ItemRepositoryImpl
import com.lpu.finditcampus.domain.model.CampusLocation
import com.lpu.finditcampus.domain.model.Item
import com.lpu.finditcampus.domain.model.ItemCategory
import com.lpu.finditcampus.domain.model.ItemImage
import com.lpu.finditcampus.domain.model.ItemStatus
import com.lpu.finditcampus.domain.model.ItemType
import com.lpu.finditcampus.domain.repository.ItemRepository
import com.lpu.finditcampus.presentation.item.create.CreateReportViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CreateReportSubmissionTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setup() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun testRepeatedSubmitCallsWhileLoadingCreateOnlyOneSubmission() = runTest {
        var createCalls = 0
        val gate = CompletableDeferred<Unit>()
        val repository = object : StubItemRepository() {
            override fun createItem(
                title: String,
                description: String,
                category: ItemCategory,
                type: ItemType,
                location: CampusLocation,
                reportedDate: Long,
                imageUri: Uri?
            ): Flow<Resource<Item>> = flow {
                createCalls++
                emit(Resource.Loading)
                gate.await()
                emit(Resource.Success(Item(itemId = "doc_123", title = title)))
            }
        }

        val viewModel = CreateReportViewModel(repository)
        viewModel.onTitleChange("Lost Calculator")
        viewModel.onDescriptionChange("Casio fx-991EX black calculator left in lab")

        // Rapid double-tap before coroutine completes
        viewModel.submitReport()
        assertTrue(viewModel.uiState.value.isLoading)
        viewModel.submitReport()
        viewModel.submitReport()

        advanceUntilIdle()
        assertEquals(1, createCalls)
        assertTrue(viewModel.uiState.value.isLoading)

        gate.complete(Unit)
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.isLoading)
        assertTrue(viewModel.uiState.value.isSubmittedSuccessfully)

        // Calling submitReport again after completion must remain blocked
        viewModel.submitReport()
        advanceUntilIdle()
        assertEquals(1, createCalls)
    }

    @Test
    fun testFailedSubmissionRestoresSubmitButtonAndShowsError() = runTest {
        val emissionFlow = MutableSharedFlow<Resource<Item>>()
        var createCalls = 0
        val repository = object : StubItemRepository() {
            override fun createItem(
                title: String,
                description: String,
                category: ItemCategory,
                type: ItemType,
                location: CampusLocation,
                reportedDate: Long,
                imageUri: Uri?
            ): Flow<Resource<Item>> {
                createCalls++
                return emissionFlow
            }
        }

        val viewModel = CreateReportViewModel(repository)
        viewModel.onTitleChange("Black Wallet")
        viewModel.onDescriptionChange("Leather wallet lost near library entrance")

        viewModel.submitReport()
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.isLoading)

        emissionFlow.emit(Resource.Error("Network unavailable"))
        advanceUntilIdle()

        assertFalse(viewModel.uiState.value.isLoading)
        assertFalse(viewModel.uiState.value.isSubmittedSuccessfully)
        assertEquals("Network unavailable", viewModel.uiState.value.generalError)

        // User can retry after failure
        viewModel.submitReport()
        advanceUntilIdle()
        assertEquals(2, createCalls)
    }

    @Test
    fun testRepositoryCreateItemUsesSingleCanonicalIdInFirestoreAndRoom() = runBlocking {
        val fakeDao = InMemoryItemDao()
        val authSource = object : FirebaseAuthSource(null, null) {
            override val currentUserId: String? = "student_1"
        }
        val firestoreCreatedIds = mutableListOf<String>()
        val firestoreSource = object : FirestoreItemSource(null) {
            override fun generateItemId(): String = "canonical_firestore_id"
            override suspend fun createItem(item: Item): Item {
                firestoreCreatedIds.add(item.itemId)
                return item
            }
        }
        val storageSource = FirebaseStorageSource(null)
        val repository = ItemRepositoryImpl(
            context = null,
            authSource = authSource,
            firestoreSource = firestoreSource,
            storageSource = storageSource,
            itemDao = fakeDao
        )

        val results = repository.createItem(
            title = "Blue Water Bottle",
            description = "Insulated bottle left in Block 34",
            category = ItemCategory.OTHER,
            type = ItemType.LOST,
            location = CampusLocation("loc_1", "Block 34", "Academic"),
            reportedDate = 1700000000000L,
            imageUri = null
        ).toList()

        assertTrue(results.last() is Resource.Success)
        val created = (results.last() as Resource.Success).data
        assertEquals("canonical_firestore_id", created.itemId)
        assertEquals(listOf("canonical_firestore_id"), firestoreCreatedIds)

        // Simulate subsequent Firestore sync returning the same canonical document
        fakeDao.insertItems(
            listOf(
                fakeDao.storedItems.value.first().copy(title = "Blue Water Bottle")
            )
        )
        assertEquals(1, fakeDao.storedItems.value.size)
        assertEquals("canonical_firestore_id", fakeDao.storedItems.value.first().itemId)
    }

    @Test
    fun testRepositoryCreateItemFailureDoesNotInsertPhantomRoomRecord() = runBlocking {
        val fakeDao = InMemoryItemDao()
        val authSource = object : FirebaseAuthSource(null, null) {
            override val currentUserId: String? = "student_1"
        }
        val firestoreSource = object : FirestoreItemSource(null) {
            override fun generateItemId(): String = "canonical_id_2"
            override suspend fun createItem(item: Item): Item {
                throw IllegalStateException("Firestore write failed")
            }
        }
        val repository = ItemRepositoryImpl(
            context = null,
            authSource = authSource,
            firestoreSource = firestoreSource,
            storageSource = FirebaseStorageSource(null),
            itemDao = fakeDao
        )

        val results = repository.createItem(
            title = "Lost Keys",
            description = "Hostel keys with blue tag",
            category = ItemCategory.KEYS,
            type = ItemType.LOST,
            location = CampusLocation("loc_1", "BH-1", "Hostels"),
            reportedDate = 1700000000000L,
            imageUri = null
        ).toList()

        assertTrue(results.last() is Resource.Error)
        assertEquals("Firestore write failed", (results.last() as Resource.Error).message)
        assertTrue(fakeDao.storedItems.value.isEmpty())
    }

    @Test
    fun testRepositoryCreateItemRollsBackUploadedImageWhenFirestoreFails() = runBlocking {
        val fakeDao = InMemoryItemDao()
        val authSource = object : FirebaseAuthSource(null, null) {
            override val currentUserId: String? = "student_1"
        }
        val firestoreSource = object : FirestoreItemSource(null) {
            override fun generateItemId(): String = "canonical_rollback_1"
            override suspend fun createItem(item: Item): Item {
                throw IllegalStateException("Firestore write rejected")
            }
        }
        val deletedStoragePaths = mutableListOf<String>()
        val storageSource = object : FirebaseStorageSource(null) {
            override suspend fun deleteImageByPath(storagePath: String) {
                deletedStoragePaths.add(storagePath)
            }
        }
        val repository = ItemRepositoryImpl(
            context = null,
            authSource = authSource,
            firestoreSource = firestoreSource,
            storageSource = storageSource,
            itemDao = fakeDao
        )

        val results = repository.createItemWithImageLoader(
            title = "Wallet",
            description = "Brown leather wallet",
            category = ItemCategory.WALLETS,
            type = ItemType.LOST,
            location = CampusLocation("loc_1", "BH-1", "Hostels"),
            reportedDate = 1700000000000L,
            uploadImages = {
                listOf(
                    ItemImage(
                        url = "https://storage.example/item_images/student_1/pic.jpg",
                        storagePath = "item_images/student_1/pic.jpg"
                    )
                )
            }
        ).toList()

        assertTrue(results.last() is Resource.Error)
        assertEquals(listOf("item_images/student_1/pic.jpg"), deletedStoragePaths)
        assertTrue(fakeDao.storedItems.value.isEmpty())
    }

    @Test
    fun testRepositoryCreateMultipleImageKitImagesAndPartialRollbackOnFailure() = runBlocking {
        val fakeDao = InMemoryItemDao()
        val authSource = object : FirebaseAuthSource(null, null) {
            override val currentUserId: String? = "student_1"
        }
        var failFirestore = false
        var persistedItem: Item? = null
        val firestoreSource = object : FirestoreItemSource(null) {
            override fun generateItemId(): String = "canonical_multi_1"
            override suspend fun createItem(item: Item): Item {
                if (failFirestore) throw IllegalStateException("Firestore write failed")
                persistedItem = item
                return item
            }
        }
        val deletedImageKitCalls = mutableListOf<Pair<String, String?>>()
        val imageKitClient = object : ImageKitWorkerClient(auth = null) {
            override suspend fun deleteImage(
                fileId: String,
                purpose: String?,
                ignoreNotFound: Boolean
            ): Boolean {
                deletedImageKitCalls.add(fileId to purpose)
                return true
            }
        }
        val repository = ItemRepositoryImpl(
            context = null,
            authSource = authSource,
            firestoreSource = firestoreSource,
            storageSource = FirebaseStorageSource(null),
            itemDao = fakeDao,
            imageKitClient = imageKitClient
        )

        val img1 = ItemImage("https://ik.imagekit.io/c/item_images/student_1/1.jpg", "/item_images/student_1/1.jpg", "ik_1")
        val img2 = ItemImage("https://ik.imagekit.io/c/item_images/student_1/2.jpg", "/item_images/student_1/2.jpg", "ik_2")

        // 1. Multi-image success persists both fileIds in Firestore & Room
        val okRes = repository.createItemWithTrackedImageLoader(
            title = "Camera",
            description = "Black DSLR camera",
            category = ItemCategory.ELECTRONICS,
            type = ItemType.FOUND,
            location = CampusLocation("loc_1", "Block 34", "Academic"),
            reportedDate = 1700000000000L,
            uploadImages = { _, onUploaded ->
                onUploaded(img1)
                onUploaded(img2)
                listOf(img1, img2)
            }
        ).toList().last()
        assertTrue(okRes is Resource.Success)
        assertEquals(listOf(img1, img2), persistedItem?.images)
        assertEquals(listOf(img1, img2), ItemEntityMapper.toDomain(fakeDao.storedItems.value.first()).images)
        assertTrue(deletedImageKitCalls.isEmpty())

        // 2. Partial upload failure (photo 2 fails) rolls back photo 1 via ImageKit deleteImage
        val partialErr = repository.createItemWithTrackedImageLoader(
            title = "Camera",
            description = "Black DSLR camera",
            category = ItemCategory.ELECTRONICS,
            type = ItemType.FOUND,
            location = CampusLocation("loc_1", "Block 34", "Academic"),
            reportedDate = 1700000000000L,
            uploadImages = { _, onUploaded ->
                onUploaded(img1.copy(fileId = "ik_partial_1"))
                throw java.io.IOException("Simulated upload failure on photo 2")
            }
        ).toList().last()
        assertTrue(partialErr is Resource.Error)
        assertEquals(listOf("ik_partial_1" to "item"), deletedImageKitCalls)

        // 3. Firestore write failure rolls back all uploaded ImageKit files
        deletedImageKitCalls.clear()
        failFirestore = true
        val firestoreErr = repository.createItemWithTrackedImageLoader(
            title = "Camera",
            description = "Black DSLR camera",
            category = ItemCategory.ELECTRONICS,
            type = ItemType.FOUND,
            location = CampusLocation("loc_1", "Block 34", "Academic"),
            reportedDate = 1700000000000L,
            uploadImages = { _, onUploaded ->
                val f1 = img1.copy(fileId = "ik_fs_1")
                val f2 = img2.copy(fileId = "ik_fs_2")
                onUploaded(f1)
                onUploaded(f2)
                listOf(f1, f2)
            }
        ).toList().last()
        assertTrue(firestoreErr is Resource.Error)
        assertEquals(listOf("ik_fs_1" to "item", "ik_fs_2" to "item"), deletedImageKitCalls)
    }

    @Test
    fun testDeleteUserReportsAndImagesAbortsBeforeFirestoreWhenImageKitFails() = runBlocking {
        val fakeDao = InMemoryItemDao()
        val ikImage = ItemImage("https://ik.imagekit.io/c/item_images/u1/1.jpg", "/item_images/u1/1.jpg", "ik_rpt_1")
        val legacyImage = ItemImage("https://storage.googleapis.com/old.jpg", "item_images/u1/legacy.jpg", "")
        fakeDao.insertItem(
            ItemEntityMapper.fromDomain(
                Item(
                    itemId = "r1",
                    ownerId = "u1",
                    title = "Bag",
                    description = "Red bag",
                    category = ItemCategory.BAGS,
                    type = ItemType.LOST,
                    images = listOf(ikImage, legacyImage),
                    location = CampusLocation("loc_1", "Block 1", "Academic"),
                    reportedDate = 1700000000000L
                )
            )
        )

        var firestoreDeleted = false
        var failImageKitDelete = true
        val deletedFileIds = mutableListOf<String>()
        val deletedLegacyPaths = mutableListOf<String>()

        val firestoreSource = object : FirestoreItemSource(null) {
            override suspend fun collectUserReportImages(ownerId: String): List<ItemImage> =
                listOf(ikImage, legacyImage)

            override suspend fun deleteUserReports(ownerId: String): List<ItemImage> {
                firestoreDeleted = true
                return listOf(ikImage, legacyImage)
            }
        }
        val imageKitClient = object : ImageKitWorkerClient(auth = null) {
            override suspend fun deleteImage(
                fileId: String,
                purpose: String?,
                ignoreNotFound: Boolean
            ): Boolean {
                if (failImageKitDelete) throw java.io.IOException("ImageKit network unreachable")
                deletedFileIds.add(fileId)
                return true
            }
        }
        val storageSource = object : FirebaseStorageSource(null) {
            override suspend fun deleteImageByPath(storagePath: String) {
                deletedLegacyPaths.add(storagePath)
            }

            override suspend fun deleteUserImages(ownerId: String) {}
        }

        val repo = ItemRepositoryImpl(
            context = null,
            authSource = object : FirebaseAuthSource(null, null) {
                override val currentUserId: String? = "u1"
            },
            firestoreSource = firestoreSource,
            storageSource = storageSource,
            itemDao = fakeDao,
            imageKitClient = imageKitClient
        )

        // 1. ImageKit cleanup failure MUST abort before deleting Firestore docs or Room cache
        val failure = runCatching { repo.deleteUserReportsAndImages("u1") }.exceptionOrNull()
        assertTrue(failure is java.io.IOException)
        assertFalse(firestoreDeleted)
        assertEquals(1, fakeDao.storedItems.value.size)

        // 2. When ImageKit succeeds, deletes ImageKit fileId, Firestore reports, legacy Firebase path, and Room cache
        failImageKitDelete = false
        repo.deleteUserReportsAndImages("u1")
        assertTrue(firestoreDeleted)
        assertEquals(listOf("ik_rpt_1"), deletedFileIds)
        assertEquals(listOf("item_images/u1/legacy.jpg"), deletedLegacyPaths)
        assertTrue(fakeDao.storedItems.value.isEmpty())
    }

    @Test
    fun testDeleteUserReportsAndImagesPartialFailureRetryAndOwnershipIsolation() = runBlocking {
        val fakeDao = InMemoryItemDao()
        val ik1 = ItemImage("https://ik.imagekit.io/c/item_images/u1/1.jpg", "/item_images/u1/1.jpg", "ik_u1_1")
        val ik2 = ItemImage("https://ik.imagekit.io/c/item_images/u1/2.jpg", "/item_images/u1/2.jpg", "ik_u1_2")
        val foreignIk = ItemImage("https://ik.imagekit.io/c/item_images/other/3.jpg", "/item_images/other/3.jpg", "ik_foreign_3")
        val ownLegacy = ItemImage("https://storage.googleapis.com/own.jpg", "item_images/u1/legacy.jpg", "")
        val foreignLegacy = ItemImage("https://storage.googleapis.com/other.jpg", "item_images/other/steal.jpg", "")

        fakeDao.insertItem(
            ItemEntityMapper.fromDomain(
                Item(
                    itemId = "r_partial",
                    ownerId = "u1",
                    title = "Laptop",
                    description = "Grey",
                    category = ItemCategory.ELECTRONICS,
                    type = ItemType.LOST,
                    images = listOf(ik1, ik2, foreignIk, ownLegacy, foreignLegacy),
                    location = CampusLocation("loc_1", "Block 2", "Academic"),
                    reportedDate = 1700000000000L
                )
            )
        )

        val remoteDeletedImageKitIds = mutableSetOf<String>()
        var failSecondImageOnce = true
        var firestoreDeleted = false
        val legacyDeletedPaths = mutableListOf<String>()
        val attemptedImageKitCalls = mutableListOf<String>()

        val firestoreSource = object : FirestoreItemSource(null) {
            override suspend fun collectUserReportImages(ownerId: String): List<ItemImage> =
                listOf(ik1, ik2, foreignIk, ownLegacy, foreignLegacy)

            override suspend fun deleteUserReports(ownerId: String): List<ItemImage> {
                firestoreDeleted = true
                return listOf(ik1, ik2, foreignIk, ownLegacy, foreignLegacy)
            }
        }
        val imageKitClient = object : ImageKitWorkerClient(auth = null) {
            override suspend fun deleteImage(
                fileId: String,
                purpose: String?,
                ignoreNotFound: Boolean
            ): Boolean {
                attemptedImageKitCalls.add(fileId)
                if (fileId == "ik_u1_2" && failSecondImageOnce) {
                    failSecondImageOnce = false
                    throw java.io.IOException("Transient ImageKit 502 on second image")
                }
                if (fileId in remoteDeletedImageKitIds) {
                    // Simulate ImageKit 404 after earlier deletion: allowed only when ignoreNotFound = true
                    if (!ignoreNotFound) throw IllegalStateException("Unexpected 404")
                    return false
                }
                remoteDeletedImageKitIds.add(fileId)
                return true
            }
        }
        val storageSource = object : FirebaseStorageSource(null) {
            override suspend fun deleteImageByPath(storagePath: String) {
                legacyDeletedPaths.add(storagePath)
            }

            override suspend fun deleteUserImages(ownerId: String) {}
        }

        val repo = ItemRepositoryImpl(
            context = null,
            authSource = object : FirebaseAuthSource(null, null) {
                override val currentUserId: String? = "u1"
            },
            firestoreSource = firestoreSource,
            storageSource = storageSource,
            itemDao = fakeDao,
            imageKitClient = imageKitClient
        )

        // Mismatched UID must be rejected immediately
        val wrongOwnerFailure = runCatching { repo.deleteUserReportsAndImages("other") }.exceptionOrNull()
        assertTrue(wrongOwnerFailure is IllegalStateException)
        assertTrue(attemptedImageKitCalls.isEmpty())

        // Attempt 1: ik_u1_1 deletes remotely, ik_u1_2 fails -> MUST abort before Firestore/Room deletion
        val partialFailure = runCatching { repo.deleteUserReportsAndImages("u1") }.exceptionOrNull()
        assertTrue(partialFailure is java.io.IOException)
        assertFalse(firestoreDeleted)
        assertEquals(1, fakeDao.storedItems.value.size)
        assertTrue("ik_u1_1" in remoteDeletedImageKitIds)

        // Attempt 2 (retry): ik_u1_1 404 handled via ignoreNotFound=true, ik_u1_2 deletes, foreign files are NEVER touched
        repo.deleteUserReportsAndImages("u1")
        assertTrue(firestoreDeleted)
        assertTrue("ik_u1_2" in remoteDeletedImageKitIds)
        assertFalse("ik_foreign_3" in attemptedImageKitCalls)
        assertEquals(listOf("item_images/u1/legacy.jpg"), legacyDeletedPaths)
        assertTrue(fakeDao.storedItems.value.isEmpty())
    }

    @Test
    fun testGetMyReportsSurfacesRemoteErrorWhenCacheEmptyAndCreateValidatesLengthBounds() = runBlocking {
        val fakeDao = InMemoryItemDao()
        val failingFirestore = object : FirestoreItemSource(null) {
            override suspend fun getMyReports(ownerId: String): List<Item> {
                throw IllegalStateException("FAILED_PRECONDITION: The query requires an index.")
            }
        }
        val repo = ItemRepositoryImpl(
            context = null,
            authSource = object : FirebaseAuthSource(null, null) {
                override val currentUserId: String? = "u1"
            },
            firestoreSource = failingFirestore,
            storageSource = FirebaseStorageSource(null),
            itemDao = fakeDao
        )
        val res = repo.getMyReports("u1").toList().last()
        assertTrue("Missing index error must surface instead of empty success", res is Resource.Error)

        // Title > 100 or Description > 2000 must fail client-side validation before calling createItem
        var createCalled = false
        val stubRepo = object : StubItemRepository() {
            override fun createItem(
                title: String,
                description: String,
                category: ItemCategory,
                type: ItemType,
                location: CampusLocation,
                reportedDate: Long,
                imageUri: Uri?
            ): Flow<Resource<Item>> {
                createCalled = true
                return flowOf(Resource.Error("should not reach"))
            }
        }
        val vm = CreateReportViewModel(stubRepo)
        vm.onTitleChange("A".repeat(101))
        vm.onDescriptionChange("Valid details long enough")
        vm.submitReport()
        assertFalse(createCalled)
        assertTrue(vm.uiState.value.titleError?.contains("100") == true)

        vm.onTitleChange("Valid Laptop Title")
        vm.onDescriptionChange("B".repeat(2001))
        vm.submitReport()
        assertFalse(createCalled)
        assertTrue(vm.uiState.value.descriptionError?.contains("2000") == true)
    }

    @Test
    fun testMarkItemAsRecoveredRejectsClaimPendingWithoutCallingFirestore() = runBlocking {
        val fakeDao = InMemoryItemDao()
        fakeDao.insertItem(
            ItemEntityMapper.fromDomain(
                Item(
                    itemId = "claim_pending_item",
                    ownerId = "student_1",
                    title = "Earbuds",
                    description = "White case",
                    category = ItemCategory.ELECTRONICS,
                    type = ItemType.FOUND,
                    location = CampusLocation("loc_1", "Block 34", "Academic"),
                    reportedDate = 1700000000000L,
                    status = ItemStatus.CLAIM_PENDING,
                    createdAt = 1L,
                    updatedAt = 1L
                )
            )
        )
        var firestoreRecoveredCalled = false
        val authSource = object : FirebaseAuthSource(null, null) {
            override val currentUserId: String? = "student_1"
        }
        val firestoreSource = object : FirestoreItemSource(null) {
            override suspend fun getItemById(itemId: String): Item? = null
            override suspend fun markItemAsRecovered(itemId: String, ownerId: String) {
                firestoreRecoveredCalled = true
            }
        }
        val repository = ItemRepositoryImpl(
            context = null,
            authSource = authSource,
            firestoreSource = firestoreSource,
            storageSource = FirebaseStorageSource(null),
            itemDao = fakeDao
        )

        val result = repository.markItemAsRecovered("claim_pending_item").toList().last()
        assertTrue(result is Resource.Error)
        assertFalse(firestoreRecoveredCalled)
        assertEquals(ItemStatus.CLAIM_PENDING.name, fakeDao.storedItems.value.first().status)
    }

    @Test
    fun testRoomReconciliationRemovesDeletedItemsAndPreservesPagination() = runBlocking {
        val fakeDao = InMemoryItemDao()
        val staleDeletedItem = Item(
            itemId = "deleted_remote_1",
            ownerId = "student_1",
            title = "Deleted Watch",
            description = "Old watch",
            category = ItemCategory.ELECTRONICS,
            type = ItemType.LOST,
            location = CampusLocation("loc_1", "Block 34", "Academic"),
            reportedDate = 2000L
        )
        val retainedItem = staleDeletedItem.copy(
            itemId = "active_remote_1",
            title = "Retained Charger",
            reportedDate = 1900L
        )
        val olderPagedItem = staleDeletedItem.copy(
            itemId = "paged_older_1",
            ownerId = "student_2",
            title = "Older Notebook",
            reportedDate = 1000L
        )
        fakeDao.insertItems(
            listOf(
                ItemEntityMapper.fromDomain(staleDeletedItem),
                ItemEntityMapper.fromDomain(retainedItem)
            )
        )

        val authSource = object : FirebaseAuthSource(null, null) {
            override val currentUserId: String? = "student_1"
        }
        var remoteById: Item? = null
        val firestoreSource = object : FirestoreItemSource(null) {
            override suspend fun getItemById(itemId: String): Item? = remoteById
            override suspend fun getMyReports(ownerId: String): List<Item> = listOf(retainedItem)
            override suspend fun getFeedPage(limit: Long, lastReportedDate: Long?): List<Item> {
                return if (lastReportedDate == null) listOf(retainedItem) else listOf(olderPagedItem)
            }
        }
        val repository = ItemRepositoryImpl(
            context = null,
            authSource = authSource,
            firestoreSource = firestoreSource,
            storageSource = FirebaseStorageSource(null),
            itemDao = fakeDao
        )

        // 1. getMyReports removes stale deleted item from Room
        val myReportsResult = repository.getMyReports("student_1").toList().last()
        assertTrue(myReportsResult is Resource.Success)
        assertEquals(listOf("active_remote_1"), (myReportsResult as Resource.Success).data.map { it.itemId })
        assertEquals(listOf("active_remote_1"), fakeDao.storedItems.value.map { it.itemId })

        // 2. getItemById with authoritative null deletes phantom cached item
        fakeDao.insertItem(ItemEntityMapper.fromDomain(staleDeletedItem))
        remoteById = null
        val itemResult = repository.getItemById("deleted_remote_1").toList().last()
        assertTrue(itemResult is Resource.Error)
        assertFalse(fakeDao.storedItems.value.any { it.itemId == "deleted_remote_1" })

        // 3. loadMoreFeedItems appends older page cleanly into Room
        val pageResult = repository.loadMoreFeedItems(lastReportedDate = 1900L, pageSize = 1).toList().last()
        assertTrue(pageResult is Resource.Success)
        assertTrue((pageResult as Resource.Success).data.hasMore)
        assertEquals(
            setOf("active_remote_1", "paged_older_1"),
            fakeDao.storedItems.value.map { it.itemId }.toSet()
        )
    }

    private open class StubItemRepository : ItemRepository {
        override fun createItem(
            title: String,
            description: String,
            category: ItemCategory,
            type: ItemType,
            location: CampusLocation,
            reportedDate: Long,
            imageUri: Uri?
        ): Flow<Resource<Item>> = flowOf()

        override fun getItemById(itemId: String): Flow<Resource<Item>> = flowOf()
        override fun getMyReports(ownerId: String): Flow<Resource<List<Item>>> = flowOf()
        override fun updateItem(
            itemId: String,
            title: String,
            description: String,
            category: ItemCategory,
            location: CampusLocation,
            reportedDate: Long
        ): Flow<Resource<Item>> = flowOf()

        override fun markItemAsRecovered(itemId: String): Flow<Resource<Unit>> = flowOf()
        override fun deleteItem(itemId: String): Flow<Resource<Unit>> = flowOf()
        override suspend fun uploadItemImage(ownerId: String, imageUri: Uri): ItemImage = ItemImage()
        override suspend fun deleteUserReportsAndImages(ownerId: String) {}
        override fun getFeedItems(forceRefresh: Boolean): Flow<Resource<List<Item>>> = flowOf()
        override fun searchFeedItems(
            query: String,
            type: ItemType?,
            category: ItemCategory?,
            locationId: String?,
            status: ItemStatus?,
            startDateMillis: Long?,
            endDateExclusiveMillis: Long?
        ): Flow<List<Item>> = flowOf(emptyList())
    }

    private class InMemoryItemDao : ItemDao {
        val storedItems = MutableStateFlow<List<ItemEntity>>(emptyList())

        override suspend fun insertItems(items: List<ItemEntity>) {
            val map = storedItems.value.associateBy { it.itemId }.toMutableMap()
            items.forEach { map[it.itemId] = it }
            storedItems.value = map.values.toList()
        }

        override suspend fun insertItem(item: ItemEntity) {
            insertItems(listOf(item))
        }

        override fun getAllItems(): Flow<List<ItemEntity>> = storedItems

        override fun getItemsByType(type: String): Flow<List<ItemEntity>> =
            storedItems.map { list -> list.filter { it.type == type } }

        override fun searchAndFilterItems(
            query: String,
            type: String?,
            category: String?,
            locationId: String?,
            status: String?,
            startDateMillis: Long?,
            endDateExclusiveMillis: Long?
        ): Flow<List<ItemEntity>> = storedItems

        override fun getItemById(itemId: String): Flow<ItemEntity?> =
            storedItems.map { list -> list.find { it.itemId == itemId } }

        override fun getUserItems(ownerId: String): Flow<List<ItemEntity>> =
            storedItems.map { list -> list.filter { it.ownerId == ownerId } }

        override suspend fun getUserItemIds(ownerId: String): List<String> =
            storedItems.value.filter { it.ownerId == ownerId }.map { it.itemId }

        override suspend fun getAllItemIds(): List<String> =
            storedItems.value.map { it.itemId }

        override suspend fun getItemIdsNewerThan(minReportedDate: Long): List<String> =
            storedItems.value.filter { it.reportedDate > minReportedDate }.map { it.itemId }

        override suspend fun deleteItemsByIds(itemIds: List<String>) {
            val ids = itemIds.toSet()
            storedItems.value = storedItems.value.filterNot { it.itemId in ids }
        }

        override suspend fun deleteItemById(itemId: String) {
            storedItems.value = storedItems.value.filterNot { it.itemId == itemId }
        }

        override suspend fun clearAll() {
            storedItems.value = emptyList()
        }

        override suspend fun deleteItemsByOwnerId(ownerId: String) {
            storedItems.value = storedItems.value.filterNot { it.ownerId == ownerId }
        }
    }
}
