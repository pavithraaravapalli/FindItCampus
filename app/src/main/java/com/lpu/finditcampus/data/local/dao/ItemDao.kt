package com.lpu.finditcampus.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.lpu.finditcampus.data.local.entity.ItemEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ItemDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertItems(items: List<ItemEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertItem(item: ItemEntity)

    @Query("SELECT * FROM items ORDER BY reportedDate DESC")
    fun getAllItems(): Flow<List<ItemEntity>>

    @Query("SELECT * FROM items WHERE type = :type ORDER BY reportedDate DESC")
    fun getItemsByType(type: String): Flow<List<ItemEntity>>

    @Query(
        """
        SELECT * FROM items 
        WHERE (:type IS NULL OR type = :type)
          AND (:category IS NULL OR category = :category)
          AND (:locationId IS NULL OR campusLocationId = :locationId)
          AND (:startDateMillis IS NULL OR reportedDate >= :startDateMillis)
          AND (:endDateExclusiveMillis IS NULL OR reportedDate < :endDateExclusiveMillis)
          AND (:status IS NULL OR status = :status)
          AND (:query = '' OR LOWER(title) LIKE '%' || LOWER(:query) || '%'
    OR LOWER(description) LIKE '%' || LOWER(:query) || '%' )
        ORDER BY reportedDate DESC
        """
    )
    fun searchAndFilterItems(
        query: String,
        type: String?,
        category: String?,
        locationId: String?,
        status: String?,
        startDateMillis: Long? = null,
        endDateExclusiveMillis: Long? = null
    ): Flow<List<ItemEntity>>

    @Query("SELECT * FROM items WHERE itemId = :itemId LIMIT 1")
    fun getItemById(itemId: String): Flow<ItemEntity?>

    @Query("SELECT * FROM items WHERE ownerId = :ownerId ORDER BY reportedDate DESC")
    fun getUserItems(ownerId: String): Flow<List<ItemEntity>>

    @Query("SELECT itemId FROM items WHERE ownerId = :ownerId")
    suspend fun getUserItemIds(ownerId: String): List<String>

    @Query("SELECT itemId FROM items")
    suspend fun getAllItemIds(): List<String>

    @Query("SELECT itemId FROM items WHERE reportedDate > :minReportedDate")
    suspend fun getItemIdsNewerThan(minReportedDate: Long): List<String>

    @Query("DELETE FROM items WHERE itemId IN (:itemIds)")
    suspend fun deleteItemsByIds(itemIds: List<String>)

    @Query("DELETE FROM items WHERE itemId = :itemId")
    suspend fun deleteItemById(itemId: String)

    @Query("DELETE FROM items")
    suspend fun clearAll()

    @Query("DELETE FROM items WHERE ownerId = :ownerId")
    suspend fun deleteItemsByOwnerId(ownerId: String)
}
