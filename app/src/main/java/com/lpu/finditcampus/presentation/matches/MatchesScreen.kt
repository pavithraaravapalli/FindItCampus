package com.lpu.finditcampus.presentation.matches

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lpu.finditcampus.core.components.CampusAsyncImage
import com.lpu.finditcampus.core.components.FindItButton
import com.lpu.finditcampus.core.components.FindItTopBar
import com.lpu.finditcampus.core.components.ItemStatusBadge
import com.lpu.finditcampus.core.components.ItemTypeBadge
import com.lpu.finditcampus.core.components.LoadingIndicator
import com.lpu.finditcampus.core.components.primaryImageUrl
import com.lpu.finditcampus.domain.model.Item
import com.lpu.finditcampus.domain.model.ItemStatus
import com.lpu.finditcampus.domain.model.ItemType
import com.lpu.finditcampus.domain.model.MatchSuggestion
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun MatchesScreen(
    viewModel: MatchesViewModel,
    onNavigateBack: () -> Unit,
    onNavigateToDetail: (String) -> Unit,
    onVerifyAndClaim: ((itemId: String, matchId: String?, lostItemId: String?) -> Unit)? = null,
    onOpenChat: ((MatchSuggestion) -> Unit)? = null,
    showBackButton: Boolean = true,
    modifier: Modifier = Modifier
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(uiState.errorMessage, uiState.actionMessage, uiState.suggestions.isNotEmpty()) {
        if (uiState.actionMessage != null) {
            snackbarHostState.showSnackbar(uiState.actionMessage!!)
            viewModel.dismissError()
        } else if (uiState.errorMessage != null && uiState.suggestions.isNotEmpty()) {
            snackbarHostState.showSnackbar(uiState.errorMessage!!)
            viewModel.dismissError()
        }
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            FindItTopBar(
                title = "AI Match Suggestions",
                canNavigateBack = showBackButton,
                onNavigateBack = onNavigateBack,
                actions = {
                    if (uiState.isRefreshing) {
                        CircularProgressIndicator(
                            modifier = Modifier
                                .padding(end = 12.dp)
                                .size(20.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        IconButton(onClick = { viewModel.refresh() }) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "Refresh Matches"
                            )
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
                uiState.isLoading && uiState.suggestions.isEmpty() -> {
                    LoadingIndicator()
                }

                uiState.errorMessage != null && uiState.suggestions.isEmpty() -> {
                    ErrorMatchesView(
                        message = uiState.errorMessage!!,
                        onRetry = { viewModel.refresh() }
                    )
                }

                uiState.suggestions.isEmpty() -> {
                    EmptyMatchesView(onRefresh = { viewModel.refresh() })
                }

                else -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        item(key = "disclaimer_banner") {
                            SimilarityDisclaimerBanner()
                        }

                        items(
                            items = uiState.suggestions,
                            key = { it.match.matchId }
                        ) { suggestion ->
                            MatchSuggestionCard(
                                suggestion = suggestion,
                                onOpenItem = onNavigateToDetail,
                                onVerifyAndClaim = onVerifyAndClaim,
                                onOpenChat = onOpenChat,
                                onDismissMatch = { viewModel.dismissMatch(suggestion.match.matchId) },
                                isDismissing = uiState.dismissingMatchId == suggestion.match.matchId,
                                isOpeningChat = uiState.isOpeningChat
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SimilarityDisclaimerBanner() {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.Top
        ) {
            Icon(
                imageVector = Icons.Default.Info,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(18.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = "Scores reflect text similarity across title, category, and description. High similarity is not a guarantee of ownership—always verify details.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun MatchSuggestionCard(
    suggestion: MatchSuggestion,
    onOpenItem: (String) -> Unit,
    onVerifyAndClaim: ((itemId: String, matchId: String?, lostItemId: String?) -> Unit)? = null,
    onOpenChat: ((MatchSuggestion) -> Unit)? = null,
    onDismissMatch: (() -> Unit)? = null,
    isDismissing: Boolean = false,
    isOpeningChat: Boolean = false
) {
    val match = suggestion.match

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = match.category.displayName,
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold
                )

                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                ) {
                    Text(
                        text = "${match.similarityPercent}% Text Similarity",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            MatchedItemRow(
                label = if (suggestion.lostItem?.ownerId == suggestion.currentUserId) {
                    "Your Report"
                } else {
                    "Campus Report"
                },
                fallbackType = ItemType.LOST,
                fallbackId = match.lostItemId,
                item = suggestion.lostItem,
                onClick = { onOpenItem(match.lostItemId) }
            )

            HorizontalDivider(
                modifier = Modifier.padding(vertical = 10.dp),
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
            )

            MatchedItemRow(
                label = if (suggestion.foundItem?.ownerId == suggestion.currentUserId) {
                    "Your Report"
                } else {
                    "Campus Report"
                },
                fallbackType = ItemType.FOUND,
                fallbackId = match.foundItemId,
                item = suggestion.foundItem,
                onClick = { onOpenItem(match.foundItemId) }
            )

            Spacer(modifier = Modifier.height(14.dp))

            val canClaimFoundItem = suggestion.foundItem?.let {
                it.status == ItemStatus.ACTIVE && it.ownerId != suggestion.currentUserId
            } ?: false

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { onOpenItem(suggestion.primaryTargetItemId) },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "Open Report",
                        style = MaterialTheme.typography.labelLarge
                    )
                }

                if (canClaimFoundItem) {
                    val foundItemId = suggestion.foundItem?.itemId ?: suggestion.primaryTargetItemId
                    val linkedMatchId = match.matchId.takeIf { it.isNotBlank() }
                    val linkedLostItemId = match.lostItemId.takeIf { id ->
                        id.isNotBlank() &&
                            (suggestion.lostItem == null || suggestion.lostItem.ownerId == suggestion.currentUserId)
                    }
                    Button(
                        onClick = {
                            if (onVerifyAndClaim != null) {
                                onVerifyAndClaim(foundItemId, linkedMatchId, linkedLostItemId)
                            } else {
                                onOpenItem(foundItemId)
                            }
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.VerifiedUser,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Verify & Claim",
                            style = MaterialTheme.typography.labelLarge
                        )
                    }
                }
            }

            if (onOpenChat != null && suggestion.match.matchId.isNotBlank()) {
                Spacer(modifier = Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { onOpenChat(suggestion) },
                    enabled = !isOpeningChat,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Chat,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (isOpeningChat) "Opening Chat..." else "Open In-App Chat",
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }

            if (onDismissMatch != null && suggestion.match.matchId.isNotBlank()) {
                Spacer(modifier = Modifier.height(4.dp))
                TextButton(
                    onClick = onDismissMatch,
                    enabled = !isDismissing,
                    modifier = Modifier.align(Alignment.End)
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(if (isDismissing) "Dismissing..." else "Not a Match (Dismiss)")
                }
            }
        }
    }
}

@Composable
private fun MatchedItemRow(
    label: String,
    fallbackType: ItemType,
    fallbackId: String,
    item: Item?,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = fallbackId.isNotBlank(), onClick = onClick)
            .padding(vertical = 4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ItemTypeBadge(type = item?.type ?: fallbackType)
                if (item != null) {
                    ItemStatusBadge(status = item.status)
                }
            }

            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontWeight = FontWeight.Medium
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top
        ) {
            if (item != null) {
                CampusAsyncImage(
                    imageUrl = item.primaryImageUrl(),
                    contentDescription = item.title,
                    modifier = Modifier
                        .size(64.dp)
                        .clip(RoundedCornerShape(10.dp)),
                    contentScale = ContentScale.Crop
                )
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = item?.title ?: "${fallbackType.name.lowercase().replaceFirstChar { it.uppercase() }} Report ($fallbackId)",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                if (item != null && item.description.isNotBlank()) {
                    Spacer(modifier = Modifier.height(2.dp))
                    Text(
                        text = item.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        if (item != null) {
            Spacer(modifier = Modifier.height(6.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.LocationOn,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = item.location.name.ifBlank { "Campus" },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                val dateText = remember(item.reportedDate) {
                    SimpleDateFormat("dd MMM yyyy", Locale.getDefault())
                        .format(Date(item.reportedDate))
                }
                Text(
                    text = dateText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                )
            }
        }
    }
}

@Composable
private fun EmptyMatchesView(
    onRefresh: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(80.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.AutoAwesome,
                contentDescription = null,
                modifier = Modifier.size(40.dp),
                tint = MaterialTheme.colorScheme.primary
            )
        }

        Spacer(modifier = Modifier.height(18.dp))

        Text(
            text = "No Match Suggestions Yet",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(8.dp))

        Text(
            text = "When an active Lost or Found report from another student closely matches one of your active reports in the same category, it will appear here.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(20.dp))

        OutlinedButton(
            onClick = onRefresh,
            shape = RoundedCornerShape(10.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Refresh,
                contentDescription = null,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text("Check Again")
        }
    }
}

@Composable
private fun ErrorMatchesView(
    message: String,
    onRetry: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = Icons.Default.ErrorOutline,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier.size(48.dp)
        )

        Spacer(modifier = Modifier.height(14.dp))

        Text(
            text = "Unable to Load Matches",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(6.dp))

        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(20.dp))

        FindItButton(
            text = "Retry",
            onClick = onRetry,
            modifier = Modifier.width(140.dp)
        )
    }
}
