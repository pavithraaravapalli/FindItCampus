package com.lpu.finditcampus.core.navigation

import com.lpu.finditcampus.domain.model.ItemType
import java.net.URLEncoder

sealed class NavRoute(val route: String) {
    data object Login : NavRoute("login")
    data object Register : NavRoute("register")
    data object Feed : NavRoute("feed")
    data object Explore : NavRoute("explore")
    data object MyActivity : NavRoute("my_activity")
    data object CreateReport : NavRoute("create_report") {
        const val ARG_TYPE = "type"
        const val routePattern = "create_report?type={$ARG_TYPE}"
        fun createRoute(type: ItemType? = null): String =
            if (type == null) route else "create_report?type=${type.name}"
    }
    data object Matches : NavRoute("matches")
    data object Profile : NavRoute("profile")

    data object ItemDetail : NavRoute("item_detail/{itemId}?matchId={matchId}&lostItemId={lostItemId}") {
        const val ARG_ITEM_ID = "itemId"
        const val ARG_MATCH_ID = "matchId"
        const val ARG_LOST_ITEM_ID = "lostItemId"

        fun createRoute(
            itemId: String,
            matchId: String? = null,
            lostItemId: String? = null
        ): String {
            val params = buildList {
                if (!matchId.isNullOrBlank()) {
                    add("matchId=${URLEncoder.encode(matchId, Charsets.UTF_8.name())}")
                }
                if (!lostItemId.isNullOrBlank()) {
                    add("lostItemId=${URLEncoder.encode(lostItemId, Charsets.UTF_8.name())}")
                }
            }
            return if (params.isEmpty()) {
                "item_detail/$itemId"
            } else {
                "item_detail/$itemId?${params.joinToString("&")}"
            }
        }
    }

    data object EditReport : NavRoute("edit_report/{itemId}") {
        const val ARG_ITEM_ID = "itemId"
        fun createRoute(itemId: String): String = "edit_report/$itemId"
    }

    data object ClaimDetail : NavRoute("claim_detail/{claimId}") {
        const val ARG_CLAIM_ID = "claimId"
        fun createRoute(claimId: String): String = "claim_detail/$claimId"
    }

    data object ChatList : NavRoute("chat_list")

    data object Chat : NavRoute("chat/{conversationId}") {
        const val ARG_CONVERSATION_ID = "conversationId"
        fun createRoute(conversationId: String): String = "chat/$conversationId"
    }

    data object Notifications : NavRoute("notifications")
    data object HelpDesk : NavRoute("help_desk")
    data object Moderation : NavRoute("moderation")
}
