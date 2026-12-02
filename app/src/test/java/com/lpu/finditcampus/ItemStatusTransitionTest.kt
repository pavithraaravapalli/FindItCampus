package com.lpu.finditcampus

import com.lpu.finditcampus.domain.model.ItemCategory
import com.lpu.finditcampus.domain.model.ItemStatus
import com.lpu.finditcampus.domain.model.ItemType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ItemStatusTransitionTest {

    @Test
    fun testActiveStatusTransitions() {
        // ACTIVE can transition to CLAIM_PENDING, RECOVERED, or ARCHIVED
        assertTrue(ItemStatus.ACTIVE.canTransitionTo(ItemStatus.CLAIM_PENDING))
        assertTrue(ItemStatus.ACTIVE.canTransitionTo(ItemStatus.RECOVERED))
        assertTrue(ItemStatus.ACTIVE.canTransitionTo(ItemStatus.ARCHIVED))
        assertFalse(ItemStatus.ACTIVE.canTransitionTo(ItemStatus.ACTIVE))
    }

    @Test
    fun testClaimPendingStatusTransitions() {
        // CLAIM_PENDING can transition back to ACTIVE (rejected claim) or RECOVERED (accepted claim)
        assertTrue(ItemStatus.CLAIM_PENDING.canTransitionTo(ItemStatus.RECOVERED))
        assertTrue(ItemStatus.CLAIM_PENDING.canTransitionTo(ItemStatus.ACTIVE))
        assertFalse(ItemStatus.CLAIM_PENDING.canTransitionTo(ItemStatus.ARCHIVED))

        // Direct client updates must not bypass active claim workflows
        assertTrue(ItemStatus.ACTIVE.canClientTransitionTo(ItemStatus.RECOVERED))
        assertTrue(ItemStatus.ACTIVE.canClientTransitionTo(ItemStatus.ARCHIVED))
        assertTrue(ItemStatus.RECOVERED.canClientTransitionTo(ItemStatus.ARCHIVED))
        assertFalse(ItemStatus.CLAIM_PENDING.canClientTransitionTo(ItemStatus.RECOVERED))
        assertFalse(ItemStatus.CLAIM_PENDING.canClientTransitionTo(ItemStatus.ACTIVE))
        assertFalse(ItemStatus.CLAIM_PENDING.canClientTransitionTo(ItemStatus.ARCHIVED))
    }

    @Test
    fun testRecoveredStatusTransitions() {
        // RECOVERED can only transition to ARCHIVED
        assertTrue(ItemStatus.RECOVERED.canTransitionTo(ItemStatus.ARCHIVED))
        assertFalse(ItemStatus.RECOVERED.canTransitionTo(ItemStatus.ACTIVE))
        assertFalse(ItemStatus.RECOVERED.canTransitionTo(ItemStatus.CLAIM_PENDING))
    }

    @Test
    fun testArchivedIsTerminal() {
        // ARCHIVED cannot transition to anything
        assertFalse(ItemStatus.ARCHIVED.canTransitionTo(ItemStatus.ACTIVE))
        assertFalse(ItemStatus.ARCHIVED.canTransitionTo(ItemStatus.CLAIM_PENDING))
        assertFalse(ItemStatus.ARCHIVED.canTransitionTo(ItemStatus.RECOVERED))
        assertFalse(ItemStatus.ARCHIVED.canTransitionTo(ItemStatus.ARCHIVED))
    }

    @Test
    fun testItemTypeParsing() {
        assertEquals(ItemType.LOST, ItemType.fromString("LOST"))
        assertEquals(ItemType.FOUND, ItemType.fromString("found"))
        assertEquals(ItemType.LOST, ItemType.fromString("unknown_type"))
    }

    @Test
    fun testItemCategoryParsing() {
        assertEquals(ItemCategory.ELECTRONICS, ItemCategory.fromString("ELECTRONICS"))
        assertEquals(ItemCategory.ID_CARDS, ItemCategory.fromString("id_cards"))
        assertEquals(ItemCategory.OTHER, ItemCategory.fromString("unknown_cat"))
    }
}
