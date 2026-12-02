package com.lpu.finditcampus.presentation.item.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lpu.finditcampus.core.components.CampusAsyncImage
import com.lpu.finditcampus.core.components.FindItButton
import com.lpu.finditcampus.core.components.FindItTopBar
import com.lpu.finditcampus.core.components.ItemStatusBadge
import com.lpu.finditcampus.core.components.ItemTypeBadge
import com.lpu.finditcampus.core.components.LoadingIndicator
import com.lpu.finditcampus.core.components.RecoveryTimelineSection
import com.lpu.finditcampus.core.components.ReportAbuseDialog
import com.lpu.finditcampus.domain.model.ItemStatus
import com.lpu.finditcampus.domain.model.ItemType
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ItemDetailScreen(
    viewModel: ItemDetailViewModel,
    onNavigateBack: () -> Unit,
    onNavigateToEdit: (String) -> Unit,
    onItemDeleted: () -> Unit,
    onOpenClaim: (String) -> Unit = {}
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.loadItem()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(uiState.isDeletedSuccessfully) {
        if (uiState.isDeletedSuccessfully) {
            onItemDeleted()
        }
    }

    LaunchedEffect(uiState.submittedClaimId) {
        uiState.submittedClaimId?.let { claimId ->
            viewModel.consumeSubmittedClaimId()
            onOpenClaim(claimId)
        }
    }

    LaunchedEffect(uiState.generalMessage, uiState.generalError) {
        uiState.generalMessage?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.dismissMessages()
        }
        uiState.generalError?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.dismissMessages()
        }
    }

    if (uiState.showReportAbuseDialog) {
        ReportAbuseDialog(
            targetLabel = "Report Listing",
            isSubmitting = uiState.isSubmittingAbuse,
            onDismiss = viewModel::dismissReportAbuseDialog,
            onSubmit = viewModel::submitAbuseReport
        )
    }

    if (uiState.showClaimDialog) {
        AlertDialog(
            onDismissRequest = viewModel::dismissClaimDialog,
            title = { Text("Submit Ownership Claim") },
            text = {
                Column {
                    Text(
                        text = "Provide private identifying details (unique marks, stickers, or accessories) so the finder can verify ownership. This is never shown publicly.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    if (!uiState.linkedLostItemId.isNullOrBlank() || !uiState.linkedMatchId.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "This claim is linked to your matched lost report so both reports update automatically on handover.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    OutlinedTextField(
                        value = uiState.claimAnswerInput,
                        onValueChange = viewModel::onClaimAnswerChange,
                        label = { Text("Private identifying proof") },
                        isError = uiState.claimAnswerError != null,
                        minLines = 3,
                        maxLines = 5,
                        modifier = Modifier.fillMaxWidth()
                    )
                    uiState.claimAnswerError?.let { err ->
                        Text(
                            text = err,
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                }
            },
            confirmButton = {
                FindItButton(
                    text = "Submit Claim",
                    onClick = viewModel::submitClaim,
                    isLoading = uiState.isSubmittingClaim,
                    modifier = Modifier.width(140.dp)
                )
            },
            dismissButton = {
                TextButton(
                    onClick = viewModel::dismissClaimDialog,
                    enabled = !uiState.isSubmittingClaim
                ) {
                    Text("Cancel")
                }
            }
        )
    }

    if (uiState.showDeleteConfirmDialog) {
        AlertDialog(
            onDismissRequest = viewModel::dismissDeleteDialog,
            icon = {
                Icon(
                    imageVector = Icons.Default.Warning,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(32.dp)
                )
            },
            title = { Text("Delete This Report?") },
            text = { Text("This report and any uploaded photographs will be permanently deleted.") },
            confirmButton = {
                FindItButton(
                    text = "Delete",
                    onClick = viewModel::confirmDelete,
                    isLoading = uiState.isActionInProgress,
                    containerColor = MaterialTheme.colorScheme.error,
                    modifier = Modifier.width(100.dp)
                )
            },
            dismissButton = {
                TextButton(
                    onClick = viewModel::dismissDeleteDialog,
                    enabled = !uiState.isActionInProgress
                ) {
                    Text("Cancel")
                }
            }
        )
    }

    Scaffold(
        topBar = {
            FindItTopBar(
                title = uiState.item?.title ?: "Report Details",
                canNavigateBack = true,
                onNavigateBack = onNavigateBack,
                actions = {
                    if (uiState.isOwner && uiState.item != null) {
                        IconButton(onClick = { onNavigateToEdit(uiState.item!!.itemId) }) {
                            Icon(Icons.Default.Edit, contentDescription = "Edit")
                        }
                        IconButton(onClick = viewModel::promptDelete) {
                            Icon(Icons.Default.Delete, contentDescription = "Delete", tint = MaterialTheme.colorScheme.error)
                        }
                    } else if (uiState.item != null) {
                        IconButton(onClick = viewModel::openReportAbuseDialog) {
                            Icon(Icons.Default.Flag, contentDescription = "Report Abuse")
                        }
                    }
                }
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
                uiState.isLoading && uiState.item == null -> {
                    LoadingIndicator()
                }
                uiState.item != null -> {
                    val item = uiState.item!!
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .padding(20.dp)
                    ) {
                        // Image Section
                        val validImages = remember(item.images) {
                            item.images.filter { it.url.isNotBlank() }
                        }
                        if (validImages.isNotEmpty()) {
                            var selectedImageIndex by remember(item.itemId) { mutableIntStateOf(0) }
                            val safeIndex = selectedImageIndex.coerceIn(0, validImages.lastIndex)
                            CampusAsyncImage(
                                imageUrl = validImages[safeIndex].url,
                                contentDescription = item.title,
                                contentScale = ContentScale.Crop,
                                errorLabel = "Image unavailable",
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(240.dp)
                                    .clip(RoundedCornerShape(16.dp))
                            )
                            if (validImages.size > 1) {
                                Spacer(modifier = Modifier.height(10.dp))
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    itemsIndexed(validImages) { index, img ->
                                        CampusAsyncImage(
                                            imageUrl = img.url,
                                            contentDescription = "Photo ${index + 1}",
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier
                                                .size(64.dp)
                                                .clip(RoundedCornerShape(10.dp))
                                                .border(
                                                    width = if (index == safeIndex) 2.dp else 1.dp,
                                                    color = if (index == safeIndex) {
                                                        MaterialTheme.colorScheme.primary
                                                    } else {
                                                        MaterialTheme.colorScheme.outlineVariant
                                                    },
                                                    shape = RoundedCornerShape(10.dp)
                                                )
                                                .clickable { selectedImageIndex = index }
                                        )
                                    }
                                }
                            }
                        } else {
                            CampusAsyncImage(
                                imageUrl = null,
                                contentDescription = "No photograph uploaded",
                                emptyLabel = "No photograph uploaded",
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(180.dp)
                                    .clip(RoundedCornerShape(16.dp))
                            )
                        }

                        Spacer(modifier = Modifier.height(16.dp))

                        // Badges Row
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            ItemTypeBadge(type = item.type)
                            ItemStatusBadge(status = item.status)
                        }

                        Spacer(modifier = Modifier.height(12.dp))

                        // Title
                        Text(
                            text = item.title,
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold
                        )

                        Spacer(modifier = Modifier.height(16.dp))

                        // Metadata Card
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                        ) {
                            Column(modifier = Modifier.padding(16.dp)) {
                                DetailRow(
                                    icon = Icons.Default.Category,
                                    label = "Category",
                                    value = item.category.displayName
                                )
                                Spacer(modifier = Modifier.height(12.dp))
                                DetailRow(
                                    icon = Icons.Default.LocationOn,
                                    label = "Campus Location",
                                    value = "${item.location.name} (${item.location.area})"
                                )
                                Spacer(modifier = Modifier.height(12.dp))
                                val dateStr = remember(item.reportedDate) {
                                    SimpleDateFormat("dd MMMM yyyy", Locale.getDefault()).format(Date(item.reportedDate))
                                }
                                DetailRow(
                                    icon = Icons.Default.DateRange,
                                    label = if (item.type.name == "LOST") "Date of Loss" else "Date Discovered",
                                    value = dateStr
                                )
                            }
                        }

                        Spacer(modifier = Modifier.height(20.dp))

                        // Description Section
                        Text(
                            text = "Item Description",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = item.description,
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f),
                            lineHeight = MaterialTheme.typography.bodyLarge.lineHeight
                        )

                        Spacer(modifier = Modifier.height(28.dp))

                        // Non-owner claim action on active FOUND item
                        if (!uiState.isOwner &&
                            item.type == ItemType.FOUND &&
                            item.status == ItemStatus.ACTIVE
                        ) {
                            FindItButton(
                                text = "Submit Ownership Claim",
                                onClick = viewModel::openClaimDialog,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Spacer(modifier = Modifier.height(16.dp))
                        }

                        // Recovery Timeline
                        RecoveryTimelineSection(
                            events = uiState.timelineEvents,
                            isLoading = uiState.isTimelineLoading,
                            errorMessage = uiState.timelineError
                        )

                        Spacer(modifier = Modifier.height(20.dp))

                        // Owner Actions
                        if (uiState.isOwner) {
                            if (item.status == ItemStatus.CLAIM_PENDING) {
                                Card(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(12.dp),
                                    colors = CardDefaults.cardColors(
                                        containerColor = MaterialTheme.colorScheme.surfaceVariant
                                    )
                                ) {
                                    Text(
                                        text = "A verification claim is in progress. Review the claim and confirm handover in My Activity -> Claims to resolve this report.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(12.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.height(12.dp))
                            } else if (item.status.canClientTransitionTo(ItemStatus.RECOVERED)) {
                                FindItButton(
                                    text = "Mark Item as Recovered",
                                    onClick = viewModel::markAsRecovered,
                                    isLoading = uiState.isActionInProgress,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Spacer(modifier = Modifier.height(12.dp))
                            }

                            OutlinedButton(
                                onClick = { onNavigateToEdit(item.itemId) },
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Edit Report Information")
                            }

                            Spacer(modifier = Modifier.height(12.dp))

                            OutlinedButton(
                                onClick = viewModel::promptDelete,
                                modifier = Modifier.fillMaxWidth(),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Delete Report")
                            }
                        }

                        Spacer(modifier = Modifier.height(32.dp))
                    }
                }
                else -> {
                    // Not found or error
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text(
                            text = uiState.generalError ?: "Report not found.",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Spacer(modifier = Modifier.height(16.dp))
                        FindItButton(
                            text = "Go Back",
                            onClick = onNavigateBack,
                            modifier = Modifier.width(140.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    value: String
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp)
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
            )
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium
            )
        }
    }
}
