package com.lpu.finditcampus.data.remote

import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.lpu.finditcampus.core.common.Constants
import com.lpu.finditcampus.core.common.Resource
import com.lpu.finditcampus.data.remote.dto.ClaimDto
import com.lpu.finditcampus.data.remote.dto.RecoveryEventDto
import com.lpu.finditcampus.domain.model.ItemClaim
import com.lpu.finditcampus.domain.model.RecoveryEvent
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

data class ClaimQuerySpec(
    val collection: String,
    val arrayContainsField: String,
    val participantId: String
)

open class FirestoreClaimSource(
    private val firestore: FirebaseFirestore? = runCatching {
        FirebaseFirestore.getInstance()
    }.getOrNull()
) {
    private val firebaseStore: FirebaseFirestore
        get() = firestore ?: throw IllegalStateException("Firebase Firestore unavailable.")

    fun createParticipantQuerySpec(currentUserId: String): ClaimQuerySpec {
        require(currentUserId.isNotBlank()) { "Authenticated user ID is required." }
        return ClaimQuerySpec(
            collection = Constants.CLAIMS_COLLECTION,
            arrayContainsField = "participantIds",
            participantId = currentUserId
        )
    }

    open fun buildParticipantClaimsQuery(currentUserId: String): Query {
        val spec = createParticipantQuerySpec(currentUserId)
        return firebaseStore
            .collection(spec.collection)
            .whereArrayContains(spec.arrayContainsField, spec.participantId)
    }

    open fun observeClaimsForUser(currentUserId: String): Flow<Resource<List<ItemClaim>>> =
        callbackFlow {
            if (currentUserId.isBlank()) {
                trySend(Resource.Error("You must be signed in to view claims."))
                close()
                return@callbackFlow
            }

            trySend(Resource.Loading)

            val registration = try {
                buildParticipantClaimsQuery(currentUserId)
                    .addSnapshotListener { snapshot, error ->
                        if (error != null) {
                            trySend(
                                Resource.Error(
                                    error.localizedMessage ?: "Failed to load claims.",
                                    error
                                )
                            )
                            return@addSnapshotListener
                        }

                        val claims = snapshot?.documents
                            ?.mapNotNull { doc ->
                                doc.toObject(ClaimDto::class.java)?.toDomain(doc.id)
                            }
                            ?.filter { currentUserId in it.participantIds }
                            ?.sortedByDescending { it.updatedAt ?: it.createdAt ?: 0L }
                            ?: emptyList()

                        trySend(Resource.Success(claims))
                    }
            } catch (e: Exception) {
                trySend(Resource.Error(e.localizedMessage ?: "Unable to observe claims.", e))
                close()
                return@callbackFlow
            }

            awaitClose { registration.remove() }
        }

    open fun observeClaimById(claimId: String): Flow<Resource<ItemClaim>> =
        callbackFlow {
            if (claimId.isBlank()) {
                trySend(Resource.Error("Invalid claim ID."))
                close()
                return@callbackFlow
            }

            trySend(Resource.Loading)

            val registration = try {
                firebaseStore
                    .collection(Constants.CLAIMS_COLLECTION)
                    .document(claimId)
                    .addSnapshotListener { snapshot, error ->
                        if (error != null) {
                            trySend(
                                Resource.Error(
                                    error.localizedMessage ?: "Failed to load claim.",
                                    error
                                )
                            )
                            return@addSnapshotListener
                        }

                        val claim = snapshot?.takeIf { it.exists() }
                            ?.toObject(ClaimDto::class.java)
                            ?.toDomain(snapshot.id)

                        if (claim != null) {
                            trySend(Resource.Success(claim))
                        } else {
                            trySend(Resource.Error("Claim not found."))
                        }
                    }
            } catch (e: Exception) {
                trySend(Resource.Error(e.localizedMessage ?: "Unable to load claim.", e))
                close()
                return@callbackFlow
            }

            awaitClose { registration.remove() }
        }

    open fun observeRecoveryTimeline(itemId: String): Flow<Resource<List<RecoveryEvent>>> =
        callbackFlow {
            if (itemId.isBlank()) {
                trySend(Resource.Success(emptyList()))
                close()
                return@callbackFlow
            }

            trySend(Resource.Loading)

            val registration = try {
                firebaseStore
                    .collection(Constants.ITEMS_COLLECTION)
                    .document(itemId)
                    .collection(Constants.RECOVERY_EVENTS_SUBCOLLECTION)
                    .orderBy("createdAt", Query.Direction.ASCENDING)
                    .limit(25)
                    .addSnapshotListener { snapshot, error ->
                        if (error != null) {
                            trySend(
                                Resource.Error(
                                    error.localizedMessage ?: "Failed to load recovery timeline.",
                                    error
                                )
                            )
                            return@addSnapshotListener
                        }

                        val events = snapshot?.documents
                            ?.mapNotNull { doc ->
                                doc.toObject(RecoveryEventDto::class.java)?.toDomain(doc.id)
                            }
                            ?: emptyList()

                        trySend(Resource.Success(events))
                    }
            } catch (e: Exception) {
                trySend(
                    Resource.Error(
                        e.localizedMessage ?: "Unable to load recovery timeline.",
                        e
                    )
                )
                close()
                return@callbackFlow
            }

            awaitClose { registration.remove() }
        }
}
