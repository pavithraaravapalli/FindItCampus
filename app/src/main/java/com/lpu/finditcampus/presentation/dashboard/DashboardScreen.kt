package com.lpu.finditcampus.presentation.dashboard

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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.AddCircleOutline
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircleOutline
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lpu.finditcampus.core.common.ReportedDateUtils
import com.lpu.finditcampus.core.components.CampusAsyncImage
import com.lpu.finditcampus.core.components.FindItTopBar
import com.lpu.finditcampus.core.components.ItemStatusBadge
import com.lpu.finditcampus.core.components.ItemTypeBadge
import com.lpu.finditcampus.core.components.LoadingIndicator
import com.lpu.finditcampus.core.components.primaryImageUrl
import com.lpu.finditcampus.core.theme.BrandNavy
import com.lpu.finditcampus.core.theme.BrandOrange
import com.lpu.finditcampus.core.theme.WarmWhite
import com.lpu.finditcampus.domain.model.AppNotification
import com.lpu.finditcampus.domain.model.ClaimStatus
import com.lpu.finditcampus.domain.model.Item
import com.lpu.finditcampus.domain.model.ItemClaim
import com.lpu.finditcampus.domain.model.MatchSuggestion

@Composable
fun DashboardScreen(
    viewModel: DashboardViewModel,
    unreadNotificationsCount: Int = 0,
    onReportLost: () -> Unit,
    onReportFound: () -> Unit,
    onNavigateToExplore: () -> Unit,
    onNavigateToActivity: () -> Unit,
    onNavigateToMatches: () -> Unit,
    onNavigateToDetail: (String) -> Unit,
    onOpenClaim: (String) -> Unit,
    onNavigateToNotifications: () -> Unit,
    onNavigateToHelpDesk: () -> Unit,
    modifier: Modifier = Modifier
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val badgeCount = maxOf(unreadNotificationsCount, uiState.unreadNotificationsCount)

    LaunchedEffect(uiState.errorMessage) {
        uiState.errorMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.dismissError()
        }
    }

    Scaffold(
        modifier = modifier,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            FindItTopBar(
                title = "FindIt Campus",
                canNavigateBack = false,
                onNavigateBack = {},
                actions = {
                    IconButton(onClick = viewModel::refresh) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Refresh dashboard"
                        )
                    }
                    IconButton(onClick = onNavigateToNotifications) {
                        BadgedBox(
                            badge = {
                                if (badgeCount > 0) {
                                    Badge {
                                        Text(if (badgeCount > 99) "99+" else badgeCount.toString())
                                    }
                                }
                            }
                        ) {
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
        if (uiState.isLoading &&
            uiState.recentReports.isEmpty() &&
            uiState.recentClaims.isEmpty() &&
            uiState.matchHighlights.isEmpty()
        ) {
            LoadingIndicator(modifier = Modifier.padding(paddingValues))
            return@Scaffold
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item(key = "welcome_hero") {
                DashboardWelcomeCard(
                    firstName = uiState.firstName,
                    unreadAlerts = badgeCount,
                    matchCount = uiState.matchHighlights.size,
                    onNavigateToExplore = onNavigateToExplore
                )
            }

            item(key = "quick_actions") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Button(
                        onClick = onReportLost,
                        modifier = Modifier
                            .weight(1f)
                            .height(52.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = BrandOrange,
                            contentColor = WarmWhite
                        )
                    ) {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Report Lost",
                            fontWeight = FontWeight.Bold
                        )
                    }

                    Button(
                        onClick = onReportFound,
                        modifier = Modifier
                            .weight(1f)
                            .height(52.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = BrandNavy,
                            contentColor = WarmWhite
                        )
                    ) {
                        Icon(
                            imageVector = Icons.Default.AddCircleOutline,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Report Found",
                            fontWeight = FontWeight.Bold
                        )
                    }
                }
            }

            item(key = "stats_grid") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SectionHeader(
                        title = "Your Recovery Summary",
                        actionLabel = "My Activity",
                        onAction = onNavigateToActivity
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        StatMetricCard(
                            label = "My Lost Reports",
                            value = uiState.myLostCount,
                            accent = BrandOrange,
                            onClick = onNavigateToActivity,
                            modifier = Modifier.weight(1f)
                        )
                        StatMetricCard(
                            label = "My Found Reports",
                            value = uiState.myFoundCount,
                            accent = BrandNavy,
                            onClick = onNavigateToActivity,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        StatMetricCard(
                            label = "Pending Claims",
                            value = uiState.pendingClaimsCount,
                            accent = Color(0xFFF57F17),
                            onClick = onNavigateToActivity,
                            modifier = Modifier.weight(1f)
                        )
                        StatMetricCard(
                            label = "Successful Reunions",
                            value = uiState.successfulReunionsCount,
                            accent = Color(0xFF2E7D32),
                            onClick = onNavigateToActivity,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            item(key = "ai_match_highlights") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SectionHeader(
                        title = "AI Match Highlights",
                        actionLabel = "See All",
                        onAction = onNavigateToMatches
                    )
                    if (uiState.matchHighlights.isEmpty()) {
                        EmptyDashboardCard(
                            icon = Icons.Default.AutoAwesome,
                            message = "No active AI match suggestions yet. Submit a Lost or Found report to find potential campus matches.",
                            actionLabel = "Explore Campus Reports",
                            onAction = onNavigateToExplore
                        )
                    } else {
                        uiState.matchHighlights.forEach { suggestion ->
                            MatchHighlightCard(
                                suggestion = suggestion,
                                onClick = {
                                    val targetId = suggestion.primaryTargetItemId
                                    if (targetId.isNotBlank()) {
                                        onNavigateToDetail(targetId)
                                    } else {
                                        onNavigateToMatches()
                                    }
                                }
                            )
                        }
                    }
                }
            }

            item(key = "recent_claims_and_reports") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SectionHeader(
                        title = "Recent Activity",
                        actionLabel = "View All",
                        onAction = onNavigateToActivity
                    )
                    if (uiState.recentReports.isEmpty() && uiState.recentClaims.isEmpty()) {
                        EmptyDashboardCard(
                            icon = Icons.Default.CheckCircleOutline,
                            message = "You haven't posted reports or submitted claims yet.",
                            actionLabel = "Browse Campus Reports",
                            onAction = onNavigateToExplore
                        )
                    } else {
                        uiState.recentClaims.forEach { claim ->
                            RecentClaimRow(
                                claim = claim,
                                onClick = { onOpenClaim(claim.claimId) }
                            )
                        }
                        uiState.recentReports.forEach { item ->
                            RecentReportRow(
                                item = item,
                                onClick = { onNavigateToDetail(item.itemId) }
                            )
                        }
                    }
                }
            }

            item(key = "recent_notifications") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SectionHeader(
                        title = "Recent Notifications",
                        actionLabel = "All Alerts",
                        onAction = onNavigateToNotifications
                    )
                    if (uiState.recentNotifications.isEmpty()) {
                        EmptyDashboardCard(
                            icon = Icons.Default.Notifications,
                            message = "No recent alerts. Updates on your reports, claims, chats, and matches appear here.",
                            actionLabel = null,
                            onAction = null
                        )
                    } else {
                        uiState.recentNotifications.forEach { notification ->
                            RecentNotificationRow(
                                notification = notification,
                                onClick = onNavigateToNotifications
                            )
                        }
                    }
                }
            }

            item(key = "helpdesk_footer") {
                OutlinedButton(
                    onClick = onNavigateToHelpDesk,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.HelpOutline,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Campus Lost & Found Help Desk & Meetup Landmarks")
                }
            }
        }
    }
}

@Composable
private fun DashboardWelcomeCard(
    firstName: String,
    unreadAlerts: Int,
    matchCount: Int,
    onNavigateToExplore: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = BrandNavy),
        elevation = CardDefaults.cardElevation(defaultElevation = 3.dp)
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Text(
                text = if (firstName.isNotBlank()) "Welcome back, $firstName" else "Welcome back",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = WarmWhite
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Your campus lost & found activity at a glance.",
                style = MaterialTheme.typography.bodyMedium,
                color = WarmWhite.copy(alpha = 0.85f)
            )

            if (unreadAlerts > 0 || matchCount > 0) {
                Spacer(modifier = Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (matchCount > 0) {
                        HeroPill(text = "$matchCount AI ${if (matchCount == 1) "match" else "matches"} ready")
                    }
                    if (unreadAlerts > 0) {
                        HeroPill(text = "$unreadAlerts unread ${if (unreadAlerts == 1) "alert" else "alerts"}")
                    }
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            Button(
                onClick = onNavigateToExplore,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = BrandOrange,
                    contentColor = WarmWhite
                )
            ) {
                Icon(
                    imageVector = Icons.Default.Explore,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Explore All Campus Reports",
                    fontWeight = FontWeight.Bold
                )
                Spacer(modifier = Modifier.width(6.dp))
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

@Composable
private fun HeroPill(text: String) {
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = WarmWhite.copy(alpha = 0.14f)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = WarmWhite,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
        )
    }
}

@Composable
private fun SectionHeader(
    title: String,
    actionLabel: String,
    onAction: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold
        )
        TextButton(onClick = onAction) {
            Text(text = actionLabel, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun StatMetricCard(
    label: String,
    value: Int,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier.clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Box(
                modifier = Modifier
                    .width(28.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(accent)
            )
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = value.toString(),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun MatchHighlightCard(
    suggestion: MatchSuggestion,
    onClick: () -> Unit
) {
    val targetItem = suggestion.counterpartItem
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            CampusAsyncImage(
                imageUrl = targetItem?.primaryImageUrl(),
                contentDescription = targetItem?.title,
                modifier = Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(10.dp)),
                contentScale = ContentScale.Crop
            )
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = BrandOrange.copy(alpha = 0.14f)
                    ) {
                        Text(
                            text = "${suggestion.match.similarityPercent}% Match",
                            style = MaterialTheme.typography.labelSmall,
                            color = BrandOrange,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    Text(
                        text = suggestion.match.category.displayName,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = targetItem?.title ?: "Potential Match (${suggestion.match.matchId.take(6)})",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (targetItem != null) {
                    Text(
                        text = targetItem.location.area,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun RecentReportRow(
    item: Item,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            CampusAsyncImage(
                imageUrl = item.primaryImageUrl(),
                contentDescription = item.title,
                modifier = Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(10.dp)),
                contentScale = ContentScale.Crop
            )
            Column(modifier = Modifier.weight(1f)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ItemTypeBadge(type = item.type)
                    ItemStatusBadge(status = item.status)
                }
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${item.location.area} • ${ReportedDateUtils.formatReportedDate(item.reportedDate)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun RecentClaimRow(
    claim: ItemClaim,
    onClick: () -> Unit
) {
    val statusColor = when (claim.status) {
        ClaimStatus.APPROVED, ClaimStatus.COMPLETED -> Color(0xFF2E7D32)
        ClaimStatus.REJECTED, ClaimStatus.CANCELLED -> Color(0xFFC62828)
        else -> Color(0xFFF57F17)
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = Icons.Default.VerifiedUser,
                contentDescription = null,
                tint = statusColor,
                modifier = Modifier.size(22.dp)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Ownership Claim • ${claim.status.label}",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = statusColor
                )
                if (claim.privateAnswer.isNotBlank()) {
                    Text(
                        text = claim.privateAnswer,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun RecentNotificationRow(
    notification: AppNotification,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .padding(top = 6.dp)
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(if (notification.read) Color.Transparent else BrandOrange)
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = notification.title.ifBlank { notification.type.label },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (notification.body.isNotBlank()) {
                    Text(
                        text = notification.body,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun EmptyDashboardCard(
    icon: ImageVector,
    message: String,
    actionLabel: String?,
    onAction: (() -> Unit)?
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (actionLabel != null && onAction != null) {
                Spacer(modifier = Modifier.height(6.dp))
                TextButton(
                    onClick = onAction,
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp)
                ) {
                    Text(actionLabel, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
