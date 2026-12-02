package com.lpu.finditcampus.domain.repository

import android.net.Uri
import com.lpu.finditcampus.core.common.Resource
import com.lpu.finditcampus.domain.model.CampusLocation
import com.lpu.finditcampus.domain.model.Item
import com.lpu.finditcampus.domain.model.ItemCategory
import com.lpu.finditcampus.domain.model.ItemImage
import com.lpu.finditcampus.domain.model.ItemStatus
import com.lpu.finditcampus.domain.model.ItemType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

data class FeedPageInfo(
    val hasMore: Boolean = false,
    val oldestReportedDate: Long? = null
)

interface ItemRepository {
    fun createItem(
        title: String,
        description: String,
        category: ItemCategory,
        type: ItemType,
        location: CampusLocation,
        reportedDate: Long,
        imageUri: Uri?
    ): Flow<Resource<Item>>

    fun createItemWithImages(
        title: String,
        description: String,
        category: ItemCategory,
        type: ItemType,
        location: CampusLocation,
        reportedDate: Long,
        imageUris: List<Uri>
    ): Flow<Resource<Item>> = createItem(
        title = title,
        description = description,
        category = category,
        type = type,
        location = location,
        reportedDate = reportedDate,
        imageUri = imageUris.firstOrNull()
    )

    fun getItemById(itemId: String): Flow<Resource<Item>>

    fun getMyReports(ownerId: String): Flow<Resource<List<Item>>>

    fun updateItem(
        itemId: String,
        title: String,
        description: String,
        category: ItemCategory,
        location: CampusLocation,
        reportedDate: Long
    ): Flow<Resource<Item>>

    fun updateItemWithImages(
        itemId: String,
        title: String,
        description: String,
        category: ItemCategory,
        location: CampusLocation,
        reportedDate: Long,
        retainedImages: List<ItemImage>,
        newImageUris: List<Uri>
    ): Flow<Resource<Item>> = updateItem(itemId, title, description, category, location, reportedDate)

    fun markItemAsRecovered(itemId: String): Flow<Resource<Unit>>

    fun deleteItem(itemId: String): Flow<Resource<Unit>>

    suspend fun uploadItemImage(ownerId: String, imageUri: Uri): ItemImage

    suspend fun deleteUserReportsAndImages(ownerId: String)

    fun getFeedItems(forceRefresh: Boolean = false): Flow<Resource<List<Item>>>

    fun observeRemoteFeedSync(pageSize: Int = 30): Flow<Resource<FeedPageInfo>> =
        flowOf(Resource.Success(FeedPageInfo()))

    fun loadMoreFeedItems(lastReportedDate: Long, pageSize: Int = 30): Flow<Resource<FeedPageInfo>> =
        flowOf(Resource.Success(FeedPageInfo()))

    fun searchFeedItems(
        query: String,
        type: ItemType?,
        category: ItemCategory?,
        locationId: String?,
        status: ItemStatus?,
        startDateMillis: Long? = null,
        endDateExclusiveMillis: Long? = null
    ): Flow<List<Item>>

    suspend fun reconcilePendingMatchSyncs(): Int = 0
}
