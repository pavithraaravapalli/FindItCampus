package com.lpu.finditcampus.core.navigation

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Assignment
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow

enum class BottomNavTab(
    val route: String,
    val label: String,
    val icon: ImageVector
) {
    HOME(NavRoute.Feed.route, "Home", Icons.Default.Home),
    EXPLORE(NavRoute.Explore.route, "Explore", Icons.Default.Explore),
    MY_ACTIVITY(NavRoute.MyActivity.route, "Activity", Icons.AutoMirrored.Filled.Assignment),
    MATCHES(NavRoute.Matches.route, "Matches", Icons.Default.AutoAwesome),
    PROFILE(NavRoute.Profile.route, "Profile", Icons.Default.Person);

    companion object {
        val topLevelRoutes: Set<String> = entries.map { it.route }.toSet()
    }
}

@Composable
fun FindItBottomNavBar(
    currentRoute: String?,
    unreadMessagesCount: Int = 0,
    onSelectTab: (BottomNavTab) -> Unit
) {
    NavigationBar(
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        BottomNavTab.entries.forEach { tab ->
            val selected = currentRoute == tab.route
            NavigationBarItem(
                selected = selected,
                onClick = { onSelectTab(tab) },
                icon = {
                    if (tab == BottomNavTab.MY_ACTIVITY && unreadMessagesCount > 0) {
                        BadgedBox(
                            badge = {
                                Badge {
                                    Text(if (unreadMessagesCount > 9) "9+" else unreadMessagesCount.toString())
                                }
                            }
                        ) {
                            Icon(imageVector = tab.icon, contentDescription = tab.label)
                        }
                    } else {
                        Icon(imageVector = tab.icon, contentDescription = tab.label)
                    }
                },
                label = {
                    Text(
                        text = tab.label,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                colors = NavigationBarItemDefaults.colors(
                    selectedIconColor = MaterialTheme.colorScheme.primary,
                    selectedTextColor = MaterialTheme.colorScheme.primary,
                    indicatorColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                )
            )
        }
    }
}
