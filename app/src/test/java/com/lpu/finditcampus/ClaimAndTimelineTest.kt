package com.lpu.finditcampus

import com.lpu.finditcampus.core.common.Constants
import com.lpu.finditcampus.core.common.Resource
import com.lpu.finditcampus.data.remote.CloudFunctionClient
import com.lpu.finditcampus.data.remote.FirebaseAuthSource
import com.lpu.finditcampus.data.remote.FirestoreClaimSource
import com.lpu.finditcampus.data.remote.dto.ClaimDto
import com.lpu.finditcampus.data.remote.dto.RecoveryEventDto
import com.lpu.finditcampus.data.repository.ClaimRepositoryImpl
import com.lpu.finditcampus.domain.model.ClaimStatus
import com.lpu.finditcampus.domain.model.Item
import com.lpu.finditcampus.domain.model.ItemCategory
import com.lpu.finditcampus.domain.model.ItemClaim
import com.lpu.finditcampus.domain.model.ItemStatus
import com.lpu.finditcampus.domain.model.ItemType
import com.lpu.finditcampus.domain.model.RecoveryEvent
import com.lpu.finditcampus.domain.model.StudentUser
import com.lpu.finditcampus.domain.repository.AuthRepository
import com.lpu.finditcampus.domain.repository.ClaimRepository
import com.lpu.finditcampus.domain.repository.ItemRepository
import com.lpu.finditcampus.presentation.claims.ClaimDetailViewModel
import com.lpu.finditcampus.presentation.claims.MyClaimsViewModel
import com.lpu.finditcampus.presentation.item.detail.ItemDetailViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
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
import java.util.Date

@OptIn(ExperimentalCoroutinesApi::class)
class ClaimAndTimelineTest {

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
    fun testClaimDtoAndRecoveryEventDtoMapping() {
        val claimDto = ClaimDto(
            claimId = "c_ignored",
            matchId = "lost_1__found_1",
            lostItemId = "lost_1",
            foundItemId = " found_1 ",
            claimantId = " uid_claimant ",
            finderId = " uid_finder ",
            participantIds = listOf("uid_claimant", "uid_finder", " "),
            verificationPrompt = " What sticker is on it? ",
            privateAnswer = " Blue penguin ",
            reviewNote = " Looks accurate ",
            status = "UNDER_REVIEW",
            createdAt = Date(1700000000000L),
            updatedAt = Date(1700001000000L)
        )
        val claim = claimDto.toDomain("claim_doc_1")
        assertEquals("claim_doc_1", claim.claimId)
        assertEquals("found_1", claim.foundItemId)
        assertEquals("uid_claimant", claim.claimantId)
        assertEquals("uid_finder", claim.finderId)
        assertEquals(listOf("uid_claimant", "uid_finder"), claim.participantIds)
        assertEquals(ClaimStatus.UNDER_REVIEW, claim.status)
        assertEquals("Looks accurate", claim.reviewNote)

        val unknownClaim = ClaimDto(status = "GARBAGE").toDomain("c2")
        assertEquals(ClaimStatus.UNKNOWN, unknownClaim.status)

        val event = RecoveryEventDto(
            itemId = " found_1 ",
            eventType = "CLAIM_SUBMITTED",
            title = " Ownership Claim Submitted ",
            description = " Claimant submitted proof ",
            actorRole = "CLAIMANT",
            createdAt = Date(1700002000000L)
        ).toDomain("evt_1")
        assertEquals("evt_1", event.eventId)
        assertEquals("found_1", event.itemId)
        assertEquals("CLAIM_SUBMITTED", event.eventType)
        assertEquals("CLAIMANT", event.actorRole)
    }

    @Test
    fun testFirestoreClaimSourceQuerySpecAndBlankChecks() = runBlocking {
        val source = FirestoreClaimSource(firestore = null)
        val spec = source.createParticipantQuerySpec("uid_99")
        assertEquals(Constants.CLAIMS_COLLECTION, spec.collection)
        assertEquals("participantIds", spec.arrayContainsField)
        assertEquals("uid_99", spec.participantId)

        assertTrue(source.observeClaimsForUser("").first() is Resource.Error)
        assertTrue(source.observeClaimById("").first() is Resource.Error)
        val blankTimeline = source.observeRecoveryTimeline("").first()
        assertTrue(blankTimeline is Resource.Success && blankTimeline.data.isEmpty())
    }

    @Test
    fun testClaimRepositoryUnauthenticatedAndSubmitReviewFlow() = runBlocking {
        val signedOutAuth = FakeClaimAuthSource(uid = null)
        val fakeClient = FakeCloudFunctionClient()
        val repoSignedOut = ClaimRepositoryImpl(
            authSource = signedOutAuth,
            claimSource = FakeClaimSource(),
            functionClient = fakeClient
        )

        assertTrue(repoSignedOut.observeMyClaims().first() is Resource.Error)
        assertTrue(repoSignedOut.observeClaimById("c1").first() is Resource.Error)
        val submitErr = repoSignedOut.submitClaim("f1", null, null, "q", "a").toList().last()
        assertTrue(submitErr is Resource.Error)

        val signedInRepo = ClaimRepositoryImpl(
            authSource = FakeClaimAuthSource(uid = "uid_claimant"),
            claimSource = FakeClaimSource(),
            functionClient = fakeClient
        )
        fakeClient.nextMapResponse = mapOf(
            "claim" to mapOf(
                "claimId" to "claim_1",
                "foundItemId" to "found_1",
                "claimantId" to "uid_claimant",
                "finderId" to "uid_finder",
                "status" to "PENDING"
            )
        )
        val results = signedInRepo.submitClaim(
            foundItemId = "found_1",
            lostItemId = "lost_1",
            matchId = "m_1",
            verificationPrompt = "Prompt",
            privateAnswer = "Answer"
        ).toList()
        assertTrue(results.first() is Resource.Loading)
        val created = (results.last() as Resource.Success).data
        assertEquals("claim_1", created.claimId)
        assertEquals(ClaimStatus.PENDING, created.status)
        assertEquals("api/claims/submit", fakeClient.lastFunctionName)

        val approveRes = signedInRepo.reviewClaim("claim_1", "APPROVED", null, "Ok").toList().last()
        assertTrue(approveRes is Resource.Success)
        assertEquals("api/claims/review", fakeClient.lastFunctionName)

        val cancelRes = signedInRepo.cancelClaim("claim_1").toList().last()
        assertTrue(cancelRes is Resource.Success)
        assertEquals("api/claims/cancel", fakeClient.lastFunctionName)

        val handoverRes = signedInRepo.completeHandover("claim_1").toList().last()
        assertTrue(handoverRes is Resource.Success)
        assertEquals("api/claims/handover", fakeClient.lastFunctionName)

        fakeClient.nextError = IllegalStateException("Too many requests. Please wait a minute and try again.")
        val rateLimitedErr = signedInRepo.submitClaim("found_1", null, null, "Prompt", "Detailed proof").toList().last()
        assertTrue(rateLimitedErr is Resource.Error)
        assertEquals(
            "Too many requests. Please wait a minute and try again.",
            (rateLimitedErr as Resource.Error).message
        )
    }

    @Test
    fun testClaimDetailViewModelAndMyClaimsViewModel() = runTest {
        val authRepo = FakeClaimAuthRepository("uid_finder")
        val claim = ItemClaim(
            claimId = "claim_1",
            foundItemId = "found_1",
            lostItemId = "lost_1",
            claimantId = "uid_claimant",
            finderId = "uid_finder",
            participantIds = listOf("uid_claimant", "uid_finder"),
            verificationPrompt = "Hidden detail",
            privateAnswer = "Initials inside cap",
            status = ClaimStatus.PENDING
        )
        val events = listOf(
            RecoveryEvent("e1", "found_1", "REPORT_PUBLISHED", "Report Published", "Posted", "FINDER", 1L),
            RecoveryEvent("e2", "found_1", "CLAIM_SUBMITTED", "Claim Submitted", "Proof added", "CLAIMANT", 2L)
        )
        val claimRepo = FakeClaimRepo(claim = claim, myClaims = listOf(claim), timeline = events)
        val itemRepo = FakeClaimItemRepo(
            mapOf(
                "found_1" to Item(itemId = "found_1", ownerId = "uid_finder", title = "Bottle", type = ItemType.FOUND),
                "lost_1" to Item(itemId = "lost_1", ownerId = "uid_claimant", title = "Lost Bottle", type = ItemType.LOST)
            )
        )

        val detailVm = ClaimDetailViewModel("claim_1", authRepo, claimRepo, itemRepo)
        advanceUntilIdle()

        val state = detailVm.uiState.value
        assertFalse(state.isLoading)
        assertTrue(state.isFinder)
        assertFalse(state.isClaimant)
        assertEquals(2, state.timelineEvents.size)
        assertEquals("Bottle", state.foundItem?.title)

        detailVm.approveClaim()
        advanceUntilIdle()
        assertEquals("APPROVED", claimRepo.lastReviewAction)
        assertEquals("Claim approved! Arrange campus handover.", detailVm.uiState.value.actionMessage)

        detailVm.completeHandover()
        advanceUntilIdle()
        assertTrue(claimRepo.handoverCompleted)

        val myClaimsVm = MyClaimsViewModel(authRepo, claimRepo)
        advanceUntilIdle()
        assertFalse(myClaimsVm.uiState.value.isLoading)
        assertEquals(1, myClaimsVm.uiState.value.claims.size)
        assertNull(myClaimsVm.uiState.value.errorMessage)
    }

    @Test
    fun testClaimantFollowUpResponseAndMatchLinkedItemDetailSubmission() = runTest {
        val fakeClient = FakeCloudFunctionClient()
        val claimRepoImpl = ClaimRepositoryImpl(
            authSource = FakeClaimAuthSource("uid_claimant"),
            claimSource = FakeClaimSource(),
            functionClient = fakeClient
        )
        fakeClient.nextMapResponse = mapOf("status" to "PENDING")
        val repoFollowUp = claimRepoImpl.respondToClaimReview("claim_1", "Serial ends 8821").toList().last()
        assertTrue(repoFollowUp is Resource.Success)
        assertEquals("api/claims/respond", fakeClient.lastFunctionName)
        assertEquals("Serial ends 8821", fakeClient.lastPayload?.get("privateAnswer"))

        val authClaimantRepo = FakeClaimAuthRepository("uid_claimant")
        val underReviewClaim = ItemClaim(
            claimId = "claim_ur_1",
            foundItemId = "found_1",
            lostItemId = "lost_1",
            claimantId = "uid_claimant",
            finderId = "uid_finder",
            participantIds = listOf("uid_claimant", "uid_finder"),
            verificationPrompt = "What engraving is on the back?",
            privateAnswer = "Initial proof",
            status = ClaimStatus.UNDER_REVIEW
        )
        val fakeClaimRepo = FakeClaimRepo(underReviewClaim, listOf(underReviewClaim), emptyList())
        val itemRepo = FakeClaimItemRepo(
            mapOf(
                "found_1" to Item(itemId = "found_1", ownerId = "uid_finder", title = "Laptop", type = ItemType.FOUND),
                "lost_1" to Item(itemId = "lost_1", ownerId = "uid_claimant", title = "Lost Laptop", type = ItemType.LOST)
            )
        )

        val claimantDetailVm = ClaimDetailViewModel("claim_ur_1", authClaimantRepo, fakeClaimRepo, itemRepo)
        advanceUntilIdle()
        claimantDetailVm.onFollowUpAnswerChange("abc")
        claimantDetailVm.submitFollowUpResponse()
        assertTrue(claimantDetailVm.uiState.value.followUpAnswerError != null)

        claimantDetailVm.onFollowUpAnswerChange("Engraved 'LPU-2026' inside lid")
        claimantDetailVm.submitFollowUpResponse()
        advanceUntilIdle()
        assertEquals("Engraved 'LPU-2026' inside lid", fakeClaimRepo.lastFollowUpAnswer)
        assertEquals("", claimantDetailVm.uiState.value.followUpAnswerInput)

        // Verify ItemDetailViewModel passes linked matchId and lostItemId into submitClaim
        fakeClient.nextMapResponse = mapOf(
            "claim" to mapOf(
                "claimId" to "claim_linked",
                "foundItemId" to "found_1",
                "lostItemId" to "lost_1",
                "matchId" to "match_42",
                "claimantId" to "uid_claimant",
                "finderId" to "uid_finder",
                "status" to "PENDING"
            )
        )
        val detailVm = ItemDetailViewModel(
            itemId = "found_1",
            authRepository = authClaimantRepo,
            itemRepository = itemRepo,
            claimRepository = claimRepoImpl,
            linkedMatchId = "match_42",
            linkedLostItemId = "lost_1"
        )
        advanceUntilIdle()
        detailVm.onClaimAnswerChange("Matching robotics sticker and sleeve")
        detailVm.submitClaim()
        advanceUntilIdle()
        assertEquals("api/claims/submit", fakeClient.lastFunctionName)
        assertEquals("match_42", fakeClient.lastPayload?.get("matchId"))
        assertEquals("lost_1", fakeClient.lastPayload?.get("lostItemId"))

        // Verify Worker HTTP error mapping messages
        val worker404 = CloudFunctionClient.mapHttpErrorMessage(404, "", "api/claims/submit")
        assertTrue(worker404.contains("/api/claims/submit"))
        assertTrue(worker404.contains("Cloudflare Worker"))
        val worker429 = CloudFunctionClient.mapHttpErrorMessage(429, "", "api/claims/submit")
        assertTrue(worker429.contains("Too many requests"))
    }

    private class FakeClaimAuthSource(private val uid: String?) : FirebaseAuthSource(auth = null) {
        override val currentUserId: String? get() = uid
    }

    private class FakeCloudFunctionClient : CloudFunctionClient() {
        var lastFunctionName: String? = null
        var lastPayload: Map<String, Any?>? = null
        var nextMapResponse: Map<String, Any?> = emptyMap()
        var nextError: Throwable? = null
        override suspend fun postMap(
            functionName: String,
            payload: Map<String, Any?>
        ): Map<String, Any?> {
            lastFunctionName = functionName
            lastPayload = payload
            nextError?.let {
                nextError = null
                throw it
            }
            return nextMapResponse
        }
    }

    private class FakeClaimSource : FirestoreClaimSource(firestore = null)

    private class FakeClaimAuthRepository(uid: String) : AuthRepository {
        override val currentUser: StateFlow<StudentUser?> = MutableStateFlow(StudentUser(uid = uid, fullName = "Tester"))
        override val isUserAuthenticated: Boolean = true
        override fun register(fullName: String, email: String, password: String) = flowOf(Resource.Error("unused"))
        override fun login(email: String, password: String) = flowOf(Resource.Error("unused"))
        override fun sendEmailVerification() = flowOf(Resource.Error("unused"))
        override fun reloadUser() = flowOf(Resource.Error("unused"))
        override fun updateProfile(fullName: String, profileImageUrl: String?) = flowOf(Resource.Error("unused"))
        override fun logout() {}
        override fun deleteAccount(password: String) = flowOf(Resource.Error("unused"))
    }

    private class FakeClaimRepo(
        private val claim: ItemClaim,
        private val myClaims: List<ItemClaim>,
        private val timeline: List<RecoveryEvent>
    ) : ClaimRepository {
        var lastReviewAction: String? = null
        var handoverCompleted = false

        override fun observeMyClaims() = flowOf(Resource.Loading, Resource.Success(myClaims))
        override fun observeClaimById(claimId: String) = flowOf(Resource.Loading, Resource.Success(claim))
        override fun observeRecoveryTimeline(itemId: String) = flowOf(Resource.Loading, Resource.Success(timeline))
        override fun submitClaim(
            foundItemId: String,
            lostItemId: String?,
            matchId: String?,
            verificationPrompt: String,
            privateAnswer: String
        ) = flowOf(Resource.Loading, Resource.Success(claim))

        override fun reviewClaim(
            claimId: String,
            action: String,
            verificationPrompt: String?,
            reviewNote: String?
        ): Flow<Resource<Unit>> {
            lastReviewAction = action
            return flowOf(Resource.Loading, Resource.Success(Unit))
        }

        var lastFollowUpAnswer: String? = null
        override fun respondToClaimReview(claimId: String, privateAnswer: String): Flow<Resource<Unit>> {
            lastFollowUpAnswer = privateAnswer
            return flowOf(Resource.Loading, Resource.Success(Unit))
        }

        override fun cancelClaim(claimId: String) = flowOf(Resource.Loading, Resource.Success(Unit))
        override fun completeHandover(claimId: String): Flow<Resource<Unit>> {
            handoverCompleted = true
            return flowOf(Resource.Loading, Resource.Success(Unit))
        }
    }

    private class FakeClaimItemRepo(private val items: Map<String, Item>) : ItemRepository {
        override fun createItem(
            title: String,
            description: String,
            category: ItemCategory,
            type: ItemType,
            location: com.lpu.finditcampus.domain.model.CampusLocation,
            reportedDate: Long,
            imageUri: android.net.Uri?
        ) = flowOf(Resource.Error("unused"))

        override fun getItemById(itemId: String) = flowOf(Resource.Success(items.getValue(itemId)))
        override fun getMyReports(ownerId: String) = flowOf(Resource.Success(emptyList<Item>()))
        override fun updateItem(
            itemId: String,
            title: String,
            description: String,
            category: ItemCategory,
            location: com.lpu.finditcampus.domain.model.CampusLocation,
            reportedDate: Long
        ) = flowOf(Resource.Error("unused"))

        override fun markItemAsRecovered(itemId: String) = flowOf(Resource.Error("unused"))
        override fun deleteItem(itemId: String) = flowOf(Resource.Error("unused"))
        override suspend fun uploadItemImage(ownerId: String, imageUri: android.net.Uri) =
            throw UnsupportedOperationException("unused")
        override suspend fun deleteUserReportsAndImages(ownerId: String) {}
        override fun getFeedItems(forceRefresh: Boolean) = flowOf(Resource.Success(items.values.toList()))
        override fun searchFeedItems(
            query: String,
            type: ItemType?,
            category: ItemCategory?,
            locationId: String?,
            status: ItemStatus?,
            startDateMillis: Long?,
            endDateExclusiveMillis: Long?
        ) = flowOf(items.values.toList())
    }
}
