package com.lpu.finditcampus

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.rememberNavController
import com.google.firebase.messaging.FirebaseMessaging
import com.lpu.finditcampus.core.common.Resource
import com.lpu.finditcampus.core.navigation.AppNavHost
import com.lpu.finditcampus.core.navigation.NavRoute
import com.lpu.finditcampus.core.notifications.NotificationHelper
import com.lpu.finditcampus.core.theme.FindItTheme
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.tasks.await

class MainActivity : ComponentActivity() {

    private var pendingDeepLinkRoute by mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(R.style.Theme_FindItCampus)
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        pendingDeepLinkRoute = NotificationHelper.extractDeepLinkRoute(intent)

        val app = application as FindItApp
        val authRepository = app.authRepository
        val notificationRepository = app.notificationRepository
        val currentUser = authRepository.currentUser.value
        val isVerifiedUser = authRepository.isUserAuthenticated && currentUser?.isEmailVerified == true

        val startDestination = if (isVerifiedUser) {
            NavRoute.Feed.route
        } else {
            NavRoute.Login.route
        }

        setContent {
            FindItTheme {
                val navController = rememberNavController()
                val activeUser by authRepository.currentUser.collectAsStateWithLifecycle()

                val permissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestPermission(),
                    onResult = {}
                )

                LaunchedEffect(activeUser?.uid, activeUser?.isEmailVerified) {
                    val uid = activeUser?.uid
                    if (uid.isNullOrBlank() || activeUser?.isEmailVerified != true) {
                        NotificationHelper.clearDisplayedCache()
                        return@LaunchedEffect
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        !NotificationHelper.hasNotificationPermission(this@MainActivity)
                    ) {
                        permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }

                    runCatching {
                        val token = FirebaseMessaging.getInstance().token.await()
                        if (!token.isNullOrBlank()) {
                            notificationRepository.registerDeviceToken(token).collect()
                        }
                    }

                    var initialSnapshot = true
                    notificationRepository.observeNotifications().collectLatest { res ->
                        if (res is Resource.Success) {
                            val alerts = res.data
                            if (initialSnapshot) {
                                initialSnapshot = false
                                alerts.forEach { NotificationHelper.markDisplayedIfNew(it.notificationId) }
                            } else {
                                alerts.filter { !it.read }
                                    .forEach { alert ->
                                        NotificationHelper.showSystemNotification(
                                            context = this@MainActivity,
                                            alert = alert
                                        )
                                    }
                            }
                        }
                    }
                }

                AppNavHost(
                    navController = navController,
                    startDestination = startDestination,
                    deepLinkRoute = pendingDeepLinkRoute,
                    onDeepLinkConsumed = { pendingDeepLinkRoute = null }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val route = NotificationHelper.extractDeepLinkRoute(intent)
        if (!route.isNullOrBlank()) {
            pendingDeepLinkRoute = route
        }
    }
}
