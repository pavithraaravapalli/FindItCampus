package com.lpu.finditcampus.presentation.notifications

import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.lpu.finditcampus.core.common.Resource
import com.lpu.finditcampus.core.components.FindItTopBar
import com.lpu.finditcampus.core.components.LoadingIndicator
import com.lpu.finditcampus.domain.model.AppNotification
import com.lpu.finditcampus.domain.model.NotificationPreferences
import com.lpu.finditcampus.domain.repository.NotificationRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class NotificationsUiState(
    val notifications: List<AppNotification> = emptyList(),
    val preferences: NotificationPreferences = NotificationPreferences(),
    val isLoading: Boolean = true,
    val isUpdatingPrefs: Boolean = false,
    val errorMessage: String? = null
)

class NotificationsViewModel(
    private val notificationRepository: NotificationRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(NotificationsUiState())
    val uiState: StateFlow<NotificationsUiState> = _uiState.asStateFlow()

    init {
        observeAlerts()
        observePrefs()
    }

    private fun observeAlerts() {
        viewModelScope.launch {
            notificationRepository.observeNotifications().collect { res ->
                when (res) {
                    is Resource.Loading -> _uiState.update {
                        it.copy(isLoading = it.notifications.isEmpty(), errorMessage = null)
                    }
                    is Resource.Success -> _uiState.update {
                        it.copy(notifications = res.data, isLoading = false, errorMessage = null)
                    }
                    is Resource.Error -> _uiState.update {
                        it.copy(isLoading = false, errorMessage = res.message)
                    }
                }
            }
        }
    }

    private fun observePrefs() {
        viewModelScope.launch {
            notificationRepository.observePreferences().collect { res ->
                if (res is Resource.Success) {
                    _uiState.update { it.copy(preferences = res.data) }
                }
            }
        }
    }

    fun updatePreferences(updated: NotificationPreferences) {
        _uiState.update { it.copy(preferences = updated) }
        viewModelScope.launch {
            notificationRepository.updatePreferences(updated).collect { res ->
                when (res) {
                    is Resource.Loading -> _uiState.update { it.copy(isUpdatingPrefs = true) }
                    is Resource.Success -> _uiState.update { it.copy(isUpdatingPrefs = false) }
                    is Resource.Error -> _uiState.update {
                        it.copy(isUpdatingPrefs = false, errorMessage = res.message)
                    }
                }
            }
        }
    }

    fun markAsRead(notificationId: String) {
        viewModelScope.launch {
            notificationRepository.markAsRead(notificationId).collect { }
        }
    }

    fun dismissError() {
        _uiState.update { it.copy(errorMessage = null) }
    }
}

@Composable
fun NotificationCenterScreen(
    viewModel: NotificationsViewModel,
    onNavigateBack: () -> Unit,
    onOpenDeepLink: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(uiState.errorMessage) {
        uiState.errorMessage?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.dismissError()
        }
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            FindItTopBar(
                title = "Notifications & Preferences",
                canNavigateBack = true,
                onNavigateBack = onNavigateBack
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = MaterialTheme.colorScheme.background
    ) { paddingValues ->
        if (uiState.isLoading && uiState.notifications.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
            ) { LoadingIndicator() }
            return@Scaffold
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "prefs_card") {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "Alert Preferences",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        val prefs = uiState.preferences
                        PreferenceToggleRow("AI Match Suggestions", prefs.matchesEnabled) {
                            viewModel.updatePreferences(prefs.copy(matchesEnabled = it))
                        }
                        PreferenceToggleRow("In-App Chat Messages", prefs.chatEnabled) {
                            viewModel.updatePreferences(prefs.copy(chatEnabled = it))
                        }
                        PreferenceToggleRow("Ownership Claim Updates", prefs.claimsEnabled) {
                            viewModel.updatePreferences(prefs.copy(claimsEnabled = it))
                        }
                        PreferenceToggleRow("Recovery & Status Updates", prefs.statusEnabled) {
                            viewModel.updatePreferences(prefs.copy(statusEnabled = it))
                        }
                    }
                }
            }

            item(key = "history_header") {
                Text(
                    text = "Recent Alerts",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }

            if (uiState.notifications.isEmpty()) {
                item(key = "empty_alerts") {
                    Text(
                        text = "You are all caught up. Alerts for AI matches, claims, chat, and handover updates will appear here.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                items(uiState.notifications, key = { it.notificationId }) { alert ->
                    NotificationItemCard(
                        alert = alert,
                        onClick = {
                            if (!alert.read) {
                                viewModel.markAsRead(alert.notificationId)
                            }
                            if (alert.deepLinkRoute.isNotBlank()) {
                                onOpenDeepLink(alert.deepLinkRoute)
                            }
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun PreferenceToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = label, style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
}

@Composable
private fun NotificationItemCard(
    alert: AppNotification,
    onClick: () -> Unit
) {
    val dateFormat = SimpleDateFormat("MMM dd, hh:mm a", Locale.getDefault())
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (alert.read) {
                MaterialTheme.colorScheme.surface
            } else {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
            }
        )
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                ) {
                    Text(
                        text = alert.type.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
                if (!alert.read) {
                    Text(
                        text = "Unread",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = alert.title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = if (alert.read) FontWeight.Medium else FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = alert.body,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            alert.createdAt?.let { ts ->
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = dateFormat.format(Date(ts)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
