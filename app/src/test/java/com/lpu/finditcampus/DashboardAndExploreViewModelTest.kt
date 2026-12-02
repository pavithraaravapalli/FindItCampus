package com.lpu.finditcampus

import android.net.Uri
import com.lpu.finditcampus.core.common.Resource
import com.lpu.finditcampus.domain.model.AppNotification
import com.lpu.finditcampus.domain.model.CampusLocation
import com.lpu.finditcampus.domain.model.ClaimStatus
import com.lpu.finditcampus.domain.model.Item
import com.lpu.finditcampus.domain.model.ItemCategory
import com.lpu.finditcampus.domain.model.ItemClaim
import com.lpu.finditcampus.domain.model.ItemImage
import com.lpu.finditcampus.domain.model.ItemMatch
import com.lpu.finditcampus.domain.model.ItemStatus
import com.lpu.finditcampus.domain.model.ItemType
import com.lpu.finditcampus.domain.model.MatchStatus
import com.lpu.finditcampus.domain.model.MatchSuggestion
import com.lpu.finditcampus.domain.model.NotificationPreferences
import com.lpu.finditcampus.domain.model.NotificationType
import com.lpu.finditcampus.domain.model.StudentUser
import com.lpu.finditcampus.domain.repository.AuthRepository
import com.lpu.finditcampus.domain.repository.ClaimRepository
import com.lpu.finditcampus.domain.repository.FeedPageInfo
import com.lpu.finditcampus.domain.repository.ItemRepository
import com.lpu.finditcampus.domain.repository.MatchRepository
import com.lpu.finditcampus.domain.repository.NotificationRepository
import com.lpu.finditcampus.presentation.dashboard.DashboardViewModel
import com.lpu.finditcampus.presentation.explore.ExploreSortOrder
import com.lpu.finditcampus.presentation.explore.ExploreViewModel
import com.lpu.finditcampus.presentation.item.create.CreateReportViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.Before

@OptIn(ExperimentalCoroutinesApi::class)
class DashboardAndExploreViewModelTest {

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
    fun testDashboardViewModelAggregatesRealUserStatsWithoutDoubleCounting() = runTest {
        val reports = listOf(
            Item(itemId = "l1", ownerId = "u1", title = "Lost Calculator", type = ItemType.LOST, status = ItemStatus.ACTIVE, reportedDate = 100L),
            Item(itemId = "l2", ownerId = "u1", title = "Lost Earbuds", type = ItemType.LOST, status = ItemStatus.RECOVERED, reportedDate = 300L),
            Item(itemId = "f1", ownerId = "u1", title = "Found ID Card", type = ItemType.FOUND, status = ItemStatus.CLAIM_PENDING, reportedDate = 200L),
            Item(itemId = "l3", ownerId = "u1", title = "Lost Bottle", type = ItemType.LOST, status = ItemStatus.ARCHIVED, reportedDate = 50L)
        )
        val claims = listOf(
            // Linked to l2 (already RECOVERED above) -> should NOT double-count successful reunion
            ItemClaim(claimId = "c1", foundItemId = "other_f", lostItemId = "l2", status = ClaimStatus.COMPLETED, updatedAt = 400L),
            // Separate found item claim completed where user was claimant (not item owner) -> +1 reunion
            ItemClaim(claimId = "c2", foundItemId = "other_f2", lostItemId = null, status = ClaimStatus.COMPLETED, updatedAt = 500L),
            ItemClaim(claimId = "c3", foundItemId = "other_f3", status = ClaimStatus.UNDER_REVIEW, updatedAt = 600L),
            ItemClaim(claimId = "c4", foundItemId = "other_f4", status = ClaimStatus.REJECTED, updatedAt = 200L)
        )
        val matches = (1..4).map { idx ->
            MatchSuggestion(
                match = ItemMatch(matchId = "m$idx", category = ItemCategory.ELECTRONICS, similarityScore = 0.8 + idx * 0.01, status = MatchStatus.SUGGESTED),
                lostItem = Item(itemId = "l$idx", title = "Match $idx"),
                foundItem = null,
                currentUserId = "u1"
            )
        }
        val notifs = listOf(
            AppNotification("n1", "u1", NotificationType.CHAT, "Chat", "Hi", read = false, createdAt = 10L),
            AppNotification("n2", "u1", NotificationType.MATCH, "Match", "Found", read = true, createdAt = 30L),
            AppNotification("n3", "u1", NotificationType.CLAIM, "Claim", "Pending", read = false, createdAt = 40L),
            AppNotification("n4", "u1", NotificationType.RECOVERY_STATUS, "Status", "Done", read = false, createdAt = 20L)
        )

        val vm = DashboardViewModel(
            authRepository = FakeAuthRepo(StudentUser(uid = "u1", fullName = "Arav Sharma")),
            itemRepository = FakeItemRepo(items = emptyList(), myReports = reports),
            claimRepository = FakeClaimRepo(claims),
            matchRepository = FakeDashboardMatchRepo(matches),
            notificationRepository = FakeDashboardNotifRepo(notifs)
        )

        advanceUntilIdle()

        val state = vm.uiState.value
        assertEquals("Arav Sharma", state.userName)
        assertEquals("Arav", state.firstName)
        assertEquals(3, state.myLostCount)
        assertEquals(1, state.myFoundCount)
        assertEquals(1, state.pendingClaimsCount)
        assertEquals(2, state.successfulReunionsCount)
        assertEquals(3, state.recentReports.size)
        assertEquals("l2", state.recentReports.first().itemId)
        assertEquals(3, state.recentClaims.size)
        assertEquals("c3", state.recentClaims.first().claimId)
        assertEquals(3, state.matchHighlights.size)
        assertEquals(3, state.recentNotifications.size)
        assertEquals("n3", state.recentNotifications.first().notificationId)
        assertEquals(3, state.unreadNotificationsCount)
        assertFalse(state.isLoading)
    }

    @Test
    fun testExploreViewModelFiltersSearchesSortsAndCountsZones() = runTest {
        val sampleItems = listOf(
            Item(
                itemId = "i1",
                title = "Black Wallet",
                description = "Leather wallet near cafeteria",
                category = ItemCategory.WALLETS,
                type = ItemType.LOST,
                location = CampusLocation("loc_food", "UniMall / Food Court", "Food Court"),
                reportedDate = 1000L,
                status = ItemStatus.ACTIVE
            ),
            Item(
                itemId = "i2",
                title = "AirPods Case",
                description = "White case at Library",
                category = ItemCategory.ELECTRONICS,
                type = ItemType.FOUND,
                location = CampusLocation("loc_library", "Central Library", "Library"),
                reportedDate = 3000L,
                status = ItemStatus.CLAIM_PENDING
            ),
            Item(
                itemId = "i3",
                title = "Archived Umbrella",
                description = "Old resolved item",
                category = ItemCategory.OTHER,
                type = ItemType.LOST,
                location = CampusLocation("loc_library", "Central Library", "Library"),
                reportedDate = 5000L,
                status = ItemStatus.RECOVERED
            )
        )

        val vm = ExploreViewModel(FakeItemRepo(items = sampleItems, myReports = emptyList()))
        advanceUntilIdle()

        // By default, only ACTIVE and CLAIM_PENDING are shown; sorted NEWEST first
        assertEquals(listOf("i2", "i1"), vm.uiState.value.items.map { it.itemId })
        assertEquals(2, vm.uiState.value.totalActiveBeforeZoneCount)
        assertEquals(1, vm.uiState.value.zoneCounts["loc_library"])
        assertEquals(1, vm.uiState.value.zoneCounts["loc_food"])

        // Search query filters cleanly
        vm.onSearchQueryChange("wallet")
        advanceUntilIdle()
        assertEquals(listOf("i1"), vm.uiState.value.items.map { it.itemId })
        vm.onSearchQueryChange("")

        // Explicit status RECOVERED reveals archived/recovered items
        vm.onStatusSelected(ItemStatus.RECOVERED)
        advanceUntilIdle()
        assertEquals(listOf("i3"), vm.uiState.value.items.map { it.itemId })
        vm.clearFilters()

        // Sort TITLE_AZ
        vm.onSortOrderSelected(ExploreSortOrder.TITLE_AZ)
        advanceUntilIdle()
        assertEquals(listOf("i2", "i1"), vm.uiState.value.items.map { it.itemId })

        // Sort OLDEST
        vm.onSortOrderSelected(ExploreSortOrder.OLDEST)
        advanceUntilIdle()
        assertEquals(listOf("i1", "i2"), vm.uiState.value.items.map { it.itemId })

        // CreateReportViewModel honors initialType parameter
        val createFoundVm = CreateReportViewModel(FakeItemRepo(emptyList(), emptyList()), ItemType.FOUND)
        assertEquals(ItemType.FOUND, createFoundVm.uiState.value.type)
    }

    private class FakeAuthRepo(user: StudentUser?) : AuthRepository {
        override val currentUser: StateFlow<StudentUser?> = MutableStateFlow(user)
        override val isUserAuthenticated: Boolean = user != null
        override fun register(fullName: String, email: String, password: String) = flowOf(Resource.Error("unused"))
        override fun login(email: String, password: String) = flowOf(Resource.Error("unused"))
        override fun sendEmailVerification() = flowOf(Resource.Error("unused"))
        override fun reloadUser() = flowOf(Resource.Error("unused"))
        override fun updateProfile(fullName: String, profileImageUrl: String?) = flowOf(Resource.Error("unused"))
        override fun logout() {}
        override fun deleteAccount(password: String) = flowOf(Resource.Error("unused"))
    }

    private class FakeItemRepo(
        items: List<Item>,
        private val myReports: List<Item>
    ) : ItemRepository {
        private val itemsFlow = MutableStateFlow(items)

        override fun createItem(
            title: String,
            description: String,
            category: ItemCategory,
            type: ItemType,
            location: CampusLocation,
            reportedDate: Long,
            imageUri: Uri?
        ) = flowOf(Resource.Error("unused"))

        override fun getItemById(itemId: String) = flowOf(Resource.Error("unused"))
        override fun getMyReports(ownerId: String) = flowOf(Resource.Success(myReports))
        override fun updateItem(
            itemId: String,
            title: String,
            description: String,
            category: ItemCategory,
            location: CampusLocation,
            reportedDate: Long
        ) = flowOf(Resource.Error("unused"))

        override fun markItemAsRecovered(itemId: String) = flowOf(Resource.Success(Unit))
        override fun deleteItem(itemId: String) = flowOf(Resource.Success(Unit))
        override suspend fun uploadItemImage(ownerId: String, imageUri: Uri) = ItemImage()
        override suspend fun deleteUserReportsAndImages(ownerId: String) {}
        override fun getFeedItems(forceRefresh: Boolean) = flowOf(Resource.Success(itemsFlow.value))
        override fun observeRemoteFeedSync(pageSize: Int) = flowOf(Resource.Success(FeedPageInfo(hasMore = false)))

        override fun searchFeedItems(
            query: String,
            type: ItemType?,
            category: ItemCategory?,
            locationId: String?,
            status: ItemStatus?,
            startDateMillis: Long?,
            endDateExclusiveMillis: Long?
        ): Flow<List<Item>> {
            val cleanQuery = query.trim().lowercase()
            return itemsFlow.map { list ->
                list.filter { item ->
                    val matchesQuery = cleanQuery.isBlank() ||
                        item.title.lowercase().contains(cleanQuery) ||
                        item.description.lowercase().contains(cleanQuery)
                    val matchesType = type == null || item.type == type
                    val matchesCat = category == null || item.category == category
                    val matchesLoc = locationId == null || item.location.campusLocationId == locationId
                    val matchesStatus = status == null || item.status == status
                    matchesQuery && matchesType && matchesCat && matchesLoc && matchesStatus
                }
            }
        }
    }

    private class FakeClaimRepo(private val claims: List<ItemClaim>) : ClaimRepository {
        override fun observeMyClaims() = flowOf(Resource.Success(claims))
        override fun observeClaimById(claimId: String) = flowOf(Resource.Error("unused"))
        override fun observeRecoveryTimeline(itemId: String) = flowOf(Resource.Success(emptyList<com.lpu.finditcampus.domain.model.RecoveryEvent>()))
        override fun submitClaim(
            foundItemId: String,
            lostItemId: String?,
            matchId: String?,
            verificationPrompt: String,
            privateAnswer: String
        ) = flowOf(Resource.Error("unused"))

        override fun reviewClaim(claimId: String, action: String, verificationPrompt: String?, reviewNote: String?) =
            flowOf(Resource.Success(Unit))

        override fun respondToClaimReview(claimId: String, privateAnswer: String) = flowOf(Resource.Success(Unit))
        override fun cancelClaim(claimId: String) = flowOf(Resource.Success(Unit))
        override fun completeHandover(claimId: String) = flowOf(Resource.Success(Unit))
    }

    private class FakeDashboardMatchRepo(private val suggestions: List<MatchSuggestion>) : MatchRepository {
        override fun observeMatches() = flowOf(Resource.Success(emptyList<ItemMatch>()))
        override fun observeMatchSuggestions() = flowOf(Resource.Success(suggestions))
        override fun dismissMatch(matchId: String) = flowOf(Resource.Success(Unit))
    }

    private class FakeDashboardNotifRepo(private val notifications: List<AppNotification>) : NotificationRepository {
        override fun observeNotifications() = flowOf(Resource.Success(notifications))
        override fun observePreferences() = flowOf(Resource.Success(NotificationPreferences()))
        override fun updatePreferences(preferences: NotificationPreferences) = flowOf(Resource.Success(Unit))
        override fun markAsRead(notificationId: String) = flowOf(Resource.Success(Unit))
        override fun registerDeviceToken(token: String) = flowOf(Resource.Success(Unit))
    }
}
