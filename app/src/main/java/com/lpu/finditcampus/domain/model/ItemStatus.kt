package com.lpu.finditcampus.domain.model

/**
 * Shared Item Status contract with strictly controlled state transitions.
 *
 * State Machine:
 * - ACTIVE: Item is publicly visible in Lost/Found feed.
 *     Permitted next states: CLAIM_PENDING, RECOVERED, ARCHIVED.
 * - CLAIM_PENDING: A recovery claim has been placed (handled by Developer 2).
 *     Permitted next states: RECOVERED (owner accepts claim), ACTIVE (owner rejects claim).
 * - RECOVERED: The item has been safely returned to its verified owner.
 *     Permitted next states: ARCHIVED.
 * - ARCHIVED: Terminal state. Item is hidden from active feed.
 *
 * Ownership Restriction:
 * Only the original owner (ownerId == auth.uid) is permitted to mark an item RECOVERED or ARCHIVED.
 */
enum class ItemStatus {
    ACTIVE,
    CLAIM_PENDING,
    RECOVERED,
    ARCHIVED;

    fun canTransitionTo(target: ItemStatus): Boolean {
        return when (this) {
            ACTIVE -> target in setOf(CLAIM_PENDING, RECOVERED, ARCHIVED)
            CLAIM_PENDING -> target in setOf(RECOVERED, ACTIVE)
            RECOVERED -> target == ARCHIVED
            ARCHIVED -> false
        }
    }

    /**
     * Client-allowed direct status updates. Transitions out of CLAIM_PENDING
     * are reserved strictly for Cloud Functions claim workflows.
     */
    fun canClientTransitionTo(target: ItemStatus): Boolean {
        return when (this) {
            ACTIVE -> target in setOf(RECOVERED, ARCHIVED)
            CLAIM_PENDING -> false
            RECOVERED -> target == ARCHIVED
            ARCHIVED -> false
        }
    }

    companion object {
        fun fromString(value: String): ItemStatus =
            entries.find { it.name.equals(value, ignoreCase = true) } ?: ACTIVE
    }
}
