package com.lpu.finditcampus

import com.lpu.finditcampus.core.common.Resource
import com.lpu.finditcampus.domain.model.Item
import com.lpu.finditcampus.domain.model.ItemCategory
import com.lpu.finditcampus.domain.model.ItemMatch
import com.lpu.finditcampus.domain.model.ItemType
import com.lpu.finditcampus.domain.model.MatchStatus
import com.lpu.finditcampus.domain.model.MatchSuggestion
import com.lpu.finditcampus.domain.repository.ChatRepository
import com.lpu.finditcampus.domain.repository.MatchRepository
import com.lpu.finditcampus.presentation.matches.MatchesViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flowOf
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
class MatchesViewModelTest {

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
    fun testLoadingThenSuccessState() = runTest {
        val stream = MutableSharedFlow<Resource<List<MatchSuggestion>>>()
        val viewModel = MatchesViewModel(FakeMatchRepository(stream))

        assertTrue(viewModel.uiState.value.isLoading)

        stream.emit(Resource.Loading)
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.isLoading)

        val suggestion = MatchSuggestion(
            match = ItemMatch(
                matchId = "m1",
                lostItemId = "l1",
                foundItemId = "f1",
                participantIds = listOf("u1", "u2"),
                category = ItemCategory.KEYS,
                similarityScore = 0.89,
                status = MatchStatus.SUGGESTED
            ),
            lostItem = Item(itemId = "l1", ownerId = "u1", title = "Hostel Keys", type = ItemType.LOST),
            foundItem = Item(itemId = "f1", ownerId = "u2", title = "Keys Found", type = ItemType.FOUND),
            currentUserId = "u1"
        )

        stream.emit(Resource.Success(listOf(suggestion)))
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertFalse(state.isLoading)
        assertNull(state.errorMessage)
        assertEquals(1, state.suggestions.size)
        assertEquals(89, state.suggestions.first().match.similarityPercent)
    }

    @Test
    fun testEmptyState() = runTest {
        val viewModel = MatchesViewModel(
            FakeMatchRepository(flowOf(Resource.Loading, Resource.Success(emptyList())))
        )

        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertFalse(state.isLoading)
        assertNull(state.errorMessage)
        assertTrue(state.suggestions.isEmpty())
    }

    @Test
    fun testErrorStateAndDismiss() = runTest {
        val viewModel = MatchesViewModel(
            FakeMatchRepository(flowOf(Resource.Loading, Resource.Error("Network unavailable")))
        )

        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertFalse(state.isLoading)
        assertEquals("Network unavailable", state.errorMessage)
        assertTrue(state.suggestions.isEmpty())

        viewModel.dismissError()
        assertNull(viewModel.uiState.value.errorMessage)
    }

    @Test
    fun testDismissMatchRemovesSuggestionAndShowsConfirmation() = runTest {
        val suggestion = MatchSuggestion(
            match = ItemMatch(
                matchId = "m_dismiss_1",
                lostItemId = "l1",
                foundItemId = "f1",
                participantIds = listOf("u1", "u2"),
                category = ItemCategory.KEYS,
                similarityScore = 0.85,
                status = MatchStatus.SUGGESTED
            ),
            lostItem = Item(itemId = "l1", ownerId = "u1", title = "Keys", type = ItemType.LOST),
            foundItem = Item(itemId = "f1", ownerId = "u2", title = "Keys", type = ItemType.FOUND),
            currentUserId = "u1"
        )
        val fakeRepo = FakeMatchRepository(flowOf(Resource.Success(listOf(suggestion))))
        val viewModel = MatchesViewModel(fakeRepo)
        advanceUntilIdle()
        assertEquals(1, viewModel.uiState.value.suggestions.size)

        viewModel.dismissMatch("m_dismiss_1")
        advanceUntilIdle()
        assertEquals("m_dismiss_1", fakeRepo.dismissedMatchId)
        assertTrue(viewModel.uiState.value.suggestions.isEmpty())
        assertEquals("Match suggestion dismissed.", viewModel.uiState.value.actionMessage)
    }

    @Test
    fun testOpenChatEmitsConversationIdAndHandlesErrors() = runTest {
        val suggestion = MatchSuggestion(
            match = ItemMatch(
                matchId = "m_chat_1",
                lostItemId = "l1",
                foundItemId = "f1",
                participantIds = listOf("u1", "u2"),
                category = ItemCategory.KEYS,
                similarityScore = 0.85,
                status = MatchStatus.SUGGESTED
            ),
            lostItem = Item(itemId = "l1", ownerId = "u1", title = "Keys", type = ItemType.LOST),
            foundItem = Item(itemId = "f1", ownerId = "u2", title = "Keys", type = ItemType.FOUND),
            currentUserId = "u1"
        )
        val successChatRepo = FakeMatchChatRepository(flowOf(Resource.Loading, Resource.Success("conv_42")))
        val viewModel = MatchesViewModel(
            FakeMatchRepository(flowOf(Resource.Success(listOf(suggestion)))),
            successChatRepo
        )
        advanceUntilIdle()

        var openedConversationId: String? = null
        viewModel.openChat(suggestion) { openedConversationId = it }
        advanceUntilIdle()

        assertEquals("conv_42", openedConversationId)
        assertFalse(viewModel.uiState.value.isOpeningChat)
        assertNull(viewModel.uiState.value.errorMessage)

        val failingVm = MatchesViewModel(
            FakeMatchRepository(flowOf(Resource.Success(listOf(suggestion)))),
            FakeMatchChatRepository(flowOf(Resource.Loading, Resource.Error("Chat endpoint unavailable")))
        )
        advanceUntilIdle()
        failingVm.openChat(suggestion) {}
        advanceUntilIdle()

        assertFalse(failingVm.uiState.value.isOpeningChat)
        assertEquals("Chat endpoint unavailable", failingVm.uiState.value.errorMessage)
    }

    @Test
    fun testRefreshPropagatesReconcileErrorToUiState() = runTest {
        val repoWithFailingReconcile = object : MatchRepository {
            override fun observeMatches(): Flow<Resource<List<ItemMatch>>> = flowOf()
            override fun observeMatchSuggestions(): Flow<Resource<List<MatchSuggestion>>> =
                flowOf(Resource.Success(emptyList()))

            override fun reconcileMatches(): Flow<Resource<Unit>> =
                flowOf(Resource.Error("Gemini API key is missing."))
        }
        val viewModel = MatchesViewModel(repoWithFailingReconcile)
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.errorMessage)

        viewModel.refresh()
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.isRefreshing)
        assertEquals("Gemini API key is missing.", viewModel.uiState.value.errorMessage)
    }

    private class FakeMatchChatRepository(
        private val ensureFlow: Flow<Resource<String>>
    ) : ChatRepository {
        override fun observeMyConversations() = flowOf(Resource.Success(emptyList<com.lpu.finditcampus.domain.model.ChatConversation>()))
        override fun observeConversation(conversationId: String) = flowOf(Resource.Error("unused"))
        override fun observeMessages(conversationId: String, limit: Int) = flowOf(Resource.Success(emptyList<com.lpu.finditcampus.domain.model.ChatMessage>()))
        override fun ensureConversation(
            foundItemId: String,
            lostItemId: String?,
            matchId: String?,
            claimId: String?
        ): Flow<Resource<String>> = ensureFlow
        override fun sendMessage(conversationId: String, text: String) = flowOf(Resource.Success(Unit))
        override fun markConversationRead(conversationId: String) = flowOf(Resource.Success(Unit))
        override fun toggleBlock(conversationId: String, block: Boolean) = flowOf(Resource.Success(block))
    }

    private class FakeMatchRepository(
        private val suggestionsFlow: Flow<Resource<List<MatchSuggestion>>>
    ) : MatchRepository {
        var dismissedMatchId: String? = null
        override fun observeMatches(): Flow<Resource<List<ItemMatch>>> = flowOf()
        override fun observeMatchSuggestions(): Flow<Resource<List<MatchSuggestion>>> = suggestionsFlow
        override fun dismissMatch(matchId: String): Flow<Resource<Unit>> {
            dismissedMatchId = matchId
            return flowOf(Resource.Loading, Resource.Success(Unit))
        }
    }
}
