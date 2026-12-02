package com.lpu.finditcampus.core.notifications

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.lpu.finditcampus.MainActivity
import com.lpu.finditcampus.R
import com.lpu.finditcampus.domain.model.AppNotification
import java.util.Collections

object NotificationHelper {
    const val CHANNEL_ID = "findit_campus_alerts"
    const val CHANNEL_NAME = "FindIt Campus Alerts"
    const val EXTRA_DEEP_LINK_ROUTE = "extra_deep_link_route"
    const val DATA_KEY_DEEP_LINK_ROUTE = "deepLinkRoute"
    const val DATA_KEY_NOTIFICATION_ID = "notificationId"
    const val DATA_KEY_TYPE = "type"
    const val DATA_KEY_TARGET_ID = "targetId"

    private val displayedIds: MutableSet<String> = Collections.synchronizedSet(
        LinkedHashSet<String>()
    )

    fun markDisplayedIfNew(notificationId: String): Boolean {
        val key = notificationId.trim()
        if (key.isEmpty()) return true
        synchronized(displayedIds) {
            if (displayedIds.contains(key)) {
                return false
            }
            if (displayedIds.size >= 200) {
                val oldest = displayedIds.firstOrNull()
                if (oldest != null) displayedIds.remove(oldest)
            }
            displayedIds.add(key)
            return true
        }
    }

    fun clearDisplayedCache() {
        displayedIds.clear()
    }

    fun resolveDeepLinkRoute(extraRoute: String?, dataRoute: String?): String? {
        return extraRoute?.trim()?.takeIf { it.isNotEmpty() }
            ?: dataRoute?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun extractDeepLinkRoute(intent: Intent?): String? {
        if (intent == null) return null
        return resolveDeepLinkRoute(
            extraRoute = intent.getStringExtra(EXTRA_DEEP_LINK_ROUTE),
            dataRoute = intent.getStringExtra(DATA_KEY_DEEP_LINK_ROUTE)
        )
    }

    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return
        val existing = manager.getNotificationChannel(CHANNEL_ID)
        if (existing == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                CHANNEL_NAME,
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "AI matches, ownership claims, in-app messages, and recovery updates."
            }
            manager.createNotificationChannel(channel)
        }
    }

    fun hasNotificationPermission(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun showSystemNotification(context: Context, alert: AppNotification) {
        if (!hasNotificationPermission(context)) {
            return
        }
        if (!markDisplayedIfNew(alert.notificationId)) {
            return
        }
        ensureChannel(context)

        val systemAlertId = if (alert.notificationId.isNotBlank()) {
            alert.notificationId.hashCode()
        } else {
            (System.currentTimeMillis() and 0x7FFFFFFF).toInt()
        }

        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_DEEP_LINK_ROUTE, alert.deepLinkRoute)
        }

        val pendingIntent = PendingIntent.getActivity(
            context,
            systemAlertId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(alert.title.ifBlank { alert.type.label })
            .setContentText(alert.body)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()

        runCatching {
            NotificationManagerCompat.from(context)
                .notify(systemAlertId, notification)
        }
    }
}
