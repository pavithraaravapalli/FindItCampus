package com.lpu.finditcampus

import com.lpu.finditcampus.core.navigation.BottomNavTab
import com.lpu.finditcampus.core.navigation.NavRoute
import com.lpu.finditcampus.domain.model.CampusLocation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigationAndUiStateTest {

    @Test
    fun testFiveBottomNavDestinationsAndSubrouteIsolation() {
        val tabs = BottomNavTab.entries
        assertEquals(5, tabs.size)
        assertEquals(
            listOf(
                NavRoute.Feed.route,
                NavRoute.Explore.route,
                NavRoute.MyActivity.route,
                NavRoute.Matches.route,
                NavRoute.Profile.route
            ),
            tabs.map { it.route }
        )

        val topLevel = BottomNavTab.topLevelRoutes
        assertTrue(NavRoute.Feed.route in topLevel)
        assertTrue(NavRoute.Explore.route in topLevel)
        assertTrue(NavRoute.MyActivity.route in topLevel)
        assertTrue(NavRoute.Matches.route in topLevel)
        assertTrue(NavRoute.Profile.route in topLevel)

        // Sub-pages hide the bottom navigation bar
        assertFalse(NavRoute.Login.route in topLevel)
        assertFalse(NavRoute.CreateReport.route in topLevel)
        assertFalse(NavRoute.ItemDetail.route in topLevel)
        assertFalse(NavRoute.ClaimDetail.route in topLevel)
        assertFalse(NavRoute.Chat.route in topLevel)
        assertFalse(NavRoute.Notifications.route in topLevel)
        assertFalse(NavRoute.HelpDesk.route in topLevel)
        assertFalse(NavRoute.Moderation.route in topLevel)
    }

    @Test
    fun testRouteBuildersProduceValidDeepLinks() {
        assertEquals("item_detail/item_77", NavRoute.ItemDetail.createRoute("item_77"))
        assertEquals(
            "item_detail/item_77?matchId=m_1&lostItemId=lost_9",
            NavRoute.ItemDetail.createRoute("item_77", matchId = "m_1", lostItemId = "lost_9")
        )
        assertEquals("claim_detail/claim_42", NavRoute.ClaimDetail.createRoute("claim_42"))
        assertEquals("chat/lost1__found1", NavRoute.Chat.createRoute("lost1__found1"))
        assertTrue(CampusLocation.predefinedList.size >= 5)
    }
}
