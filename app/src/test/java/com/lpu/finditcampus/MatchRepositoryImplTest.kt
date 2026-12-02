package com.lpu.finditcampus

import android.net.Uri
import com.lpu.finditcampus.core.common.Resource
import com.lpu.finditcampus.data.remote.CloudFunctionClient
import com.lpu.finditcampus.data.remote.FirebaseAuthSource
import com.lpu.finditcampus.data.remote.FirestoreMatchSource
import com.lpu.finditcampus.data.repository.MatchRepositoryImpl
import com.lpu.finditcampus.domain.model.CampusLocation
import com.lpu.finditcampus.domain.model.Item
import com.lpu.finditcampus.domain.model.ItemCategory
import com.lpu.finditcampus.domain.model.ItemImage
import com.lpu.finditcampus.domain.model.ItemMatch
import com.lpu.finditcampus.domain.model.ItemStatus
import com.lpu.finditcampus.domain.model.ItemType
import com.lpu.finditcampus.domain.model.MatchStatus
import com.lpu.finditcampus.domain.repository.ItemRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MatchRepositoryImplTest {

    @Test
    fun testUnauthenticatedUserReceivesErrorWithoutQueryingSource() = runBlocking {
        var sourceCalled = false
        val authSource = FakeAuthSource(uid = null)
        val matchSource = object : FirestoreMatchSource(null) {
            override fun observeMatchesForUser(currentUserId: String): Flow<Resource<List<ItemMatch>>> {
                sourceCalled = true
                return flowOf(Resource.Success(emptyList()))
            }
        }
        val repository = MatchRepositoryImpl(authSource, matchSource, FakeItemRepository())

        val results = repository.observeMatchSuggestions().toList()

        assertEquals(1, results.size)
        assertTrue(results.first() is Resource.Error)
        assertEquals(false, sourceCalled)
    }

    @Test
    fun testObserveMatchSuggestionsQueriesWithCurrentUserIdAndEnrichesItems() = runBlocking {
        var queriedUserId: String? = null
        val authSource = FakeAuthSource(uid = "student_a")

        val match = ItemMatch(
            matchId = "match_1",
            lostItemId = "lost_1",
            foundItemId = "found_1",
            participantIds = listOf("student_a", "student_b"),
            category = ItemCategory.ELECTRONICS,
            similarityScore = 0.91,
            status = MatchStatus.SUGGESTED
        )

        val matchSource = object : FirestoreMatchSource(null) {
            override fun observeMatchesForUser(currentUserId: String): Flow<Resource<List<ItemMatch>>> {
                queriedUserId = currentUserId
                return flowOf(Resource.Loading, Resource.Success(listOf(match)))
            }
        }

        val items = mapOf(
            "lost_1" to Item(
                itemId = "lost_1",
                ownerId = "student_a",
                title = "Black Dell Laptop",
                category = ItemCategory.ELECTRONICS,
                type = ItemType.LOST
            ),
            "found_1" to Item(
                itemId = "found_1",
                ownerId = "student_b",
                title = "Found Dell Laptop",
                category = ItemCategory.ELECTRONICS,
                type = ItemType.FOUND
            )
        )

        val repository = MatchRepositoryImpl(authSource, matchSource, FakeItemRepository(items))

        val emissions = repository.observeMatchSuggestions().toList()

        assertEquals("student_a", queriedUserId)
        assertTrue(emissions[0] is Resource.Loading)
        assertTrue(emissions[1] is Resource.Success)

        val suggestions = (emissions[1] as Resource.Success).data
        assertEquals(1, suggestions.size)
        assertEquals("Black Dell Laptop", suggestions.first().lostItem?.title)
        assertEquals("Found Dell Laptop", suggestions.first().foundItem?.title)
        assertEquals("found_1", suggestions.first().primaryTargetItemId)
    }

    @Test
    fun testObserveMatchSuggestionsPropagatesSourceError() = runBlocking {
        val authSource = FakeAuthSource(uid = "student_a")
        val matchSource = object : FirestoreMatchSource(null) {
            override fun observeMatchesForUser(currentUserId: String): Flow<Resource<List<ItemMatch>>> {
                return flowOf(Resource.Loading, Resource.Error("Permission denied"))
            }
        }
        val repository = MatchRepositoryImpl(authSource, matchSource, FakeItemRepository())

        val emissions = repository.observeMatchSuggestions().toList()

        assertTrue(emissions[0] is Resource.Loading)
        assertTrue(emissions[1] is Resource.Error)
        assertEquals("Permission denied", (emissions[1] as Resource.Error).message)
    }

    @Test
    fun testDismissMatchCallsBackendFunctionAndRejectsUnauthenticated() = runBlocking {
        var calledFunction: String? = null
        var calledPayload: Map<String, Any?>? = null
        val fnClient = object : CloudFunctionClient() {
            override suspend fun postMap(functionName: String, payload: Map<String, Any?>): Map<String, Any?> {
                calledFunction = functionName
                calledPayload = payload
                return mapOf("status" to "DISMISSED")
            }
        }
        val repoSignedOut = MatchRepositoryImpl(
            FakeAuthSource(null),
            FirestoreMatchSource(null),
            FakeItemRepository(),
            fnClient
        )
        assertTrue(repoSignedOut.dismissMatch("m_1").toList().last() is Resource.Error)

        val repoSignedIn = MatchRepositoryImpl(
            FakeAuthSource("student_a"),
            FirestoreMatchSource(null),
            FakeItemRepository(),
            fnClient
        )
        val res = repoSignedIn.dismissMatch(" m_42 ").toList().last()
        assertTrue(res is Resource.Success)
        assertEquals("api/matches/dismiss", calledFunction)
        assertEquals("m_42", calledPayload?.get("matchId"))
    }

    @Test
    fun testReconcileMatchesFlushesItemSyncsAndProcessesOnlyActiveReports() = runBlocking {
        val calledOps = mutableListOf<Pair<String, Map<String, Any?>>>()
        val fnClient = object : CloudFunctionClient() {
            override suspend fun postMap(functionName: String, payload: Map<String, Any?>): Map<String, Any?> {
                calledOps.add(functionName to payload)
                return mapOf("processed" to true)
            }
        }
        val activeAndResolved = listOf(
            Item(itemId = "active_1", ownerId = "student_a", title = "Lost Keys", status = ItemStatus.ACTIVE),
            Item(itemId = "resolved_1", ownerId = "student_a", title = "Returned Bottle", status = ItemStatus.RECOVERED)
        )
        var pendingFlushed = false
        val itemRepo = object : ItemRepository by FakeItemRepository(activeAndResolved.associateBy { it.itemId }) {
            override fun getMyReports(ownerId: String) = flowOf(Resource.Success(activeAndResolved))
            override suspend fun reconcilePendingMatchSyncs(): Int {
                pendingFlushed = true
                return 1
            }
        }

        val repo = MatchRepositoryImpl(
            FakeAuthSource("student_a"),
            FirestoreMatchSource(null),
            itemRepo,
            fnClient
        )
        val result = repo.reconcileMatches().toList().last()
        assertTrue(result is Resource.Success)
        assertTrue(pendingFlushed)
        assertEquals(1, calledOps.size)
        assertEquals("api/matches/process", calledOps.first().first)
        assertEquals("active_1", calledOps.first().second["itemId"])
        assertEquals("RECONCILE", calledOps.first().second["event"])
    }

    @Test
    fun testReconcileMatchesSurfacesErrorWhenAllWorkerProcessCallsFail() = runBlocking {
        val failingClient = object : CloudFunctionClient() {
            override suspend fun postMap(functionName: String, payload: Map<String, Any?>): Map<String, Any?> {
                throw IllegalStateException("Gemini API key is missing.")
            }
        }
        val activeItems = listOf(
            Item(itemId = "active_1", ownerId = "student_a", title = "Lost Keys", status = ItemStatus.ACTIVE)
        )
        val itemRepo = object : ItemRepository by FakeItemRepository(activeItems.associateBy { it.itemId }) {
            override fun getMyReports(ownerId: String) = flowOf(Resource.Success(activeItems))
            override suspend fun reconcilePendingMatchSyncs(): Int = 0
        }
        val repo = MatchRepositoryImpl(
            FakeAuthSource("student_a"),
            FirestoreMatchSource(null),
            itemRepo,
            failingClient
        )
        val result = repo.reconcileMatches().toList().last()
        assertTrue(result is Resource.Error)
        assertEquals("Gemini API key is missing.", (result as Resource.Error).message)
    }

    private class FakeAuthSource(private val uid: String?) : FirebaseAuthSource(null, null) {
        override val currentUserId: String?
            get() = uid
    }

    private class FakeItemRepository(
        private val items: Map<String, Item> = emptyMap()
    ) : ItemRepository {
        override fun getItemById(itemId: String): Flow<Resource<Item>> = flow {
            emit(Resource.Loading)
            val item = items[itemId]
            if (item != null) {
                emit(Resource.Success(item))
            } else {
                emit(Resource.Error("Not found"))
            }
        }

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

        override suspend fun uploadItemImage(ownerId: String, imageUri: Uri): ItemImage {
            return ItemImage()
        }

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
}
