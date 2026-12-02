package com.lpu.finditcampus.core.notifications

import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.lpu.finditcampus.FindItApp
import com.lpu.finditcampus.domain.model.AppNotification
import com.lpu.finditcampus.domain.model.NotificationType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

class FindItMessagingService : FirebaseMessagingService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        val app = applicationContext as? FindItApp ?: return
        if (!app.authRepository.isUserAuthenticated ||
            app.authRepository.currentUser.value?.isEmailVerified != true
        ) {
            return
        }
        serviceScope.launch {
            runCatching {
                app.notificationRepository.registerDeviceToken(token).collect()
            }
        }
    }

    override fun onMessageReceived(remoteMessage: RemoteMessage) {
        super.onMessageReceived(remoteMessage)
        val app = applicationContext as? FindItApp ?: return
        val user = app.authRepository.currentUser.value
        if (!app.authRepository.isUserAuthenticated || user?.isEmailVerified != true) {
            return
        }

        val data = remoteMessage.data
        val notificationId = data[NotificationHelper.DATA_KEY_NOTIFICATION_ID]
            ?.takeIf { it.isNotBlank() }
            ?: remoteMessage.messageId?.takeIf { it.isNotBlank() }
            ?: System.currentTimeMillis().toString()
        val type = NotificationType.fromString(data[NotificationHelper.DATA_KEY_TYPE].orEmpty())
        val title = remoteMessage.notification?.title
            ?: data["title"]
            ?: type.label
        val body = remoteMessage.notification?.body
            ?: data["body"]
            ?: "You have a new FindIt Campus update."
        val deepLinkRoute = data[NotificationHelper.DATA_KEY_DEEP_LINK_ROUTE].orEmpty()
        val targetId = data[NotificationHelper.DATA_KEY_TARGET_ID].orEmpty()

        NotificationHelper.showSystemNotification(
            context = applicationContext,
            alert = AppNotification(
                notificationId = notificationId,
                userId = user.uid,
                type = type,
                title = title,
                body = body,
                deepLinkRoute = deepLinkRoute,
                targetId = targetId,
                read = false
            )
        )
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
    }
}
