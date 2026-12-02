package com.lpu.finditcampus

import com.lpu.finditcampus.core.common.Constants
import com.lpu.finditcampus.core.common.Resource
import com.lpu.finditcampus.data.remote.FirestoreMatchSource
import com.lpu.finditcampus.data.remote.dto.MatchDto
import com.lpu.finditcampus.domain.model.ItemCategory
import com.lpu.finditcampus.domain.model.MatchStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date

class MatchDtoAndSourceTest {

    @Test
    fun testMatchDtoToDomainMapping() {
        val created = Date(1700000000000L)
        val updated = Date(1700005000000L)

        val dto = MatchDto(
            lostItemId = "lost_101",
            foundItemId = "found_202",
            participantIds = listOf("user_a", "user_b", ""),
            category = "ELECTRONICS",
            similarityScore = 0.876,
            status = "SUGGESTED",
            createdAt = created,
            updatedAt = updated
        )

        val domain = dto.toDomain(documentId = "match_abc")

        assertEquals("match_abc", domain.matchId)
        assertEquals("lost_101", domain.lostItemId)
        assertEquals("found_202", domain.foundItemId)
        assertEquals(listOf("user_a", "user_b"), domain.participantIds)
        assertEquals(ItemCategory.ELECTRONICS, domain.category)
        assertEquals(0.876, domain.similarityScore, 0.0001)
        assertEquals(88, domain.similarityPercent)
        assertEquals(MatchStatus.SUGGESTED, domain.status)
        assertEquals(1700000000000L, domain.createdAt)
        assertEquals(1700005000000L, domain.updatedAt)
    }

    @Test
    fun testMatchDtoSanitizesInvalidValues() {
        val dto = MatchDto(
            lostItemId = " lost_1 ",
            foundItemId = " found_1 ",
            participantIds = listOf("user_1"),
            category = "NON_EXISTENT",
            similarityScore = Double.NaN,
            status = "INVALIDATED"
        )

        val domain = dto.toDomain("match_bad")
        assertEquals("lost_1", domain.lostItemId)
        assertEquals("found_1", domain.foundItemId)
        assertEquals(ItemCategory.OTHER, domain.category)
        assertEquals(0.0, domain.similarityScore, 0.0)
        assertEquals(0, domain.similarityPercent)
        assertEquals(MatchStatus.INVALIDATED, domain.status)
    }

    @Test
    fun testParticipantFilteredQuerySpec() {
        val source = FirestoreMatchSource(firestore = null)
        val spec = source.createParticipantQuerySpec("student_uid_42")

        assertEquals(Constants.MATCHES_COLLECTION, spec.collection)
        assertEquals("participantIds", spec.arrayContainsField)
        assertEquals("student_uid_42", spec.participantId)
    }

    @Test(expected = IllegalArgumentException::class)
    fun testParticipantQueryRejectsBlankUserId() {
        val source = FirestoreMatchSource(firestore = null)
        source.createParticipantQuerySpec("   ")
    }

    @Test
    fun testObserveMatchesForUserRejectsBlankUserId() = runBlocking {
        val source = FirestoreMatchSource(firestore = null)
        val result = source.observeMatchesForUser("").first()

        assertTrue(result is Resource.Error)
    }
}
