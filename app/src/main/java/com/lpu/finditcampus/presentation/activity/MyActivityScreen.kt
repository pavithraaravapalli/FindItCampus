package com.lpu.finditcampus.presentation.activity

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lpu.finditcampus.core.components.ClaimStatusBadge
import com.lpu.finditcampus.core.components.FindItTopBar
import com.lpu.finditcampus.core.components.ItemStatusBadge
import com.lpu.finditcampus.domain.model.Item
import com.lpu.finditcampus.domain.model.ItemClaim
import com.lpu.finditcampus.domain.model.ItemStatus
import com.lpu.finditcampus.presentation.chat.ChatListContent
import com.lpu.finditcampus.presentation.chat.ChatListViewModel
import com.lpu.finditcampus.presentation.claims.MyClaimsContent
import com.lpu.finditcampus.presentation.claims.MyClaimsViewModel
import com.lpu.finditcampus.presentation.item.myreports.MyReportsScreen
import com.lpu.finditcampus.presentation.item.myreports.MyReportsViewModel

@Composable
fun MyActivityScreen(
    myReportsViewModel: MyReportsViewModel,
    myClaimsViewModel: MyClaimsViewModel,
    chatListViewModel: ChatListViewModel,
    onNavigateToCreate: () -> Unit,
    onNavigateToDetail: (String) -> Unit,
    onNavigateToEdit: (String) -> Unit,
    onNavigateToMatches: () -> Unit,
    onOpenClaim: (String) -> Unit,
    onOpenConversation: (String) -> Unit,
    onNavigateToNotifications: () -> Unit,
    unreadNotificationsCount: Int = 0,
    modifier: Modifier = Modifier
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    val claimsState by myClaimsViewModel.uiState.collectAsStateWithLifecycle()
    val chatState by chatListViewModel.uiState.collectAsStateWithLifecycle()
    val reportsState by myReportsViewModel.uiState.collectAsStateWithLifecycle()

    Scaffold(
        modifier = modifier,
        topBar = {
            FindItTopBar(
                title = "My Activity",
                canNavigateBack = false,
                onNavigateBack = {},
                actions = {
                    IconButton(onClick = onNavigateToNotifications) {
                        if (unreadNotificationsCount > 0) {
                            BadgedBox(
                                badge = {
                                    Badge {
                                        Text(
                                            if (unreadNotificationsCount > 9) {
                                                "9+"
                                            } else {
                                                unreadNotificationsCount.toString()
                                            }
                                        )
                                    }
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Notifications,
                                    contentDescription = "Notifications"
                                )
                            }
                        } else {
                            Icon(
                                imageVector = Icons.Default.Notifications,
                                contentDescription = "Notifications"
                            )
                        }
                    }
                }
            )
        },
        containerColor = MaterialTheme.colorScheme.background
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            val unreadLabel = if (chatState.unreadCount > 0) {
                "Chats (${chatState.unreadCount})"
            } else {
                "Chats"
            }
            val tabs = listOf("Reports", "Claims", "History", unreadLabel)

            TabRow(selectedTabIndex = selectedTab) {
                tabs.forEachIndexed { index, title ->
                    Tab(
                        selected = selectedTab == index,
                        onClick = { selectedTab = index },
                        text = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    )
                }
            }

            when (selectedTab) {
                0 -> {
                    MyReportsScreen(
                        viewModel = myReportsViewModel,
                        onNavigateBack = {},
                        onNavigateToCreate = onNavigateToCreate,
                        onNavigateToDetail = onNavigateToDetail,
                        onNavigateToEdit = onNavigateToEdit,
                        onNavigateToMatches = onNavigateToMatches,
                        showTopBar = false
                    )
                }
                1 -> {
                    MyClaimsContent(
                        uiState = claimsState,
                        onOpenClaim = onOpenClaim,
                        onRetry = myClaimsViewModel::refresh
                    )
                }
                2 -> {
                    val closedClaims = claimsState.claims.filter { !it.status.isActive }
                    val resolvedReports = reportsState.items.filter {
                        it.status == ItemStatus.RECOVERED || it.status == ItemStatus.ARCHIVED
                    }
                    RecoveryHistoryContent(
                        closedClaims = closedClaims,
                        resolvedReports = resolvedReports,
                        onOpenClaim = onOpenClaim,
                        onOpenItem = onNavigateToDetail
                    )
                }
                else -> {
                    ChatListContent(
                        uiState = chatState,
                        onOpenConversation = onOpenConversation,
                        onRetry = chatListViewModel::refresh
                    )
                }
            }
        }
    }
}

@Composable
private fun RecoveryHistoryContent(
    closedClaims: List<ItemClaim>,
    resolvedReports: List<Item>,
    onOpenClaim: (String) -> Unit,
    onOpenItem: (String) -> Unit
) {
    if (closedClaims.isEmpty() && resolvedReports.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "Completed handovers, recovered items, and resolved claims will appear here.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (closedClaims.isNotEmpty()) {
            item(key = "hdr_claims") {
                Text(
                    text = "Closed Ownership Claims (${closedClaims.size})",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
            }
            items(closedClaims, key = { "claim_${it.claimId}" }) { claim ->
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenClaim(claim.claimId) },
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Claim ${claim.claimId.take(8)}...",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "Item: ${claim.foundItemId}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        ClaimStatusBadge(status = claim.status)
                    }
                }
            }
        }

        if (resolvedReports.isNotEmpty()) {
            item(key = "hdr_reports") {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Resolved Reports (${resolvedReports.size})",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold
                )
            }
            items(resolvedReports, key = { "item_${it.itemId}" }) { item ->
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenItem(item.itemId) },
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = item.title,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = item.location.name,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        ItemStatusBadge(status = item.status)
                    }
                }
            }
        }
    }
}
