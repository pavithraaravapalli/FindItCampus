package com.lpu.finditcampus.data.remote

import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import com.lpu.finditcampus.core.common.Constants
import com.lpu.finditcampus.core.common.Resource
import com.lpu.finditcampus.data.remote.dto.MatchDto
import com.lpu.finditcampus.domain.model.ItemMatch
import com.lpu.finditcampus.domain.model.MatchStatus
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

data class MatchQuerySpec(
    val collection: String,
    val arrayContainsField: String,
    val participantId: String
)

open class FirestoreMatchSource(
    private val firestore: FirebaseFirestore? = runCatching {
        FirebaseFirestore.getInstance()
    }.getOrNull()
) {
    private val firebaseStore: FirebaseFirestore
        get() = firestore ?: throw IllegalStateException("Firebase Firestore unavailable.")

    fun createParticipantQuerySpec(currentUserId: String): MatchQuerySpec {
        require(currentUserId.isNotBlank()) {
            "Authenticated user ID is required to query matches."
        }
        return MatchQuerySpec(
            collection = Constants.MATCHES_COLLECTION,
            arrayContainsField = "participantIds",
            participantId = currentUserId
        )
    }

    open fun buildParticipantMatchesQuery(currentUserId: String): Query {
        val spec = createParticipantQuerySpec(currentUserId)
        return firebaseStore
            .collection(spec.collection)
            .whereArrayContains(spec.arrayContainsField, spec.participantId)
    }

    open fun observeMatchesForUser(currentUserId: String): Flow<Resource<List<ItemMatch>>> =
        callbackFlow {
            if (currentUserId.isBlank()) {
                trySend(Resource.Error("You must be signed in to view match suggestions."))
                close()
                return@callbackFlow
            }

            trySend(Resource.Loading)

            val registration = try {
                buildParticipantMatchesQuery(currentUserId)
                    .addSnapshotListener { snapshot, error ->
                        if (error != null) {
                            trySend(
                                Resource.Error(
                                    error.localizedMessage ?: "Failed to load match suggestions.",
                                    error
                                )
                            )
                            return@addSnapshotListener
                        }

                        if (snapshot == null) {
                            trySend(Resource.Success(emptyList()))
                            return@addSnapshotListener
                        }

                        val matches = snapshot.documents
                            .mapNotNull { doc ->
                                doc.toObject(MatchDto::class.java)?.toDomain(doc.id)
                            }
                            .filter { match ->
                                match.status == MatchStatus.SUGGESTED &&
                                    currentUserId in match.participantIds
                            }
                            .sortedWith(
                                compareByDescending<ItemMatch> { it.similarityScore }
                                    .thenByDescending { it.createdAt ?: 0L }
                            )

                        trySend(Resource.Success(matches))
                    }
            } catch (e: Exception) {
                trySend(
                    Resource.Error(
                        e.localizedMessage ?: "Unable to observe match suggestions.",
                        e
                    )
                )
                close()
                return@callbackFlow
            }

            awaitClose {
                registration.remove()
            }
        }
}
