package com.lpu.finditcampus.presentation.chat

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lpu.finditcampus.core.common.Constants
import com.lpu.finditcampus.core.common.Resource
import com.lpu.finditcampus.domain.model.AbuseReason
import com.lpu.finditcampus.domain.model.AbuseTargetType
import com.lpu.finditcampus.domain.model.ChatConversation
import com.lpu.finditcampus.domain.model.ChatMessage
import com.lpu.finditcampus.domain.repository.AuthRepository
import com.lpu.finditcampus.domain.repository.ChatRepository
import com.lpu.finditcampus.domain.repository.ModerationRepository
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ChatListUiState(
    val conversations: List<ChatConversation> = emptyList(),
    val currentUserId: String = "",
    val isLoading: Boolean = true,
    val errorMessage: String? = null
) {
    val unreadCount: Int
        get() = conversations.count { it.hasUnreadFor(currentUserId) }
}

class ChatListViewModel(
    private val authRepository: AuthRepository,
    private val chatRepository: ChatRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        ChatListUiState(currentUserId = authRepository.currentUser.value?.uid.orEmpty())
    )
    val uiState: StateFlow<ChatListUiState> = _uiState.asStateFlow()

    private var observeJob: Job? = null

    init {
        viewModelScope.launch {
            authRepository.currentUser.collect { user ->
                _uiState.update { it.copy(currentUserId = user?.uid.orEmpty()) }
            }
        }
        refresh()
    }

    fun refresh() {
        observeJob?.cancel()
        observeJob = viewModelScope.launch {
            chatRepository.observeMyConversations().collect { res ->
                when (res) {
                    is Resource.Loading -> _uiState.update {
                        it.copy(isLoading = it.conversations.isEmpty(), errorMessage = null)
                    }
                    is Resource.Success -> _uiState.update {
                        ChatListUiState(
                            conversations = res.data,
                            currentUserId = authRepository.currentUser.value?.uid.orEmpty(),
                            isLoading = false,
                            errorMessage = null
                        )
                    }
                    is Resource.Error -> _uiState.update {
                        it.copy(isLoading = false, errorMessage = res.message)
                    }
                }
            }
        }
    }
}

data class ChatUiState(
    val conversation: ChatConversation? = null,
    val messages: List<ChatMessage> = emptyList(),
    val messageInput: String = "",
    val currentLimit: Int = Constants.CHAT_PAGE_SIZE,
    val canLoadMore: Boolean = false,
    val currentUserId: String = "",
    val isLoading: Boolean = true,
    val isSending: Boolean = false,
    val showReportDialog: Boolean = false,
    val isSubmittingAbuse: Boolean = false,
    val actionMessage: String? = null,
    val errorMessage: String? = null
) {
    val isReadOnly: Boolean
        get() = conversation?.isReadOnly == true

    val isBlocked: Boolean
        get() = conversation?.isBlockedForAny() == true

    val isBlockedByCurrentUser: Boolean
        get() = conversation?.isBlockedByUser(currentUserId) == true

    val canSendMessages: Boolean
        get() = conversation != null && !isReadOnly && !isBlocked
}

class ChatViewModel(
    private val conversationId: String,
    private val authRepository: AuthRepository,
    private val chatRepository: ChatRepository,
    private val moderationRepository: ModerationRepository? = null
) : ViewModel() {

    private val _uiState = MutableStateFlow(
        ChatUiState(currentUserId = authRepository.currentUser.value?.uid.orEmpty())
    )
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    private var conversationJob: Job? = null
    private var messagesJob: Job? = null

    init {
        viewModelScope.launch {
            authRepository.currentUser.collect { user ->
                _uiState.update { it.copy(currentUserId = user?.uid.orEmpty()) }
            }
        }
        retry()
    }

    fun retry() {
        observeConversation()
        observeMessages(limit = _uiState.value.currentLimit)
    }

    private fun observeConversation() {
        conversationJob?.cancel()
        conversationJob = viewModelScope.launch {
            chatRepository.observeConversation(conversationId).collect { res ->
                when (res) {
                    is Resource.Loading -> _uiState.update {
                        it.copy(isLoading = it.conversation == null, errorMessage = null)
                    }
                    is Resource.Success -> {
                        val activeUid = authRepository.currentUser.value?.uid ?: _uiState.value.currentUserId
                        val conversation = res.data
                        if (activeUid.isNotBlank() && activeUid !in conversation.participantIds) {
                            messagesJob?.cancel()
                            _uiState.update {
                                it.copy(
                                    conversation = null,
                                    messages = emptyList(),
                                    currentUserId = activeUid,
                                    isLoading = false,
                                    errorMessage = "Unauthorized: You are not a participant in this conversation."
                                )
                            }
                        } else {
                            _uiState.update {
                                it.copy(
                                    conversation = conversation,
                                    currentUserId = activeUid,
                                    isLoading = false,
                                    errorMessage = null
                                )
                            }
                        }
                    }
                    is Resource.Error -> _uiState.update {
                        it.copy(isLoading = false, errorMessage = res.message)
                    }
                }
            }
        }
    }

    private fun observeMessages(limit: Int) {
        messagesJob?.cancel()
        messagesJob = viewModelScope.launch {
            chatRepository.observeMessages(conversationId, limit).collect { res ->
                when (res) {
                    is Resource.Loading -> Unit
                    is Resource.Success -> {
                        _uiState.update {
                            it.copy(
                                messages = res.data,
                                currentLimit = limit,
                                canLoadMore = res.data.size >= limit,
                                errorMessage = null
                            )
                        }
                        if (res.data.isNotEmpty()) {
                            markReadQuietly()
                        }
                    }
                    is Resource.Error -> _uiState.update {
                        it.copy(errorMessage = res.message)
                    }
                }
            }
        }
    }

    fun loadMoreMessages() {
        observeMessages(limit = _uiState.value.currentLimit + Constants.CHAT_PAGE_SIZE)
    }

    fun onMessageInputChange(text: String) {
        if (text.length <= Constants.MAX_CHAT_MESSAGE_LENGTH) {
            _uiState.update { it.copy(messageInput = text, errorMessage = null) }
        }
    }

    fun sendMessage() {
        val text = _uiState.value.messageInput.trim()
        if (text.isEmpty() || _uiState.value.isSending || !_uiState.value.canSendMessages) {
            return
        }
        viewModelScope.launch {
            chatRepository.sendMessage(conversationId, text).collect { res ->
                when (res) {
                    is Resource.Loading -> _uiState.update { it.copy(isSending = true, errorMessage = null) }
                    is Resource.Success -> _uiState.update {
                        it.copy(isSending = false, messageInput = "", errorMessage = null)
                    }
                    is Resource.Error -> _uiState.update {
                        it.copy(isSending = false, errorMessage = res.message)
                    }
                }
            }
        }
    }

    fun toggleBlockUser(block: Boolean) {
        viewModelScope.launch {
            chatRepository.toggleBlock(conversationId, block).collect { res ->
                if (res is Resource.Error) {
                    _uiState.update { it.copy(errorMessage = res.message) }
                }
            }
        }
    }

    fun openReportDialog() {
        _uiState.update { it.copy(showReportDialog = true) }
    }

    fun dismissReportDialog() {
        _uiState.update { it.copy(showReportDialog = false) }
    }

    fun submitChatAbuseReport(reason: AbuseReason, details: String) {
        val repo = moderationRepository ?: return
        viewModelScope.launch {
            repo.submitAbuseReport(AbuseTargetType.CHAT, conversationId, reason, details).collect { res ->
                when (res) {
                    is Resource.Loading -> _uiState.update { it.copy(isSubmittingAbuse = true, errorMessage = null) }
                    is Resource.Success -> _uiState.update {
                        it.copy(
                            isSubmittingAbuse = false,
                            showReportDialog = false,
                            actionMessage = "Conversation reported for moderation review."
                        )
                    }
                    is Resource.Error -> _uiState.update {
                        it.copy(isSubmittingAbuse = false, errorMessage = res.message)
                    }
                }
            }
        }
    }

    fun dismissError() {
        _uiState.update { it.copy(errorMessage = null, actionMessage = null) }
    }

    private fun markReadQuietly() {
        viewModelScope.launch {
            chatRepository.markConversationRead(conversationId).collect { }
        }
    }
}
