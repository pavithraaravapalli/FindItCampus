package com.lpu.finditcampus.core.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.HourglassTop
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.PostAdd
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lpu.finditcampus.domain.model.ClaimStatus
import com.lpu.finditcampus.domain.model.RecoveryEvent
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ClaimStatusBadge(
    status: ClaimStatus,
    modifier: Modifier = Modifier
) {
    val (bgColor, textColor) = when (status) {
        ClaimStatus.PENDING -> Color(0xFFFFF8E1) to Color(0xFFF57F17)
        ClaimStatus.UNDER_REVIEW -> Color(0xFFE3F2FD) to Color(0xFF1565C0)
        ClaimStatus.APPROVED -> Color(0xFFE8F5E9) to Color(0xFF2E7D32)
        ClaimStatus.COMPLETED -> Color(0xFFE0F2F1) to Color(0xFF00695C)
        ClaimStatus.REJECTED -> Color(0xFFFFEBEE) to Color(0xFFC62828)
        ClaimStatus.CANCELLED, ClaimStatus.UNKNOWN -> Color(0xFFEEEEEE) to Color(0xFF616161)
    }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(6.dp),
        color = bgColor
    ) {
        Text(
            text = status.label.uppercase(),
            color = textColor,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}

@Composable
fun RecoveryTimelineSection(
    events: List<RecoveryEvent>,
    isLoading: Boolean,
    errorMessage: String?,
    modifier: Modifier = Modifier
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "Recovery Timeline",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(modifier = Modifier.height(10.dp))

            when {
                isLoading && events.isEmpty() -> {
                    Text(
                        text = "Loading timeline...",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                errorMessage != null && events.isEmpty() -> {
                    Text(
                        text = errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                events.isEmpty() -> {
                    Text(
                        text = "Report submitted. Timeline updates will appear here as matches, claims, or recovery milestones occur.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                else -> {
                    events.forEachIndexed { index, event ->
                        RecoveryTimelineRow(
                            event = event,
                            isLast = index == events.lastIndex
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RecoveryTimelineRow(
    event: RecoveryEvent,
    isLast: Boolean
) {
    val (icon, tint) = eventIconAndColor(event.eventType)
    val dateLabel = remember(event.createdAt) {
        event.createdAt?.let {
            SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.getDefault()).format(Date(it))
        } ?: "Pending timestamp"
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(tint.copy(alpha = 0.14f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(16.dp)
                )
            }
            if (!isLast) {
                Box(
                    modifier = Modifier
                        .width(2.dp)
                        .height(34.dp)
                        .background(MaterialTheme.colorScheme.outlineVariant)
                )
            }
        }

        Spacer(modifier = Modifier.width(12.dp))

        Column(
            modifier = Modifier
                .weight(1f)
                .padding(bottom = if (isLast) 0.dp else 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = event.title.ifBlank { event.eventType },
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold
            )
            if (event.description.isNotBlank()) {
                Text(
                    text = event.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.78f)
                )
            }
            Text(
                text = dateLabel,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
            )
        }
    }
}

private fun eventIconAndColor(eventType: String): Pair<ImageVector, Color> {
    return when (eventType) {
        "REPORT_PUBLISHED", "REPORT_SUBMITTED" -> Icons.Default.PostAdd to Color(0xFF1565C0)
        "AI_MATCH_DETECTED" -> Icons.Default.AutoAwesome to Color(0xFFE25E1D)
        "CLAIM_SUBMITTED", "CLAIM_UNDER_REVIEW" -> Icons.Default.HourglassTop to Color(0xFFF57F17)
        "CLAIM_APPROVED" -> Icons.Default.VerifiedUser to Color(0xFF2E7D32)
        "CLAIM_REJECTED", "CLAIM_CANCELLED" -> Icons.Default.Cancel to Color(0xFFC62828)
        "HANDOVER_COMPLETED", "ITEM_RECOVERED" -> Icons.Default.CheckCircle to Color(0xFF2E7D32)
        else -> Icons.Default.Inventory2 to Color(0xFF546E7A)
    }
}
