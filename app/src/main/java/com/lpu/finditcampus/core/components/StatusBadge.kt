package com.lpu.finditcampus.core.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lpu.finditcampus.domain.model.ItemStatus
import com.lpu.finditcampus.domain.model.ItemType

@Composable
fun ItemTypeBadge(
    type: ItemType,
    modifier: Modifier = Modifier
) {
    val (bgColor, textColor, label) = when (type) {
        ItemType.LOST -> Triple(Color(0xFFFFEDE4), Color(0xFFE25E1D), "LOST")
        ItemType.FOUND -> Triple(Color(0xFFE7ECF2), Color(0xFF1D2735), "FOUND")
    }

    Box(
        modifier = modifier
            .background(bgColor, shape = RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        Text(
            text = label,
            color = textColor,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.labelSmall
        )
    }
}

@Composable
fun ItemStatusBadge(
    status: ItemStatus,
    modifier: Modifier = Modifier
) {
    val (bgColor, textColor, label) = when (status) {
        ItemStatus.ACTIVE -> Triple(Color(0xFFE3F2FD), Color(0xFF1565C0), "ACTIVE")
        ItemStatus.CLAIM_PENDING -> Triple(Color(0xFFFFF8E1), Color(0xFFF57F17), "CLAIM PENDING")
        ItemStatus.RECOVERED -> Triple(Color(0xFFE8F5E9), Color(0xFF2E7D32), "RECOVERED")
        ItemStatus.ARCHIVED -> Triple(Color(0xFFEEEEEE), Color(0xFF616161), "ARCHIVED")
    }

    Box(
        modifier = modifier
            .background(bgColor, shape = RoundedCornerShape(6.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        Text(
            text = label,
            color = textColor,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            style = MaterialTheme.typography.labelSmall
        )
    }
}
