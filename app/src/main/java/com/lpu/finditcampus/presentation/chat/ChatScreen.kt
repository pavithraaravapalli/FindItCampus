package com.lpu.finditcampus.presentation.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lpu.finditcampus.core.common.Constants
import com.lpu.finditcampus.core.components.FindItTopBar
import com.lpu.finditcampus.core.components.LoadingIndicator
import com.lpu.finditcampus.core.components.ReportAbuseDialog
import com.lpu.finditcampus.domain.model.ChatMessage
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ChatScreen(
    viewModel: ChatViewModel,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(uiState.errorMessage, uiState.actionMessage, uiState.conversation != null) {
        if (uiState.actionMessage != null) {
            snackbarHostState.showSnackbar(uiState.actionMessage!!)
            viewModel.dismissError()
        } else if (uiState.errorMessage != null && uiState.conversation != null) {
            snackbarHostState.showSnackbar(uiState.errorMessage!!)
            viewModel.dismissError()
        }
    }

    if (uiState.showReportDialog) {
        ReportAbuseDialog(
            targetLabel = "Conversation",
            isSubmitting = uiState.isSubmittingAbuse,
            onDismiss = viewModel::dismissReportDialog,
            onSubmit = viewModel::submitChatAbuseReport
        )
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            FindItTopBar(
                title = uiState.conversation?.itemTitle?.ifBlank { "Item Chat" } ?: "Item Chat",
                canNavigateBack = true,
                onNavigateBack = onNavigateBack,
                actions = {
                    val conv = uiState.conversation
                    if (conv != null) {
                        IconButton(
                            onClick = { viewModel.toggleBlockUser(!uiState.isBlockedByCurrentUser) }
                        ) {
                            Icon(
                                imageVector = Icons.Default.Block,
                                contentDescription = if (uiState.isBlockedByCurrentUser) "Unblock User" else "Block User",
                                tint = if (uiState.isBlockedByCurrentUser) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                        IconButton(onClick = viewModel::openReportDialog) {
                            Icon(
                                imageVector = Icons.Default.Flag,
                                contentDescription = "Report Conversation"
                            )
                        }
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = MaterialTheme.colorScheme.background
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            if (uiState.isLoading && uiState.conversation == null) {
                Box(modifier = Modifier.fillMaxSize()) {
                    LoadingIndicator()
                }
                return@Column
            }

            if (!uiState.isLoading && uiState.conversation == null) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = uiState.errorMessage ?: "Unable to load conversation.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error
                    )
                    Spacer(modifier = Modifier.height(12.dp))
                    Button(onClick = viewModel::retry) {
                        Text("Retry")
                    }
                }
                return@Column
            }

            if (uiState.isReadOnly) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "This report is resolved. Chat is read-only for record safety.",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            } else if (uiState.isBlocked) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (uiState.isBlockedByCurrentUser) {
                                "You blocked messages in this thread."
                            } else {
                                "Messaging has been paused in this thread."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f)
                        )
                        if (uiState.isBlockedByCurrentUser) {
                            TextButton(onClick = { viewModel.toggleBlockUser(false) }) {
                                Text("Unblock")
                            }
                        }
                    }
                }
            }

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (uiState.canLoadMore) {
                    item(key = "load_more") {
                        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            TextButton(onClick = viewModel::loadMoreMessages) {
                                Text("Load earlier messages")
                            }
                        }
                    }
                }

                if (uiState.messages.isEmpty()) {
                    item(key = "empty_chat") {
                        Text(
                            text = "Discuss pickup spot, public campus landmarks (Central Library, UniCentre, Hostels), or verification timing safely.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 24.dp)
                        )
                    }
                } else {
                    items(uiState.messages, key = { it.messageId }) { msg ->
                        ChatBubble(
                            message = msg,
                            isOwnMessage = msg.senderId == uiState.currentUserId
                        )
                    }
                }
            }

            Surface(
                tonalElevation = 3.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedTextField(
                        value = uiState.messageInput,
                        onValueChange = viewModel::onMessageInputChange,
                        enabled = uiState.canSendMessages,
                        placeholder = {
                            Text(
                                if (uiState.canSendMessages) {
                                    "Type a message (max ${Constants.MAX_CHAT_MESSAGE_LENGTH} chars)"
                                } else {
                                    "Messaging disabled"
                                }
                            )
                        },
                        maxLines = 3,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    IconButton(
                        onClick = viewModel::sendMessage,
                        enabled = uiState.canSendMessages &&
                            uiState.messageInput.isNotBlank() &&
                            !uiState.isSending
                    ) {
                        if (uiState.isSending) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Send,
                                contentDescription = "Send Message",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatBubble(
    message: ChatMessage,
    isOwnMessage: Boolean
) {
    val timeFormat = SimpleDateFormat("hh:mm a", Locale.getDefault())
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isOwnMessage) Arrangement.End else Arrangement.Start
    ) {
        Surface(
            shape = RoundedCornerShape(
                topStart = 14.dp,
                topEnd = 14.dp,
                bottomStart = if (isOwnMessage) 14.dp else 4.dp,
                bottomEnd = if (isOwnMessage) 4.dp else 14.dp
            ),
            color = if (isOwnMessage) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            },
            modifier = Modifier.widthIn(max = 280.dp)
        ) {
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                Text(
                    text = message.text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (isOwnMessage) {
                        MaterialTheme.colorScheme.onPrimary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
                message.sentAt?.let { ts ->
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = timeFormat.format(Date(ts)),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Normal,
                        color = (if (isOwnMessage) {
                            MaterialTheme.colorScheme.onPrimary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }).copy(alpha = 0.75f)
                    )
                }
            }
        }
    }
}
