package com.lpu.finditcampus.presentation.claims

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lpu.finditcampus.core.components.ClaimStatusBadge
import com.lpu.finditcampus.core.components.FindItButton
import com.lpu.finditcampus.core.components.FindItTopBar
import com.lpu.finditcampus.core.components.LoadingIndicator
import com.lpu.finditcampus.core.components.RecoveryTimelineSection
import com.lpu.finditcampus.domain.model.ClaimStatus

@Composable
fun ClaimDetailScreen(
    viewModel: ClaimDetailViewModel,
    onNavigateBack: () -> Unit,
    onOpenItem: (String) -> Unit,
    onOpenChat: (String) -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(uiState.actionMessage, uiState.errorMessage) {
        uiState.actionMessage?.let {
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
                title = "Claim Verification",
                canNavigateBack = true,
                onNavigateBack = onNavigateBack
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = MaterialTheme.colorScheme.background
    ) { paddingValues ->
        when {
            uiState.isLoading && uiState.claim == null -> {
                LoadingIndicator(modifier = Modifier.padding(paddingValues))
            }
            uiState.claim == null -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(paddingValues)
                        .padding(24.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = uiState.errorMessage ?: "Claim not found.",
                        style = MaterialTheme.typography.titleMedium
                    )
                }
            }
            else -> {
                val claim = uiState.claim!!
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(paddingValues)
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Card(
                        shape = RoundedCornerShape(16.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = uiState.foundItem?.title ?: "Found Report",
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.weight(1f)
                                )
                                ClaimStatusBadge(status = claim.status)
                            }

                            Spacer(modifier = Modifier.height(10.dp))

                            Text(
                                text = "Verification Prompt",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = claim.verificationPrompt,
                                style = MaterialTheme.typography.bodyMedium
                            )

                            Spacer(modifier = Modifier.height(10.dp))

                            Text(
                                text = "Private Ownership Details (Visible Only to Claimant & Finder)",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = claim.privateAnswer,
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Medium
                            )

                            claim.reviewNote?.let { note ->
                                Spacer(modifier = Modifier.height(10.dp))
                                Text(
                                    text = "Finder Review Note: $note",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            Spacer(modifier = Modifier.height(14.dp))
                            OutlinedButton(
                                onClick = { onOpenItem(claim.foundItemId) },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("View Found Item Report")
                            }
                        }
                    }

                    if (uiState.isFinder &&
                        (claim.status == ClaimStatus.PENDING || claim.status == ClaimStatus.UNDER_REVIEW)
                    ) {
                        Card(
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    text = "Finder Verification Decision",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                OutlinedTextField(
                                    value = uiState.verificationPromptInput,
                                    onValueChange = viewModel::onVerificationPromptChange,
                                    label = { Text("Request specific proof detail (optional)") },
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(12.dp)
                                )
                                OutlinedTextField(
                                    value = uiState.reviewNoteInput,
                                    onValueChange = viewModel::onReviewNoteChange,
                                    label = { Text("Optional review note") },
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(12.dp)
                                )
                                if (claim.status == ClaimStatus.PENDING) {
                                    OutlinedButton(
                                        onClick = viewModel::markUnderReview,
                                        enabled = !uiState.isActionInProgress,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text("Mark Under Review")
                                    }
                                }
                                FindItButton(
                                    text = "Approve Ownership Claim",
                                    onClick = viewModel::approveClaim,
                                    isLoading = uiState.isActionInProgress
                                )
                                OutlinedButton(
                                    onClick = viewModel::rejectClaim,
                                    enabled = !uiState.isActionInProgress,
                                    colors = ButtonDefaults.outlinedButtonColors(
                                        contentColor = MaterialTheme.colorScheme.error
                                    ),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text("Reject Claim")
                                }
                            }
                        }
                    }

                    if (uiState.isFinder && claim.status == ClaimStatus.APPROVED) {
                        FindItButton(
                            text = "Confirm Handover & Mark Recovered",
                            onClick = viewModel::completeHandover,
                            isLoading = uiState.isActionInProgress
                        )
                    }

                    if (uiState.isClaimant && claim.status == ClaimStatus.UNDER_REVIEW) {
                        Card(
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                        ) {
                            Column(
                                modifier = Modifier.padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    text = "Respond to Verification Request",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "The finder requested additional verification: ${claim.verificationPrompt}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                OutlinedTextField(
                                    value = uiState.followUpAnswerInput,
                                    onValueChange = viewModel::onFollowUpAnswerChange,
                                    label = { Text("Updated private verification proof") },
                                    isError = uiState.followUpAnswerError != null,
                                    minLines = 3,
                                    maxLines = 5,
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(12.dp)
                                )
                                uiState.followUpAnswerError?.let { err ->
                                    Text(
                                        text = err,
                                        color = MaterialTheme.colorScheme.error,
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                                FindItButton(
                                    text = "Submit Updated Proof",
                                    onClick = viewModel::submitFollowUpResponse,
                                    isLoading = uiState.isActionInProgress
                                )
                            }
                        }
                    }

                    if (uiState.isClaimant &&
                        (claim.status == ClaimStatus.PENDING || claim.status == ClaimStatus.UNDER_REVIEW)
                    ) {
                        OutlinedButton(
                            onClick = viewModel::cancelClaim,
                            enabled = !uiState.isActionInProgress,
                            colors = ButtonDefaults.outlinedButtonColors(
                                contentColor = MaterialTheme.colorScheme.error
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text("Cancel My Claim")
                        }
                    }

                    OutlinedButton(
                        onClick = { onOpenChat(claim.claimId) },
                        enabled = !uiState.isActionInProgress,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Open In-App Handover Chat")
                    }

                    RecoveryTimelineSection(
                        events = uiState.timelineEvents,
                        isLoading = false,
                        errorMessage = null
                    )
                }
            }
        }
    }
}
