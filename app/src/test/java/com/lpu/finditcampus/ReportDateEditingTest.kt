package com.lpu.finditcampus

import android.net.Uri
import com.lpu.finditcampus.core.common.ReportedDateUtils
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
import com.lpu.finditcampus.domain.model.StudentUser
import com.lpu.finditcampus.domain.repository.AuthRepository
import com.lpu.finditcampus.domain.repository.ItemRepository
import com.lpu.finditcampus.presentation.item.edit.EditReportViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

@OptIn(ExperimentalCoroutinesApi::class)
class ReportDateEditingTest {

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
    fun testTimezoneSafeDatePickerRoundTripDoesNotShiftCalendarDay() {
        val timeZones = listOf(
            TimeZone.getTimeZone("Asia/Kolkata"),
            TimeZone.getTimeZone("America/New_York"),
            TimeZone.getTimeZone("UTC")
        )

        for (tz in timeZones) {
            // 00:30 AM local time (critical edge case that differs in UTC date for UTC+ zones)
            val earlyMorningLocal = Calendar.getInstance(tz).apply {
                clear()
                set(2026, Calendar.NOVEMBER, 15, 0, 30, 0)
            }.timeInMillis

            val pickerUtcMillis = ReportedDateUtils.localEpochToUtcPickerMillis(earlyMorningLocal, tz)
            val formattedFromPickerUtc = ReportedDateUtils.formatReportedDate(
                epochMillis = pickerUtcMillis,
                pattern = "yyyy-MM-dd",
                locale = Locale.US,
                timeZone = TimeZone.getTimeZone("UTC")
            )
            assertEquals("2026-11-15", formattedFromPickerUtc)

            val savedLocalMillis = ReportedDateUtils.utcPickerMillisToLocalDayMillis(pickerUtcMillis, tz)
            val displayedLocal = ReportedDateUtils.formatReportedDate(
                epochMillis = savedLocalMillis,
                pattern = "yyyy-MM-dd",
                locale = Locale.US,
                timeZone = tz
            )
            assertEquals("2026-11-15", displayedLocal)
        }
    }

    @Test
    fun testEditReportPreservesExistingDateWhenEditingOtherFields() = runTest {
        val originalDate = 1730000000000L
        val existingItem = Item(
            itemId = "item_1",
            ownerId = "student_1",
            title = "Blue Backpack",
            description = "Left in Block 34",
            category = ItemCategory.BAGS,
            type = ItemType.LOST,
            location = CampusLocation("loc_1", "Block 34", "Academic"),
            reportedDate = originalDate
        )

        var savedReportedDate: Long? = null
        val repo = object : StubItemRepository(existingItem) {
            override fun updateItem(
                itemId: String,
                title: String,
                description: String,
                category: ItemCategory,
                location: CampusLocation,
                reportedDate: Long
            ): Flow<Resource<Item>> {
                savedReportedDate = reportedDate
                return flowOf(Resource.Loading, Resource.Success(existingItem.copy(title = title)))
            }
        }

        val viewModel = EditReportViewModel("item_1", FakeAuthRepo("student_1"), repo)
        advanceUntilIdle()

        assertEquals(originalDate, viewModel.uiState.value.reportedDate)
        viewModel.onTitleChange("Blue Dell Backpack")
        viewModel.saveChanges()
        advanceUntilIdle()

        assertEquals(originalDate, savedReportedDate)
        assertTrue(viewModel.uiState.value.isUpdatedSuccessfully)
    }

    @Test
    fun testEditReportSavesNewlySelectedDate() = runTest {
        val originalDate = 1730000000000L
        val updatedDate = 1731500000000L
        val existingItem = Item(
            itemId = "item_2",
            ownerId = "student_1",
            title = "Found ID Card",
            description = "Found near library",
            category = ItemCategory.ID_CARDS,
            type = ItemType.FOUND,
            location = CampusLocation("loc_2", "Central Library", "Library"),
            reportedDate = originalDate
        )

        var savedReportedDate: Long? = null
        val repo = object : StubItemRepository(existingItem) {
            override fun updateItem(
                itemId: String,
                title: String,
                description: String,
                category: ItemCategory,
                location: CampusLocation,
                reportedDate: Long
            ): Flow<Resource<Item>> {
                savedReportedDate = reportedDate
                return flowOf(Resource.Loading, Resource.Success(existingItem.copy(reportedDate = reportedDate)))
            }
        }

        val viewModel = EditReportViewModel("item_2", FakeAuthRepo("student_1"), repo)
        advanceUntilIdle()

        viewModel.onReportedDateChange(updatedDate)
        viewModel.saveChanges()
        advanceUntilIdle()

        assertEquals(updatedDate, savedReportedDate)
        assertTrue(viewModel.uiState.value.isUpdatedSuccessfully)
    }

    @Test
    fun testRepositoryUpdateItemPersistsReportedDateAndPreservesType() = runBlocking {
        val initial = Item(
            itemId = "item_remote_1",
            ownerId = "student_1",
            title = "Found Keys",
            description = "Keys near hostel",
            category = ItemCategory.KEYS,
            type = ItemType.FOUND,
            images = listOf(ItemImage(url = "https://example.com/k.jpg", storagePath = "item_images/student_1/k.jpg")),
            location = CampusLocation("loc_h", "BH-2", "Hostels"),
            reportedDate = 1730000000000L,
            status = ItemStatus.ACTIVE
        )

        val dao = InMemoryDao(listOf(ItemEntityMapper.fromDomain(initial)))
        val newDate = 1732000000000L
        var remoteSavedDate: Long? = null

        val firestoreSource = object : FirestoreItemSource(null) {
            override suspend fun updateItem(
                itemId: String,
                ownerId: String,
                title: String,
                description: String,
                category: ItemCategory,
                location: CampusLocation,
                reportedDate: Long
            ): Item {
                remoteSavedDate = reportedDate
                return initial.copy(title = title.trim(), reportedDate = reportedDate)
            }
        }

        val repo = ItemRepositoryImpl(
            context = null,
            authSource = object : FirebaseAuthSource(null, null) {
                override val currentUserId: String? = "student_1"
            },
            firestoreSource = firestoreSource,
            storageSource = FirebaseStorageSource(null),
            itemDao = dao
        )

        val results = repo.updateItem(
            itemId = "item_remote_1",
            title = "Found Hostel Keys",
            description = "Keys near hostel gate",
            category = ItemCategory.KEYS,
            location = initial.location,
            reportedDate = newDate
        ).toList()

        assertTrue(results.last() is Resource.Success)
        val updated = (results.last() as Resource.Success).data
        assertEquals(newDate, remoteSavedDate)
        assertEquals(newDate, updated.reportedDate)
        assertEquals(ItemType.FOUND, updated.type)
        assertEquals(1, updated.images.size)
        assertEquals(newDate, dao.stored.value.first().reportedDate)
    }

    @Test
    fun testUpdateItemWithImagesDeletesRemovedStorageFilesAndRollsBackOnFailure() = runBlocking {
        val old1 = ItemImage("https://cdn/old1.jpg", "item_images/student_1/old1.jpg")
        val old2 = ItemImage("https://cdn/old2.jpg", "item_images/student_1/old2.jpg")
        val added = ItemImage("https://cdn/new3.jpg", "item_images/student_1/new3.jpg")
        val initial = Item(
            itemId = "item_img_edit_1",
            ownerId = "student_1",
            title = "Headphones",
            description = "Black headphones",
            category = ItemCategory.ELECTRONICS,
            type = ItemType.FOUND,
            images = listOf(old1, old2),
            location = CampusLocation("loc_h", "BH-2", "Hostels"),
            reportedDate = 1730000000000L,
            status = ItemStatus.ACTIVE
        )

        val dao = InMemoryDao(listOf(ItemEntityMapper.fromDomain(initial)))
        val deletedPaths = mutableListOf<String>()
        var failUpdate = false

        val firestoreSource = object : FirestoreItemSource(null) {
            override suspend fun getItemById(itemId: String): Item = initial
            override suspend fun updateItemWithImages(
                itemId: String,
                ownerId: String,
                title: String,
                description: String,
                category: ItemCategory,
                location: CampusLocation,
                reportedDate: Long,
                updatedImages: List<ItemImage>?
            ): Item {
                if (failUpdate) throw IllegalStateException("Simulated Firestore update error")
                return initial.copy(
                    title = title,
                    images = updatedImages.orEmpty()
                )
            }
        }
        val storageSource = object : FirebaseStorageSource(null) {
            override suspend fun deleteImageByPath(storagePath: String) {
                deletedPaths.add(storagePath)
            }
        }

        val repo = ItemRepositoryImpl(
            context = null,
            authSource = object : FirebaseAuthSource(null, null) {
                override val currentUserId: String? = "student_1"
            },
            firestoreSource = firestoreSource,
            storageSource = storageSource,
            itemDao = dao
        )

        // 1. Failure rolls back newly uploaded image and does NOT delete existing images
        failUpdate = true
        val errResult = repo.updateItemWithImageLoader(
            itemId = "item_img_edit_1",
            title = "Headphones Updated",
            description = "Black headphones",
            category = ItemCategory.ELECTRONICS,
            location = initial.location,
            reportedDate = 1730000000000L,
            retainedImages = listOf(old1),
            uploadNewImages = { listOf(added) }
        ).toList().last()
        assertTrue(errResult is Resource.Error)
        assertEquals(listOf("item_images/student_1/new3.jpg"), deletedPaths)

        // 2. Success keeps old1, adds new3, and deletes removed old2 from Storage + preserves in Room
        deletedPaths.clear()
        failUpdate = false
        val okResult = repo.updateItemWithImageLoader(
            itemId = "item_img_edit_1",
            title = "Headphones Updated",
            description = "Black headphones",
            category = ItemCategory.ELECTRONICS,
            location = initial.location,
            reportedDate = 1730000000000L,
            retainedImages = listOf(old1),
            uploadNewImages = { listOf(added) }
        ).toList().last()
        assertTrue(okResult is Resource.Success)
        val savedItem = (okResult as Resource.Success).data
        assertEquals(listOf(old1, added), savedItem.images)
        assertEquals(listOf("item_images/student_1/old2.jpg"), deletedPaths)
        assertEquals(listOf(old1, added), ItemEntityMapper.toDomain(dao.stored.value.first()).images)
    }

    @Test
    fun testUpdateItemWithImageKitSupportsAddReplaceRemoveAndPartialRollback() = runTest(testDispatcher) {
        val imgKeep = ItemImage("https://ik.imagekit.io/c/item_images/s1/k.jpg", "/item_images/s1/k.jpg", "ik_keep")
        val imgRemove = ItemImage("https://ik.imagekit.io/c/item_images/s1/r.jpg", "/item_images/s1/r.jpg", "ik_remove")
        val imgAdded = ItemImage("https://ik.imagekit.io/c/item_images/s1/n.jpg", "/item_images/s1/n.jpg", "ik_added")
        val initial = Item(
            itemId = "edit_ik_1",
            ownerId = "s1",
            title = "Laptop Sleeve",
            description = "Grey laptop sleeve",
            category = ItemCategory.BAGS,
            type = ItemType.LOST,
            images = listOf(imgKeep, imgRemove),
            location = CampusLocation("loc_1", "Block 32", "Academic"),
            reportedDate = 1730000000000L
        )
        val dao = InMemoryDao(listOf(ItemEntityMapper.fromDomain(initial)))
        val events = mutableListOf<String>()

        val firestoreSource = object : FirestoreItemSource(null) {
            override suspend fun getItemById(itemId: String): Item = initial
            override suspend fun updateItemWithImages(
                itemId: String,
                ownerId: String,
                title: String,
                description: String,
                category: ItemCategory,
                location: CampusLocation,
                reportedDate: Long,
                updatedImages: List<ItemImage>?
            ): Item {
                events.add("firestore_saved")
                return initial.copy(images = updatedImages.orEmpty())
            }
        }
        val imageKitClient = object : ImageKitWorkerClient(auth = null) {
            override suspend fun deleteImage(fileId: String, purpose: String?, ignoreNotFound: Boolean): Boolean {
                events.add("delete:$fileId:$purpose")
                return true
            }
        }
        val repo = ItemRepositoryImpl(
            context = null,
            authSource = object : FirebaseAuthSource(null, null) {
                override val currentUserId: String? = "s1"
            },
            firestoreSource = firestoreSource,
            storageSource = FirebaseStorageSource(null),
            itemDao = dao,
            imageKitClient = imageKitClient
        )

        // 1. Partial failure during multi-image upload rolls back newly uploaded file WITHOUT deleting retained images
        val err = repo.updateItemWithTrackedImageLoader(
            itemId = "edit_ik_1",
            title = "Laptop Sleeve",
            description = "Grey laptop sleeve",
            category = ItemCategory.BAGS,
            location = initial.location,
            reportedDate = initial.reportedDate,
            retainedImages = listOf(imgKeep),
            uploadNewImages = { _, onUploaded ->
                onUploaded(imgAdded.copy(fileId = "ik_partial_new"))
                throw java.io.IOException("Failed uploading second photo")
            }
        ).toList().last()
        assertTrue(err is Resource.Error)
        assertEquals(listOf("delete:ik_partial_new:item"), events)

        // 2. Replace/remove saves Firestore FIRST, keeps imgKeep, adds imgAdded, deletes imgRemove AFTER
        events.clear()
        val ok = repo.updateItemWithTrackedImageLoader(
            itemId = "edit_ik_1",
            title = "Laptop Sleeve",
            description = "Grey laptop sleeve",
            category = ItemCategory.BAGS,
            location = initial.location,
            reportedDate = initial.reportedDate,
            retainedImages = listOf(imgKeep),
            uploadNewImages = { _, onUploaded ->
                onUploaded(imgAdded)
                listOf(imgAdded)
            }
        ).toList().last()
        assertTrue(ok is Resource.Success)
        assertEquals(listOf("firestore_saved", "delete:ik_remove:item"), events)
        assertEquals(listOf(imgKeep, imgAdded), ItemEntityMapper.toDomain(dao.stored.value.first()).images)

        // 3. EditReportViewModel removeRetainedImage matches by fileId
        val vm = EditReportViewModel("edit_ik_1", FakeAuthRepo("s1"), StubItemRepository(initial))
        advanceUntilIdle()
        vm.removeRetainedImage(imgRemove)
        assertEquals(listOf(imgKeep), vm.uiState.value.retainedImages)
    }

    @Test
    fun testDeleteItemCleansImageKitAndLegacyWithoutCorruptingReportDeletionOnNetworkError() = runBlocking {
        val ikImg = ItemImage("https://ik.imagekit.io/c/item_images/s1/a.jpg", "/item_images/s1/a.jpg", "ik_del_1")
        val legacyImg = ItemImage("https://storage.googleapis.com/b/legacy.jpg", "item_images/s1/legacy.jpg", "")
        val item = Item(
            itemId = "del_mix_1",
            ownerId = "s1",
            title = "ID Card",
            description = "Student ID card",
            category = ItemCategory.ID_CARDS,
            type = ItemType.LOST,
            images = listOf(ikImg, legacyImg),
            location = CampusLocation("loc_1", "Library", "Library"),
            reportedDate = 1730000000000L
        )
        val dao = InMemoryDao(listOf(ItemEntityMapper.fromDomain(item)))
        val deletedLegacy = mutableListOf<String>()

        val firestoreSource = object : FirestoreItemSource(null) {
            override suspend fun deleteItem(itemId: String, ownerId: String): List<ItemImage> = item.images
        }
        val failingImageKitClient = object : ImageKitWorkerClient(auth = null) {
            override suspend fun deleteImage(fileId: String, purpose: String?, ignoreNotFound: Boolean): Boolean {
                throw java.io.IOException("Simulated transient network loss")
            }
        }
        val storageSource = object : FirebaseStorageSource(null) {
            override suspend fun deleteImageByPath(storagePath: String) {
                deletedLegacy.add(storagePath)
            }
        }
        val repo = ItemRepositoryImpl(
            context = null,
            authSource = object : FirebaseAuthSource(null, null) {
                override val currentUserId: String? = "s1"
            },
            firestoreSource = firestoreSource,
            storageSource = storageSource,
            itemDao = dao,
            imageKitClient = failingImageKitClient
        )

        val result = repo.deleteItem("del_mix_1").toList().last()
        assertTrue(result is Resource.Success)
        assertTrue(dao.stored.value.isEmpty())
        assertEquals(listOf("item_images/s1/legacy.jpg"), deletedLegacy)
    }

    private open class StubItemRepository(private val item: Item) : ItemRepository {
        override fun getItemById(itemId: String): Flow<Resource<Item>> =
            flowOf(Resource.Loading, Resource.Success(item))

        override fun createItem(
            title: String,
            description: String,
            category: ItemCategory,
            type: ItemType,
            location: CampusLocation,
            reportedDate: Long,
            imageUri: Uri?
        ): Flow<Resource<Item>> = flowOf()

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

    private class FakeAuthRepo(uid: String) : AuthRepository {
        override val currentUser: StateFlow<StudentUser?> =
            MutableStateFlow(StudentUser(uid = uid, email = "s@lpu.in", isEmailVerified = true)).asStateFlow()
        override val isUserAuthenticated: Boolean = true
        override fun register(fullName: String, email: String, password: String): Flow<Resource<StudentUser>> = flowOf()
        override fun login(email: String, password: String): Flow<Resource<StudentUser>> = flowOf()
        override fun sendEmailVerification(): Flow<Resource<Unit>> = flowOf()
        override fun reloadUser(): Flow<Resource<StudentUser>> = flowOf()
        override fun updateProfile(fullName: String, profileImageUrl: String?): Flow<Resource<StudentUser>> = flowOf()
        override fun logout() {}
        override fun deleteAccount(password: String): Flow<Resource<Unit>> = flowOf()
    }

    private class InMemoryDao(initial: List<ItemEntity>) : ItemDao {
        val stored = MutableStateFlow(initial)
        override suspend fun insertItems(items: List<ItemEntity>) {
            val map = stored.value.associateBy { it.itemId }.toMutableMap()
            items.forEach { map[it.itemId] = it }
            stored.value = map.values.toList()
        }
        override suspend fun insertItem(item: ItemEntity) = insertItems(listOf(item))
        override fun getAllItems(): Flow<List<ItemEntity>> = stored
        override fun getItemsByType(type: String): Flow<List<ItemEntity>> = stored
        override fun searchAndFilterItems(
            query: String,
            type: String?,
            category: String?,
            locationId: String?,
            status: String?,
            startDateMillis: Long?,
            endDateExclusiveMillis: Long?
        ): Flow<List<ItemEntity>> = stored
        override fun getItemById(itemId: String): Flow<ItemEntity?> =
            stored.map { list -> list.find { it.itemId == itemId } }
        override fun getUserItems(ownerId: String): Flow<List<ItemEntity>> = stored
        override suspend fun getUserItemIds(ownerId: String): List<String> =
            stored.value.filter { it.ownerId == ownerId }.map { it.itemId }
        override suspend fun getAllItemIds(): List<String> =
            stored.value.map { it.itemId }
        override suspend fun getItemIdsNewerThan(minReportedDate: Long): List<String> =
            stored.value.filter { it.reportedDate > minReportedDate }.map { it.itemId }
        override suspend fun deleteItemsByIds(itemIds: List<String>) {
            val ids = itemIds.toSet()
            stored.value = stored.value.filterNot { it.itemId in ids }
        }
        override suspend fun deleteItemById(itemId: String) {
            stored.value = stored.value.filterNot { it.itemId == itemId }
        }
        override suspend fun clearAll() {
            stored.value = emptyList()
        }
        override suspend fun deleteItemsByOwnerId(ownerId: String) {
            stored.value = stored.value.filterNot { it.ownerId == ownerId }
        }
    }
}
