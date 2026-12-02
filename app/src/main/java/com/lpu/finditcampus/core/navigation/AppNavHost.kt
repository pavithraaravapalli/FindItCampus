package com.lpu.finditcampus.core.navigation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.navArgument
import com.lpu.finditcampus.FindItApp
import com.lpu.finditcampus.core.common.Resource
import com.lpu.finditcampus.core.components.FindItTopBar
import com.lpu.finditcampus.domain.model.ItemType
import com.lpu.finditcampus.presentation.activity.MyActivityScreen
import com.lpu.finditcampus.presentation.auth.login.LoginScreen
import com.lpu.finditcampus.presentation.auth.login.LoginViewModel
import com.lpu.finditcampus.presentation.auth.register.RegisterScreen
import com.lpu.finditcampus.presentation.auth.register.RegisterViewModel
import com.lpu.finditcampus.presentation.dashboard.DashboardScreen
import com.lpu.finditcampus.presentation.dashboard.DashboardViewModel
import com.lpu.finditcampus.presentation.item.create.CreateReportScreen
import com.lpu.finditcampus.presentation.item.create.CreateReportViewModel
import com.lpu.finditcampus.presentation.item.detail.ItemDetailScreen
import com.lpu.finditcampus.presentation.item.detail.ItemDetailViewModel
import com.lpu.finditcampus.presentation.item.edit.EditReportScreen
import com.lpu.finditcampus.presentation.item.edit.EditReportViewModel
import com.lpu.finditcampus.presentation.item.myreports.MyReportsViewModel
import com.lpu.finditcampus.presentation.claims.ClaimDetailScreen
import com.lpu.finditcampus.presentation.claims.ClaimDetailViewModel
import com.lpu.finditcampus.presentation.claims.MyClaimsViewModel
import com.lpu.finditcampus.presentation.chat.ChatListContent
import com.lpu.finditcampus.presentation.chat.ChatListViewModel
import com.lpu.finditcampus.presentation.chat.ChatScreen
import com.lpu.finditcampus.presentation.chat.ChatViewModel
import com.lpu.finditcampus.presentation.explore.ExploreScreen
import com.lpu.finditcampus.presentation.explore.ExploreViewModel
import com.lpu.finditcampus.presentation.helpdesk.HelpDeskScreen
import com.lpu.finditcampus.presentation.helpdesk.HelpDeskViewModel
import com.lpu.finditcampus.presentation.matches.MatchesScreen
import com.lpu.finditcampus.presentation.matches.MatchesViewModel
import com.lpu.finditcampus.presentation.moderation.ModerationScreen
import com.lpu.finditcampus.presentation.moderation.ModerationViewModel
import com.lpu.finditcampus.presentation.notifications.NotificationCenterScreen
import com.lpu.finditcampus.presentation.notifications.NotificationsViewModel
import com.lpu.finditcampus.presentation.profile.ProfileScreen
import com.lpu.finditcampus.presentation.profile.ProfileViewModel

@Composable
fun AppNavHost(
    navController: NavHostController,
    modifier: Modifier = Modifier,
    startDestination: String = NavRoute.Login.route,
    deepLinkRoute: String? = null,
    onDeepLinkConsumed: () -> Unit = {}
) {
    val authRepository = FindItApp.instance.authRepository
    val itemRepository = FindItApp.instance.itemRepository
    val matchRepository = FindItApp.instance.matchRepository
    val claimRepository = FindItApp.instance.claimRepository
    val chatRepository = FindItApp.instance.chatRepository
    val notificationRepository = FindItApp.instance.notificationRepository
    val moderationRepository = FindItApp.instance.moderationRepository
    val helpDeskRepository = FindItApp.instance.helpDeskRepository

    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val showBottomBar = currentRoute in BottomNavTab.topLevelRoutes
    val activeUser by authRepository.currentUser.collectAsStateWithLifecycle()
    val sharedChatListViewModel: ChatListViewModel? = if (activeUser?.uid != null && activeUser?.isEmailVerified == true) {
        viewModel(key = "chats_${activeUser?.uid}") {
            ChatListViewModel(authRepository, chatRepository)
        }
    } else {
        null
    }
    val sharedChatState = sharedChatListViewModel?.uiState?.collectAsStateWithLifecycle()?.value
    val unreadMessagesCount = sharedChatState?.unreadCount ?: 0

    val sharedNotificationsViewModel: NotificationsViewModel? = if (activeUser?.uid != null && activeUser?.isEmailVerified == true) {
        viewModel(key = "notifs_${activeUser?.uid}") {
            NotificationsViewModel(notificationRepository)
        }
    } else {
        null
    }
    val sharedNotifState = sharedNotificationsViewModel?.uiState?.collectAsStateWithLifecycle()?.value
    val unreadNotificationsCount = sharedNotifState?.notifications?.count { !it.read } ?: 0

    LaunchedEffect(deepLinkRoute, startDestination) {
        if (!deepLinkRoute.isNullOrBlank() && startDestination != NavRoute.Login.route) {
            runCatching {
                val target = deepLinkRoute.trim()
                if (target in BottomNavTab.topLevelRoutes) {
                    navController.navigate(target) {
                        popUpTo(NavRoute.Feed.route) { saveState = true }
                        launchSingleTop = true
                        restoreState = true
                    }
                } else {
                    navController.navigate(target) {
                        launchSingleTop = true
                    }
                }
            }
            onDeepLinkConsumed()
        }
    }

    Scaffold(
        modifier = modifier,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            if (showBottomBar) {
                FindItBottomNavBar(
                    currentRoute = currentRoute,
                    unreadMessagesCount = unreadMessagesCount,
                    onSelectTab = { tab ->
                        if (currentRoute != tab.route) {
                            navController.navigate(tab.route) {
                                popUpTo(NavRoute.Feed.route) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        }
                    }
                )
            }
        }
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = startDestination,
            modifier = Modifier.padding(bottom = innerPadding.calculateBottomPadding())
        ) {
        // Login Screen
        composable(NavRoute.Login.route) {
            val viewModel: LoginViewModel = viewModel {
                LoginViewModel(authRepository)
            }
            LoginScreen(
                viewModel = viewModel,
                onNavigateToRegister = {
                    navController.navigate(NavRoute.Register.route)
                },
                onLoginSuccess = {
                    navController.navigate(NavRoute.Feed.route) {
                        popUpTo(NavRoute.Login.route) { inclusive = true }
                    }
                }
            )
        }

        // Register Screen
        composable(NavRoute.Register.route) {
            val viewModel: RegisterViewModel = viewModel {
                RegisterViewModel(authRepository)
            }
            RegisterScreen(
                viewModel = viewModel,
                onNavigateBack = {
                    navController.popBackStack()
                },
                onRegistrationComplete = {
                    authRepository.logout()
                    if (!navController.popBackStack(NavRoute.Login.route, false)) {
                        navController.navigate(NavRoute.Login.route) {
                            popUpTo(NavRoute.Register.route) { inclusive = true }
                        }
                    }
                }
            )
        }

        // Profile Screen
        composable(NavRoute.Profile.route) {
            val viewModel: ProfileViewModel = viewModel {
                ProfileViewModel(authRepository, moderationRepository, notificationRepository)
            }
            ProfileScreen(
                viewModel = viewModel,
                onNavigateBack = {
                    navController.popBackStack()
                },
                onLogoutOrDeleted = {
                    navController.navigate(NavRoute.Login.route) {
                        popUpTo(0) { inclusive = true }
                    }
                },
                onNavigateToNotifications = {
                    navController.navigate(NavRoute.Notifications.route)
                },
                onNavigateToHelpDesk = {
                    navController.navigate(NavRoute.HelpDesk.route)
                },
                onNavigateToModeration = {
                    navController.navigate(NavRoute.Moderation.route)
                },
                showBackButton = false
            )
        }

        // Create Report Screen
        composable(
            route = NavRoute.CreateReport.routePattern,
            arguments = listOf(
                navArgument(NavRoute.CreateReport.ARG_TYPE) {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                }
            )
        ) { entry ->
            val typeArg = entry.arguments?.getString(NavRoute.CreateReport.ARG_TYPE)
            val initialType = ItemType.entries.find { it.name.equals(typeArg, ignoreCase = true) } ?: ItemType.LOST
            val viewModel: CreateReportViewModel = viewModel(key = "create_${initialType.name}") {
                CreateReportViewModel(itemRepository, initialType)
            }
            CreateReportScreen(
                viewModel = viewModel,
                onNavigateBack = { navController.popBackStack() },
                onReportCreated = {
                    navController.navigate(NavRoute.MyActivity.route) {
                        popUpTo(NavRoute.CreateReport.routePattern) { inclusive = true }
                    }
                }
            )
        }

        // AI Match Suggestions Screen
        composable(NavRoute.Matches.route) {
            val viewModel: MatchesViewModel = viewModel {
                MatchesViewModel(matchRepository, chatRepository)
            }
            MatchesScreen(
                viewModel = viewModel,
                onNavigateBack = { navController.popBackStack() },
                onNavigateToDetail = { itemId ->
                    navController.navigate(NavRoute.ItemDetail.createRoute(itemId))
                },
                onVerifyAndClaim = { itemId, matchId, lostItemId ->
                    navController.navigate(
                        NavRoute.ItemDetail.createRoute(
                            itemId = itemId,
                            matchId = matchId,
                            lostItemId = lostItemId
                        )
                    )
                },
                onOpenChat = { suggestion ->
                    viewModel.openChat(suggestion) { convId ->
                        navController.navigate(NavRoute.Chat.createRoute(convId))
                    }
                },
                showBackButton = false
            )
        }

        // Explore Campus Reports Tab (Full Search, Filter, Sort, Zones)
        composable(NavRoute.Explore.route) {
            val viewModel: ExploreViewModel = viewModel {
                ExploreViewModel(itemRepository)
            }
            ExploreScreen(
                exploreViewModel = viewModel,
                onNavigateToDetail = { itemId ->
                    navController.navigate(NavRoute.ItemDetail.createRoute(itemId))
                },
                onNavigateToHelpDesk = {
                    navController.navigate(NavRoute.HelpDesk.route)
                },
                onNavigateToCreate = {
                    navController.navigate(NavRoute.CreateReport.createRoute())
                }
            )
        }

        // Unified My Activity Tab (Reports, Claims, History, Messages)
        composable(NavRoute.MyActivity.route) {
            val reportsVm: MyReportsViewModel = viewModel {
                MyReportsViewModel(authRepository, itemRepository)
            }
            val claimsVm: MyClaimsViewModel = viewModel {
                MyClaimsViewModel(authRepository, claimRepository)
            }
            val chatListVm = sharedChatListViewModel ?: viewModel {
                ChatListViewModel(authRepository, chatRepository)
            }
            MyActivityScreen(
                myReportsViewModel = reportsVm,
                myClaimsViewModel = claimsVm,
                chatListViewModel = chatListVm,
                onNavigateToCreate = { navController.navigate(NavRoute.CreateReport.route) },
                onNavigateToDetail = { itemId ->
                    navController.navigate(NavRoute.ItemDetail.createRoute(itemId))
                },
                onNavigateToEdit = { itemId ->
                    navController.navigate(NavRoute.EditReport.createRoute(itemId))
                },
                onNavigateToMatches = { navController.navigate(NavRoute.Matches.route) },
                onOpenClaim = { claimId ->
                    navController.navigate(NavRoute.ClaimDetail.createRoute(claimId))
                },
                onOpenConversation = { convId ->
                    navController.navigate(NavRoute.Chat.createRoute(convId))
                },
                onNavigateToNotifications = {
                    navController.navigate(NavRoute.Notifications.route)
                },
                unreadNotificationsCount = unreadNotificationsCount
            )
        }

        // Item Detail Screen (ID-only navigation with optional AI match linking args)
        composable(
            route = NavRoute.ItemDetail.route,
            arguments = listOf(
                navArgument(NavRoute.ItemDetail.ARG_ITEM_ID) { type = NavType.StringType },
                navArgument(NavRoute.ItemDetail.ARG_MATCH_ID) {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                },
                navArgument(NavRoute.ItemDetail.ARG_LOST_ITEM_ID) {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                }
            )
        ) { backStackEntry ->
            val itemId = backStackEntry.arguments?.getString(NavRoute.ItemDetail.ARG_ITEM_ID).orEmpty()
            val matchId = backStackEntry.arguments?.getString(NavRoute.ItemDetail.ARG_MATCH_ID)
                ?.takeIf { it.isNotBlank() }
            val lostItemId = backStackEntry.arguments?.getString(NavRoute.ItemDetail.ARG_LOST_ITEM_ID)
                ?.takeIf { it.isNotBlank() }
            val vmKey = "${itemId}_${matchId.orEmpty()}_${lostItemId.orEmpty()}"
            val viewModel: ItemDetailViewModel = viewModel(key = vmKey) {
                ItemDetailViewModel(
                    itemId = itemId,
                    authRepository = authRepository,
                    itemRepository = itemRepository,
                    claimRepository = claimRepository,
                    moderationRepository = moderationRepository,
                    linkedMatchId = matchId,
                    linkedLostItemId = lostItemId
                )
            }
            ItemDetailScreen(
                viewModel = viewModel,
                onNavigateBack = { navController.popBackStack() },
                onNavigateToEdit = { id ->
                    navController.navigate(NavRoute.EditReport.createRoute(id))
                },
                onItemDeleted = { navController.popBackStack() },
                onOpenClaim = { claimId ->
                    navController.navigate(NavRoute.ClaimDetail.createRoute(claimId))
                }
            )
        }

        // Claim Verification Detail Screen
        composable(
            route = NavRoute.ClaimDetail.route,
            arguments = listOf(
                navArgument(NavRoute.ClaimDetail.ARG_CLAIM_ID) { type = NavType.StringType }
            )
        ) { backStackEntry ->
            val claimId = backStackEntry.arguments?.getString(NavRoute.ClaimDetail.ARG_CLAIM_ID).orEmpty()
            val viewModel: ClaimDetailViewModel = viewModel(key = claimId) {
                ClaimDetailViewModel(
                    claimId = claimId,
                    authRepository = authRepository,
                    claimRepository = claimRepository,
                    itemRepository = itemRepository,
                    chatRepository = chatRepository
                )
            }
            ClaimDetailScreen(
                viewModel = viewModel,
                onNavigateBack = { navController.popBackStack() },
                onOpenItem = { itemId ->
                    navController.navigate(NavRoute.ItemDetail.createRoute(itemId))
                },
                onOpenChat = {
                    viewModel.openChat { convId ->
                        navController.navigate(NavRoute.Chat.createRoute(convId))
                    }
                }
            )
        }

        // Chat Threads List Screen
        composable(NavRoute.ChatList.route) {
            val viewModel: ChatListViewModel = viewModel {
                ChatListViewModel(authRepository, chatRepository)
            }
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()
            Scaffold(
                topBar = {
                    FindItTopBar(
                        title = "Messages",
                        canNavigateBack = true,
                        onNavigateBack = { navController.popBackStack() }
                    )
                }
            ) { paddingValues ->
                ChatListContent(
                    uiState = uiState,
                    onOpenConversation = { convId ->
                        navController.navigate(NavRoute.Chat.createRoute(convId))
                    },
                    onRetry = viewModel::refresh,
                    modifier = Modifier.padding(paddingValues)
                )
            }
        }

        // Single Chat Thread Screen
        composable(
            route = NavRoute.Chat.route,
            arguments = listOf(
                navArgument(NavRoute.Chat.ARG_CONVERSATION_ID) { type = NavType.StringType }
            )
        ) { backStackEntry ->
            val conversationId = backStackEntry.arguments
                ?.getString(NavRoute.Chat.ARG_CONVERSATION_ID)
                .orEmpty()
            val viewModel: ChatViewModel = viewModel(key = conversationId) {
                ChatViewModel(conversationId, authRepository, chatRepository, moderationRepository)
            }
            ChatScreen(
                viewModel = viewModel,
                onNavigateBack = { navController.popBackStack() }
            )
        }

        // Notifications & Preferences Screen
        composable(NavRoute.Notifications.route) {
            val viewModel = sharedNotificationsViewModel ?: viewModel {
                NotificationsViewModel(notificationRepository)
            }
            NotificationCenterScreen(
                viewModel = viewModel,
                onNavigateBack = { navController.popBackStack() },
                onOpenDeepLink = { route ->
                    runCatching { navController.navigate(route) }
                }
            )
        }

        // Campus Lost & Found Help Desk Screen
        composable(NavRoute.HelpDesk.route) {
            val viewModel: HelpDeskViewModel = viewModel {
                HelpDeskViewModel(helpDeskRepository)
            }
            HelpDeskScreen(
                viewModel = viewModel,
                onNavigateBack = { navController.popBackStack() }
            )
        }

        // Admin Moderation Queue Screen (custom-claim gated)
        composable(NavRoute.Moderation.route) {
            val viewModel: ModerationViewModel = viewModel {
                ModerationViewModel(moderationRepository)
            }
            ModerationScreen(
                viewModel = viewModel,
                onNavigateBack = { navController.popBackStack() }
            )
        }

        // Edit Report Screen (ID-only navigation)
        composable(
            route = NavRoute.EditReport.route,
            arguments = listOf(
                navArgument(NavRoute.EditReport.ARG_ITEM_ID) { type = NavType.StringType }
            )
        ) { backStackEntry ->
            val itemId = backStackEntry.arguments?.getString(NavRoute.EditReport.ARG_ITEM_ID).orEmpty()
            val viewModel: EditReportViewModel = viewModel(key = itemId) {
                EditReportViewModel(itemId, authRepository, itemRepository)
            }
            EditReportScreen(
                viewModel = viewModel,
                onNavigateBack = { navController.popBackStack() },
                onUpdatedSuccessfully = { navController.popBackStack() }
            )
        }

        // Personalized Home Dashboard (NavRoute.Feed / BottomNavTab.HOME)
        composable(NavRoute.Feed.route) {
            val viewModel: DashboardViewModel = viewModel {
                DashboardViewModel(
                    authRepository = authRepository,
                    itemRepository = itemRepository,
                    claimRepository = claimRepository,
                    matchRepository = matchRepository,
                    notificationRepository = notificationRepository
                )
            }
            DashboardScreen(
                viewModel = viewModel,
                unreadNotificationsCount = unreadNotificationsCount,
                onReportLost = {
                    navController.navigate(NavRoute.CreateReport.createRoute(ItemType.LOST))
                },
                onReportFound = {
                    navController.navigate(NavRoute.CreateReport.createRoute(ItemType.FOUND))
                },
                onNavigateToExplore = {
                    navController.navigate(NavRoute.Explore.route) {
                        popUpTo(NavRoute.Feed.route) { saveState = true }
                        launchSingleTop = true
                        restoreState = true
                    }
                },
                onNavigateToActivity = {
                    navController.navigate(NavRoute.MyActivity.route) {
                        popUpTo(NavRoute.Feed.route) { saveState = true }
                        launchSingleTop = true
                        restoreState = true
                    }
                },
                onNavigateToMatches = {
                    navController.navigate(NavRoute.Matches.route) {
                        popUpTo(NavRoute.Feed.route) { saveState = true }
                        launchSingleTop = true
                        restoreState = true
                    }
                },
                onNavigateToDetail = { itemId ->
                    navController.navigate(NavRoute.ItemDetail.createRoute(itemId))
                },
                onOpenClaim = { claimId ->
                    navController.navigate(NavRoute.ClaimDetail.createRoute(claimId))
                },
                onNavigateToNotifications = {
                    navController.navigate(NavRoute.Notifications.route)
                },
                onNavigateToHelpDesk = {
                    navController.navigate(NavRoute.HelpDesk.route)
                }
            )
        }
    }
    }
}
