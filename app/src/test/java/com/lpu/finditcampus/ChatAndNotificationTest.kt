package com.lpu.finditcampus

import com.lpu.finditcampus.core.common.Constants
import com.lpu.finditcampus.core.common.Resource
import com.lpu.finditcampus.core.notifications.NotificationHelper
import com.lpu.finditcampus.data.local.InMemoryPendingSyncStorage
import com.lpu.finditcampus.data.remote.CloudFunctionClient
import com.lpu.finditcampus.data.remote.FirebaseAuthSource
import com.lpu.finditcampus.data.remote.FirestoreChatSource
import com.lpu.finditcampus.data.remote.FirestoreNotificationSource
import com.lpu.finditcampus.data.remote.dto.AppNotificationDto
import com.lpu.finditcampus.data.remote.dto.ChatConversationDto
import com.lpu.finditcampus.data.remote.dto.ChatMessageDto
import com.lpu.finditcampus.data.remote.dto.NotificationPreferencesDto
import com.lpu.finditcampus.data.repository.ChatRepositoryImpl
import com.lpu.finditcampus.data.repository.NotificationRepositoryImpl
import com.lpu.finditcampus.domain.model.AppNotification
import com.lpu.finditcampus.domain.model.ChatConversation
import com.lpu.finditcampus.domain.model.ChatMessage
import com.lpu.finditcampus.domain.model.NotificationPreferences
import com.lpu.finditcampus.domain.model.NotificationType
import com.lpu.finditcampus.domain.model.StudentUser
import com.lpu.finditcampus.domain.repository.AuthRepository
import com.lpu.finditcampus.domain.repository.ChatRepository
import com.lpu.finditcampus.domain.repository.NotificationRepository
import com.lpu.finditcampus.presentation.chat.ChatListViewModel
import com.lpu.finditcampus.presentation.chat.ChatViewModel
import com.lpu.finditcampus.presentation.notifications.NotificationsViewModel
import com.lpu.finditcampus.presentation.profile.ProfileViewModel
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
class ChatAndNotificationTest {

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
    fun testChatAndNotificationDtoMappingsAndUnreadLogic() {
        val conv = ChatConversationDto(
            foundItemId = " f1 ",
            lostItemId = " l1 ",
            itemTitle = " Blue Bag ",
            participantIds = listOf("u1", "u2"),
            blockedBy = emptyList(),
            isReadOnly = false,
            lastMessage = " On my way ",
            lastMessageSenderId = "u2",
            lastMessageAt = Date(2000L),
            lastReadAt = mapOf("u1" to 1000L, "u2" to 2500L)
        ).toDomain("conv_1")

        assertEquals("conv_1", conv.conversationId)
        assertEquals("Blue Bag", conv.itemTitle)
        assertTrue(conv.hasUnreadFor("u1"))
        assertFalse(conv.hasUnreadFor("u2"))

        val msg = ChatMessageDto(senderId = " u1 ", text = " Hello ", sentAt = Date(3000L)).toDomain("m1")
        assertEquals("m1", msg.messageId)
        assertEquals("u1", msg.senderId)
        assertEquals("Hello", msg.text)

        val alert = AppNotificationDto(
            userId = " u1 ",
            type = "CLAIM",
            title = " Approved ",
            body = " Handover ready ",
            deepLinkRoute = "claim_detail/c1",
            read = false,
            createdAt = Date(4000L)
        ).toDomain("n1")
        assertEquals(NotificationType.CLAIM, alert.type)
        assertEquals("claim_detail/c1", alert.deepLinkRoute)
        assertEquals(NotificationType.UNKNOWN, AppNotificationDto(type = "NOPE").toDomain("n2").type)

        val prefs = NotificationPreferencesDto(matchesEnabled = false, chatEnabled = true).toDomain()
        assertFalse(prefs.matchesEnabled)
        assertTrue(prefs.chatEnabled)
    }

    @Test
    fun testChatAndNotificationRepositoriesAndGuards() = runBlocking {
        val chatSource = FirestoreChatSource(firestore = null)
        val spec = chatSource.createParticipantQuerySpec("u1")
        assertEquals(Constants.CONVERSATIONS_COLLECTION, spec.collection)
        assertEquals("u1", spec.participantId)

        val signedOutRepo = ChatRepositoryImpl(
            authSource = FakeAuthSource(null),
            chatSource = chatSource,
            functionClient = FakeFnClient()
        )
        assertTrue(signedOutRepo.observeMyConversations().first() is Resource.Error)

        val fakeClient = FakeFnClient().apply {
            response = mapOf("conversation" to mapOf("conversationId" to "l1__f1"))
        }
        val fakeChatSource = FakeChatSource()
        val signedInRepo = ChatRepositoryImpl(
            authSource = FakeAuthSource("u1"),
            chatSource = fakeChatSource,
            functionClient = fakeClient
        )

        val ensureRes = signedInRepo.ensureConversation("f1", "l1", "m1", null).toList().last()
        assertEquals("l1__f1", (ensureRes as Resource.Success).data)
        assertEquals("api/conversations/ensure", fakeClient.calledEndpoints.last())

        // Blank and overlong messages are rejected
        assertTrue(signedInRepo.sendMessage("l1__f1", "   ").toList().last() is Resource.Error)
        val tooLong = "x".repeat(Constants.MAX_CHAT_MESSAGE_LENGTH + 1)
        assertTrue(signedInRepo.sendMessage("l1__f1", tooLong).toList().last() is Resource.Error)

        val validSend = signedInRepo.sendMessage("l1__f1", "Meet at Library?").toList().last()
        assertTrue(validSend is Resource.Success)
        assertEquals("Meet at Library?", fakeChatSource.sentText)
        assertEquals("api/conversations/message-sent", fakeClient.calledEndpoints.last())
        assertEquals("l1__f1", fakeClient.calledPayloads.last()["conversationId"])
        assertTrue((fakeClient.calledPayloads.last()["messageId"] as String).isNotBlank())

        fakeClient.response = mapOf("blocked" to true)
        val blockRes = signedInRepo.toggleBlock("l1__f1", true).toList().last()
        assertEquals(true, (blockRes as Resource.Success).data)
        assertEquals("api/conversations/block", fakeClient.calledEndpoints.last())

        val notifSource = FakeNotifSource()
        val notifRepo = NotificationRepositoryImpl(FakeAuthSource("u1"), notifSource)
        assertTrue(notifRepo.registerDeviceToken(" ").toList().last() is Resource.Error)
        assertTrue(notifRepo.registerDeviceToken("fcm_abc").toList().last() is Resource.Success)
        assertEquals("fcm_abc", notifSource.savedToken)

        // Deterministic token doc IDs and duplicate notification suppression
        val realSource = FirestoreNotificationSource(firestore = null)
        val id1 = realSource.tokenDocumentId("tok_xyz")
        val id2 = realSource.tokenDocumentId("tok_xyz")
        assertEquals(id1, id2)
        assertEquals(32, id1.length)

        NotificationHelper.clearDisplayedCache()
        assertTrue(NotificationHelper.markDisplayedIfNew("notif_dup_1"))
        assertFalse(NotificationHelper.markDisplayedIfNew("notif_dup_1"))

        assertEquals(
            "claim_detail/c9",
            NotificationHelper.resolveDeepLinkRoute("claim_detail/c9", "matches")
        )
        assertEquals(
            "chat/lost1__found1",
            NotificationHelper.resolveDeepLinkRoute(null, "chat/lost1__found1")
        )
        assertNull(NotificationHelper.resolveDeepLinkRoute("   ", ""))

        notifRepo.unregisterDeviceToken("u1", "fcm_abc")
        assertEquals("fcm_abc", notifSource.deletedToken)

        // Token rotation cleans up previous token proactively
        assertTrue(notifRepo.registerDeviceToken("fcm_old").toList().last() is Resource.Success)
        assertTrue(notifRepo.registerDeviceToken("fcm_rotated").toList().last() is Resource.Success)
        assertEquals("fcm_rotated", notifSource.savedToken)
        assertEquals("fcm_old", notifSource.deletedToken)
    }

    @Test
    fun testChatListChatAndNotificationsViewModels() = runTest {
        val authRepo = FakeChatAuthRepo("u1")
        val conv = ChatConversation(
            conversationId = "c1",
            foundItemId = "f1",
            itemTitle = "Student ID",
            participantIds = listOf("u1", "u2"),
            lastMessage = "See you at 5",
            lastMessageSenderId = "u2",
            lastMessageAt = 5000L,
            lastReadAtByUser = emptyMap()
        )
        val chatRepo = FakeChatRepository(conv)

        val listVm = ChatListViewModel(authRepo, chatRepo)
        advanceUntilIdle()
        assertEquals(1, listVm.uiState.value.conversations.size)
        assertEquals(1, listVm.uiState.value.unreadCount)

        val chatVm = ChatViewModel("c1", authRepo, chatRepo)
        advanceUntilIdle()
        assertTrue(chatVm.uiState.value.canSendMessages)
        assertTrue(chatRepo.markedRead)

        chatVm.onMessageInputChange("On my way!")
        chatVm.sendMessage()
        advanceUntilIdle()
        assertEquals("On my way!", chatRepo.lastSent)
        assertEquals("", chatVm.uiState.value.messageInput)

        chatVm.loadMoreMessages()
        advanceUntilIdle()
        assertEquals(Constants.CHAT_PAGE_SIZE * 2, chatVm.uiState.value.currentLimit)

        // Failed message send retains draft text so user can retry without losing message
        chatRepo.failNextSend = true
        chatVm.onMessageInputChange("Retryable message")
        chatVm.sendMessage()
        advanceUntilIdle()
        assertEquals("Retryable message", chatVm.uiState.value.messageInput)
        assertEquals("Network error", chatVm.uiState.value.errorMessage)

        val notifRepo = FakeNotifRepository()
        val notifVm = NotificationsViewModel(notifRepo)
        advanceUntilIdle()
        assertEquals(1, notifVm.uiState.value.notifications.size)
        assertNull(notifVm.uiState.value.errorMessage)

        notifVm.updatePreferences(NotificationPreferences(matchesEnabled = false))
        advanceUntilIdle()
        assertFalse(notifRepo.savedPrefs.matchesEnabled)

        chatVm.retry()
        advanceUntilIdle()
        assertNull(chatVm.uiState.value.errorMessage)

        // Logout resets notification dedup cache cleanly
        NotificationHelper.markDisplayedIfNew("pre_logout_alert")
        val logoutTrackingAuth = FakeChatAuthRepo("u1")
        val profileVm = ProfileViewModel(logoutTrackingAuth, null, notifRepo)
        profileVm.logout()
        advanceUntilIdle()
        assertTrue(profileVm.uiState.value.isLoggedOut)
        assertTrue(logoutTrackingAuth.loggedOut)
        assertTrue(NotificationHelper.markDisplayedIfNew("pre_logout_alert"))
    }

    @Test
    fun testChatViewModelRejectsNonParticipantAndMapsHttpErrors() = runTest {
        val restrictedConv = ChatConversation(
            conversationId = "c_restricted",
            participantIds = listOf("u2", "u3")
        )
        val unauthorizedChatVm = ChatViewModel(
            conversationId = "c_restricted",
            authRepository = FakeChatAuthRepo("u1"),
            chatRepository = FakeChatRepository(restrictedConv)
        )
        advanceUntilIdle()
        assertNull(unauthorizedChatVm.uiState.value.conversation)
        assertTrue(unauthorizedChatVm.uiState.value.messages.isEmpty())
        assertEquals(
            "Unauthorized: You are not a participant in this conversation.",
            unauthorizedChatVm.uiState.value.errorMessage
        )

        val msg404 = CloudFunctionClient.mapHttpErrorMessage(404, "", "submitClaim")
        assertTrue(msg404.contains("404 Not Found"))
        assertTrue(msg404.contains("asia-south1"))

        val serverJsonMsg = CloudFunctionClient.mapHttpErrorMessage(
            403,
            """{"error":"You cannot claim your own report."}""",
            "submitClaim"
        )
        assertEquals("You cannot claim your own report.", serverJsonMsg)
    }

    @Test
    fun testChatRepositoryRecoversFromPartialNotificationSyncFailure() = runTest {
        val fakeClient = FakeFnClient().apply {
            failRemainingMessageSyncCalls = 2 // Fail both initial retry attempts
        }
        val fakeChatSource = FakeChatSource()
        val repo = ChatRepositoryImpl(
            authSource = FakeAuthSource("u1"),
            chatSource = fakeChatSource,
            functionClient = fakeClient
        )

        val sendResult = repo.sendMessage("conv_recovery", "Checking library desk").toList().last()
        assertTrue(sendResult is Resource.Success)
        assertEquals(1, fakeChatSource.sendCount)
        assertEquals(1, repo.pendingSyncCount())

        // Once network recovers, markConversationRead flushes queued message-sent notification sync without duplicating Firestore message
        fakeClient.response = mapOf("updated" to true, "notificationRetryNeeded" to false)
        val readResult = repo.markConversationRead("conv_recovery").toList().last()
        assertTrue(readResult is Resource.Success)
        assertEquals(1, fakeChatSource.sendCount)
        assertEquals(0, repo.pendingSyncCount())
    }

    @Test
    fun testChatPendingQueuePersistsAcrossRepositoryRestarts() = runTest {
        val sharedStorage = InMemoryPendingSyncStorage()
        val offlineClient = FakeFnClient().apply {
            failRemainingMessageSyncCalls = 2
        }
        val firstRepoInstance = ChatRepositoryImpl(
            authSource = FakeAuthSource("u1"),
            chatSource = FakeChatSource(),
            functionClient = offlineClient,
            pendingSyncStorage = sharedStorage
        )
        assertTrue(firstRepoInstance.sendMessage("conv_persist", "Survived restart").toList().last() is Resource.Success)
        assertEquals(1, firstRepoInstance.pendingSyncCount())

        // Simulate process restart with a brand new ChatRepositoryImpl sharing persistent storage
        val onlineClient = FakeFnClient().apply {
            response = mapOf("updated" to true, "notificationRetryNeeded" to false)
        }
        val restartedRepoInstance = ChatRepositoryImpl(
            authSource = FakeAuthSource("u1"),
            chatSource = FakeChatSource(),
            functionClient = onlineClient,
            pendingSyncStorage = sharedStorage
        )
        assertEquals(1, restartedRepoInstance.pendingSyncCount())

        val flushed = restartedRepoInstance.retryPendingMessageSyncs()
        assertEquals(1, flushed)
        assertEquals(0, restartedRepoInstance.pendingSyncCount())
        assertEquals("api/conversations/message-sent", onlineClient.calledEndpoints.last())
    }

    private class FakeAuthSource(private val uid: String?) : FirebaseAuthSource(auth = null) {
        override val currentUserId: String? get() = uid
    }

    private class FakeFnClient : CloudFunctionClient() {
        var response: Map<String, Any?> = emptyMap()
        val calledEndpoints = mutableListOf<String>()
        val calledPayloads = mutableListOf<Map<String, Any?>>()
        var failRemainingMessageSyncCalls = 0
        override suspend fun postMap(functionName: String, payload: Map<String, Any?>): Map<String, Any?> {
            calledEndpoints.add(functionName)
            calledPayloads.add(payload)
            if (functionName == "api/conversations/message-sent" && failRemainingMessageSyncCalls > 0) {
                failRemainingMessageSyncCalls--
                throw IllegalStateException("Transient network drop")
            }
            return response
        }
    }

    private class FakeChatSource : FirestoreChatSource(firestore = null) {
        var sentText: String? = null
        var sendCount = 0
        override suspend fun sendMessage(conversationId: String, senderId: String, text: String) {
            sentText = text
            sendCount++
        }
        override suspend fun markConversationRead(conversationId: String, userId: String) {}
    }

    private class FakeNotifSource : FirestoreNotificationSource(firestore = null) {
        var savedToken: String? = null
        var deletedToken: String? = null
        override suspend fun registerDeviceToken(userId: String, token: String) {
            savedToken = token
        }
        override suspend fun unregisterDeviceToken(userId: String, token: String) {
            deletedToken = token
        }
    }

    private class FakeChatAuthRepo(uid: String) : AuthRepository {
        var loggedOut = false
        override val currentUser: StateFlow<StudentUser?> = MutableStateFlow(StudentUser(uid = uid))
        override val isUserAuthenticated = true
        override fun register(fullName: String, email: String, password: String) = flowOf(Resource.Error("unused"))
        override fun login(email: String, password: String) = flowOf(Resource.Error("unused"))
        override fun sendEmailVerification() = flowOf(Resource.Error("unused"))
        override fun reloadUser() = flowOf(Resource.Error("unused"))
        override fun updateProfile(fullName: String, profileImageUrl: String?) = flowOf(Resource.Error("unused"))
        override fun logout() {
            loggedOut = true
        }
        override fun deleteAccount(password: String) = flowOf(Resource.Error("unused"))
    }

    private class FakeChatRepository(private val conv: ChatConversation) : ChatRepository {
        var lastSent: String? = null
        var markedRead = false
        var failNextSend = false

        override fun observeMyConversations() = flowOf(Resource.Loading, Resource.Success(listOf(conv)))
        override fun observeConversation(conversationId: String) = flowOf(Resource.Loading, Resource.Success(conv))
        override fun observeMessages(conversationId: String, limit: Int): Flow<Resource<List<ChatMessage>>> =
            flowOf(Resource.Success(listOf(ChatMessage("m1", "u2", "Hi!", 1000L))))

        override fun ensureConversation(foundItemId: String, lostItemId: String?, matchId: String?, claimId: String?) =
            flowOf(Resource.Success("c1"))

        override fun sendMessage(conversationId: String, text: String): Flow<Resource<Unit>> {
            if (failNextSend) {
                failNextSend = false
                return flowOf(Resource.Loading, Resource.Error("Network error"))
            }
            lastSent = text
            return flowOf(Resource.Loading, Resource.Success(Unit))
        }

        override fun markConversationRead(conversationId: String): Flow<Resource<Unit>> {
            markedRead = true
            return flowOf(Resource.Success(Unit))
        }

        override fun toggleBlock(conversationId: String, block: Boolean) = flowOf(Resource.Success(block))
    }

    private class FakeNotifRepository : NotificationRepository {
        var savedPrefs = NotificationPreferences()

        override fun observeNotifications() = flowOf(
            Resource.Success(
                listOf(
                    AppNotification("n1", "u1", NotificationType.MATCH, "Match!", "Body", "matches", "m1", false, 1L)
                )
            )
        )

        override fun observePreferences() = flowOf(Resource.Success(savedPrefs))
        override fun updatePreferences(preferences: NotificationPreferences): Flow<Resource<Unit>> {
            savedPrefs = preferences
            return flowOf(Resource.Success(Unit))
        }

        override fun markAsRead(notificationId: String) = flowOf(Resource.Success(Unit))
        override fun registerDeviceToken(token: String) = flowOf(Resource.Success(Unit))
    }
}
