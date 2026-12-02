package com.lpu.finditcampus

import com.lpu.finditcampus.core.common.Constants
import com.lpu.finditcampus.core.common.Resource
import com.lpu.finditcampus.data.remote.CloudFunctionClient
import com.lpu.finditcampus.data.remote.FirebaseAuthSource
import com.lpu.finditcampus.data.remote.FirestoreModerationSource
import com.lpu.finditcampus.data.remote.dto.AbuseReportDto
import com.lpu.finditcampus.data.remote.dto.HelpDeskConfigDto
import com.lpu.finditcampus.data.repository.ModerationRepositoryImpl
import com.lpu.finditcampus.domain.model.AbuseReason
import com.lpu.finditcampus.domain.model.AbuseReport
import com.lpu.finditcampus.domain.model.AbuseReportStatus
import com.lpu.finditcampus.domain.model.AbuseTargetType
import com.lpu.finditcampus.domain.model.HelpDeskInfo
import com.lpu.finditcampus.domain.repository.ModerationRepository
import com.lpu.finditcampus.presentation.moderation.ModerationViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Date

@OptIn(ExperimentalCoroutinesApi::class)
class ModerationAndHelpDeskTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setup() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun testAbuseReportAndHelpDeskDtoMappingsAndNonFabricatedDefaults() {
        val report = AbuseReportDto(
            reporterId = " u1 ",
            targetType = "CHAT",
            targetId = " conv_1 ",
            reason = "HARASSMENT",
            details = " Offensive language ",
            status = "RESOLVED",
            actionTaken = " RESTRICT_CHAT ",
            createdAt = Date(1000L)
        ).toDomain("rep_1")

        assertEquals("rep_1", report.reportId)
        assertEquals(AbuseTargetType.CHAT, report.targetType)
        assertEquals(AbuseReason.HARASSMENT, report.reason)
        assertEquals(AbuseReportStatus.RESOLVED, report.status)
        assertEquals("RESTRICT_CHAT", report.actionTaken)

        val fallbackDesk = HelpDeskConfigDto().toDomain()
        assertTrue(fallbackDesk.officeLocation.contains("Not configured yet"))
        assertTrue(fallbackDesk.officeHours.contains("Not configured yet"))
        assertTrue(fallbackDesk.supportPhone.contains("Not configured yet"))
        assertTrue(HelpDeskInfo().safetyTips.isNotEmpty())
    }

    @Test
    fun testModerationRepositoryGuardsAndSubmit() = runBlocking {
        val signedOutRepo = ModerationRepositoryImpl(
            authSource = FakeAuthSource(null),
            moderationSource = FakeModSource(admin = false),
            functionClient = FakeFnClient()
        )
        val outErr = signedOutRepo.submitAbuseReport(AbuseTargetType.ITEM, "i1", AbuseReason.SPAM, "spam").toList().last()
        assertTrue(outErr is Resource.Error)

        val modSource = FakeModSource(admin = true)
        val fnClient = FakeFnClient()
        val signedInRepo = ModerationRepositoryImpl(
            authSource = FakeAuthSource("admin_1"),
            moderationSource = modSource,
            functionClient = fnClient
        )

        val tooLong = "a".repeat(Constants.MAX_ABUSE_DETAILS_LENGTH + 1)
        assertTrue(signedInRepo.submitAbuseReport(AbuseTargetType.ITEM, "i1", AbuseReason.SPAM, tooLong).toList().last() is Resource.Error)

        val submitOk = signedInRepo.submitAbuseReport(AbuseTargetType.ITEM, "i1", AbuseReason.SCAM_OR_PHISHING, "asks fee").toList().last()
        assertTrue(submitOk is Resource.Success)
        assertEquals("i1", modSource.lastSubmittedTargetId)
        assertTrue(signedInRepo.hasAdminClaim())

        val modOk = signedInRepo.moderateReport("rep_1", "HIDE_ITEM", "Verified").toList().last()
        assertTrue(modOk is Resource.Success)
        assertEquals("api/moderation/report", fnClient.lastFn)
        assertEquals("rep_1", fnClient.lastPayload?.get("reportId"))
        assertEquals("HIDE_ITEM", fnClient.lastPayload?.get("action"))
        assertEquals("Verified", fnClient.lastPayload?.get("moderatorNote"))

        val modSignedOut = signedOutRepo.moderateReport("rep_1", "DISMISS").toList().last()
        assertTrue(modSignedOut is Resource.Error)
    }

    @Test
    fun testModerationViewModelEnforcesAdminCustomClaim() = runTest {
        val nonAdminVm = ModerationViewModel(FakeModRepo(isAdmin = false))
        advanceUntilIdle()
        assertFalse(nonAdminVm.uiState.value.isAdmin)
        assertTrue(nonAdminVm.uiState.value.reports.isEmpty())
        assertTrue(nonAdminVm.uiState.value.errorMessage?.contains("Admin") == true)

        val adminRepo = FakeModRepo(isAdmin = true)
        val adminVm = ModerationViewModel(adminRepo)
        advanceUntilIdle()
        assertTrue(adminVm.uiState.value.isAdmin)
        assertEquals(1, adminVm.uiState.value.reports.size)

        adminVm.takeAction("r1", "HIDE_ITEM")
        advanceUntilIdle()
        assertEquals("HIDE_ITEM", adminRepo.lastAction)
    }

    @Test
    fun testModerateReportResumesAcrossBoundedPassesAndFailsWhenIncomplete() = runBlocking {
        var pass = 0
        val multiPassClient = object : CloudFunctionClient() {
            override suspend fun postMap(functionName: String, payload: Map<String, Any?>): Map<String, Any?> {
                pass++
                return if (pass == 1) {
                    mapOf("status" to "OPEN", "hasMore" to true)
                } else {
                    mapOf("status" to "RESOLVED", "hasMore" to false)
                }
            }
        }
        val repo = ModerationRepositoryImpl(
            authSource = FakeAuthSource("admin_1"),
            moderationSource = FakeModSource(admin = true),
            functionClient = multiPassClient
        )
        val res = repo.moderateReport("rep_big", "HIDE_ITEM", "Bulk blast").toList().last()
        assertTrue(res is Resource.Success)
        assertEquals(2, pass)

        val stuckClient = object : CloudFunctionClient() {
            var calls = 0
            override suspend fun postMap(functionName: String, payload: Map<String, Any?>): Map<String, Any?> {
                calls++
                return mapOf("status" to "OPEN", "hasMore" to true)
            }
        }
        val stuckRepo = ModerationRepositoryImpl(
            authSource = FakeAuthSource("admin_1"),
            moderationSource = FakeModSource(admin = true),
            functionClient = stuckClient
        )
        val stuckRes = stuckRepo.moderateReport("rep_stuck", "HIDE_ITEM").toList().last()
        assertTrue(stuckRes is Resource.Error)
        assertEquals(10, stuckClient.calls)
    }

    private class FakeAuthSource(private val uid: String?) : FirebaseAuthSource(auth = null) {
        override val currentUserId: String? get() = uid
    }

    private class FakeFnClient : CloudFunctionClient() {
        var lastFn: String? = null
        var lastPayload: Map<String, Any?>? = null
        override suspend fun postMap(functionName: String, payload: Map<String, Any?>): Map<String, Any?> {
            lastFn = functionName
            lastPayload = payload
            return mapOf("status" to "RESOLVED")
        }
    }

    private class FakeModSource(private val admin: Boolean) : FirestoreModerationSource(firestore = null, auth = null) {
        var lastSubmittedTargetId: String? = null
        override suspend fun hasAdminClaim() = admin
        override suspend fun submitAbuseReport(reporterId: String, targetType: AbuseTargetType, targetId: String, reason: AbuseReason, details: String) {
            lastSubmittedTargetId = targetId
        }
    }

    private class FakeModRepo(private val isAdmin: Boolean) : ModerationRepository {
        var lastAction: String? = null
        override fun submitAbuseReport(targetType: AbuseTargetType, targetId: String, reason: AbuseReason, details: String) = flowOf(Resource.Success(Unit))
        override fun observeOpenReports(): Flow<Resource<List<AbuseReport>>> = flowOf(
            Resource.Success(listOf(AbuseReport("r1", "u1", AbuseTargetType.ITEM, "i1", AbuseReason.SPAM)))
        )

        override fun moderateReport(reportId: String, action: String, moderatorNote: String?): Flow<Resource<Unit>> {
            lastAction = action
            return flowOf(Resource.Success(Unit))
        }

        override suspend fun hasAdminClaim() = isAdmin
    }
}
