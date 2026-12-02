package com.lpu.finditcampus.data.remote

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.lpu.finditcampus.core.common.Constants
import com.lpu.finditcampus.core.common.Resource
import com.lpu.finditcampus.data.remote.dto.AbuseReportDto
import com.lpu.finditcampus.data.remote.dto.HelpDeskConfigDto
import com.lpu.finditcampus.domain.model.AbuseReason
import com.lpu.finditcampus.domain.model.AbuseReport
import com.lpu.finditcampus.domain.model.AbuseTargetType
import com.lpu.finditcampus.domain.model.HelpDeskInfo
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await

open class FirestoreModerationSource(
    private val firestore: FirebaseFirestore? = runCatching {
        FirebaseFirestore.getInstance()
    }.getOrNull(),
    private val auth: FirebaseAuth? = runCatching {
        FirebaseAuth.getInstance()
    }.getOrNull()
) {
    private val firebaseStore: FirebaseFirestore
        get() = firestore ?: throw IllegalStateException("Firebase Firestore unavailable.")

    open suspend fun hasAdminClaim(): Boolean {
        val user = auth?.currentUser ?: return false
        return runCatching {
            val tokenResult = user.getIdToken(false).await()
            tokenResult.claims["admin"] == true
        }.getOrDefault(false)
    }

    open suspend fun submitAbuseReport(
        reporterId: String,
        targetType: AbuseTargetType,
        targetId: String,
        reason: AbuseReason,
        details: String
    ) {
        val reportId = "${reporterId.trim()}_${targetType.name}_${targetId.trim()}"
        val payload = hashMapOf(
            "reportId" to reportId,
            "reporterId" to reporterId.trim(),
            "targetType" to targetType.name,
            "targetId" to targetId.trim(),
            "reason" to reason.name,
            "details" to details.trim(),
            "status" to "OPEN",
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        )
        firebaseStore
            .collection(Constants.ABUSE_REPORTS_COLLECTION)
            .document(reportId)
            .set(payload)
            .await()
    }

    open fun observeOpenReports(): Flow<Resource<List<AbuseReport>>> = callbackFlow {
        trySend(Resource.Loading)
        val registration = try {
            firebaseStore
                .collection(Constants.ABUSE_REPORTS_COLLECTION)
                .whereEqualTo("status", "OPEN")
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .limit(50)
                .addSnapshotListener { snapshot, error ->
                    if (error != null) {
                        trySend(
                            Resource.Error(
                                error.localizedMessage ?: "Failed to load moderation queue.",
                                error
                            )
                        )
                        return@addSnapshotListener
                    }
                    val reports = snapshot?.documents
                        ?.mapNotNull { doc ->
                            doc.toObject(AbuseReportDto::class.java)?.toDomain(doc.id)
                        }
                        ?: emptyList()
                    trySend(Resource.Success(reports))
                }
        } catch (e: Exception) {
            trySend(Resource.Error(e.localizedMessage ?: "Unable to observe reports.", e))
            close()
            return@callbackFlow
        }
        awaitClose { registration.remove() }
    }

    open fun observeHelpDeskConfig(): Flow<HelpDeskInfo> = callbackFlow {
        val registration = try {
            firebaseStore
                .collection(Constants.CAMPUS_HELP_DESK_COLLECTION)
                .document(Constants.HELP_DESK_CONFIG_DOC)
                .addSnapshotListener { snapshot, error ->
                    if (error != null) {
                        trySend(HelpDeskInfo())
                        return@addSnapshotListener
                    }
                    val info = snapshot?.takeIf { it.exists() }
                        ?.toObject(HelpDeskConfigDto::class.java)
                        ?.toDomain()
                        ?: HelpDeskInfo()
                    trySend(info)
                }
        } catch (_: Exception) {
            trySend(HelpDeskInfo())
            close()
            return@callbackFlow
        }
        awaitClose { registration.remove() }
    }
}
