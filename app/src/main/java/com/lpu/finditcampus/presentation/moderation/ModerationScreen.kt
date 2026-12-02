package com.lpu.finditcampus.presentation.moderation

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
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import com.lpu.finditcampus.domain.model.AbuseReport
import com.lpu.finditcampus.domain.model.AbuseTargetType
import com.lpu.finditcampus.domain.repository.ModerationRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ModerationUiState(
    val reports: List<AbuseReport> = emptyList(),
    val isAdmin: Boolean = false,
    val isCheckingAccess: Boolean = true,
    val isLoading: Boolean = true,
    val isActionInProgress: Boolean = false,
    val message: String? = null,
    val errorMessage: String? = null
)

class ModerationViewModel(
    private val moderationRepository: ModerationRepository
) : ViewModel() {

    private val _uiState = MutableStateFlow(ModerationUiState())
    val uiState: StateFlow<ModerationUiState> = _uiState.asStateFlow()

    init {
        verifyAdminAndLoad()
    }

    private fun verifyAdminAndLoad() {
        viewModelScope.launch {
            val admin = moderationRepository.hasAdminClaim()
            _uiState.update { it.copy(isAdmin = admin, isCheckingAccess = false) }
            if (!admin) {
                _uiState.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = "Admin privileges are required to view the moderation queue."
                    )
                }
                return@launch
            }
            moderationRepository.observeOpenReports().collect { res ->
                when (res) {
                    is Resource.Loading -> _uiState.update { it.copy(isLoading = true, errorMessage = null) }
                    is Resource.Success -> _uiState.update {
                        it.copy(reports = res.data, isLoading = false, errorMessage = null)
                    }
                    is Resource.Error -> _uiState.update {
                        it.copy(isLoading = false, errorMessage = res.message)
                    }
                }
            }
        }
    }

    fun takeAction(reportId: String, action: String) {
        if (_uiState.value.isActionInProgress) return
        viewModelScope.launch {
            moderationRepository.moderateReport(reportId, action).collect { res ->
                when (res) {
                    is Resource.Loading -> _uiState.update { it.copy(isActionInProgress = true, errorMessage = null) }
                    is Resource.Success -> _uiState.update {
                        it.copy(isActionInProgress = false, message = "Moderation action applied: $action")
                    }
                    is Resource.Error -> _uiState.update {
                        it.copy(isActionInProgress = false, errorMessage = res.message)
                    }
                }
            }
        }
    }

    fun dismissMessages() {
        _uiState.update { it.copy(message = null, errorMessage = null) }
    }
}

@Composable
fun ModerationScreen(
    viewModel: ModerationViewModel,
    onNavigateBack: () -> Unit
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(uiState.message, uiState.errorMessage) {
        uiState.message?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.dismissMessages()
        }
        uiState.errorMessage?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.dismissMessages()
        }
    }

    Scaffold(
        topBar = {
            FindItTopBar(
                title = "Moderation Queue",
                canNavigateBack = true,
                onNavigateBack = onNavigateBack
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = MaterialTheme.colorScheme.background
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            when {
                uiState.isCheckingAccess || uiState.isLoading -> LoadingIndicator()
                !uiState.isAdmin -> {
                    Text(
                        text = uiState.errorMessage ?: "Unauthorized.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(24.dp)
                    )
                }
                uiState.reports.isEmpty() -> {
                    Text(
                        text = "No open safety reports.",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.align(Alignment.Center)
                    )
                }
                else -> {
                    LazyColumn(
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        items(uiState.reports, key = { it.reportId }) { report ->
                            ModerationReportCard(
                                report = report,
                                busy = uiState.isActionInProgress,
                                onDismiss = { viewModel.takeAction(report.reportId, "DISMISS") },
                                onHideTarget = {
                                    val action = if (report.targetType == AbuseTargetType.CHAT) {
                                        "RESTRICT_CHAT"
                                    } else {
                                        "HIDE_ITEM"
                                    }
                                    viewModel.takeAction(report.reportId, action)
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModerationReportCard(
    report: AbuseReport,
    busy: Boolean,
    onDismiss: () -> Unit,
    onHideTarget: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = "${report.targetType.name} • ${report.reason.label}",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Target ID: ${report.targetId}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (report.details.isNotBlank()) {
                Spacer(modifier = Modifier.height(6.dp))
                Text(text = report.details, style = MaterialTheme.typography.bodyMedium)
            }
            Spacer(modifier = Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onDismiss,
                    enabled = !busy,
                    modifier = Modifier.weight(1f)
                ) { Text("Dismiss") }

                if (report.targetType != AbuseTargetType.CLAIM) {
                    Button(
                        onClick = onHideTarget,
                        enabled = !busy,
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(if (report.targetType == AbuseTargetType.CHAT) "Lock Chat" else "Hide Item")
                    }
                }
            }
        }
    }
}
