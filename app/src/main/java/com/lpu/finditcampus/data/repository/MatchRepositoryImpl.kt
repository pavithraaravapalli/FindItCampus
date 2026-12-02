package com.lpu.finditcampus.data.repository

import com.lpu.finditcampus.core.common.Resource
import com.lpu.finditcampus.data.remote.CloudFunctionClient
import com.lpu.finditcampus.data.remote.FirebaseAuthSource
import com.lpu.finditcampus.data.remote.FirestoreMatchSource
import com.lpu.finditcampus.domain.model.Item
import com.lpu.finditcampus.domain.model.ItemMatch
import com.lpu.finditcampus.domain.model.MatchSuggestion
import com.lpu.finditcampus.domain.repository.ItemRepository
import com.lpu.finditcampus.domain.repository.MatchRepository
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.mapLatest

class MatchRepositoryImpl(
    private val authSource: FirebaseAuthSource,
    private val matchSource: FirestoreMatchSource,
    private val itemRepository: ItemRepository,
    private val functionClient: CloudFunctionClient? = null
) : MatchRepository {

    override fun observeMatches(): Flow<Resource<List<ItemMatch>>> {
        val currentUserId = authSource.currentUserId
        if (currentUserId.isNullOrBlank()) {
            return flow {
                emit(Resource.Error("You must be signed in to view match suggestions."))
            }
        }

        return matchSource.observeMatchesForUser(currentUserId)
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    override fun observeMatchSuggestions(): Flow<Resource<List<MatchSuggestion>>> {
        val currentUserId = authSource.currentUserId
        if (currentUserId.isNullOrBlank()) {
            return flow {
                emit(Resource.Error("You must be signed in to view match suggestions."))
            }
        }

        return matchSource.observeMatchesForUser(currentUserId).mapLatest { resource ->
            when (resource) {
                is Resource.Loading -> Resource.Loading
                is Resource.Error -> Resource.Error(resource.message, resource.cause)
                is Resource.Success -> {
                    val suggestions = enrichMatchesWithItems(
                        matches = resource.data,
                        currentUserId = currentUserId
                    )
                    Resource.Success(suggestions)
                }
            }
        }
    }

    override fun dismissMatch(matchId: String): Flow<Resource<Unit>> = flow {
        emit(Resource.Loading)
        try {
            authSource.currentUserId
                ?: throw IllegalStateException("You must be signed in to dismiss a match.")
            val cleanMatchId = matchId.trim()
            if (cleanMatchId.isBlank()) {
                throw IllegalArgumentException("Match ID cannot be empty.")
            }
            val client = functionClient
                ?: throw IllegalStateException("Cloud Function client unavailable for match dismissal.")
            client.postMap("api/matches/dismiss", mapOf("matchId" to cleanMatchId))
            emit(Resource.Success(Unit))
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            emit(Resource.Error(e.localizedMessage ?: "Failed to dismiss match.", e))
        }
    }

    override fun reconcileMatches(): Flow<Resource<Unit>> = flow {
        emit(Resource.Loading)
        try {
            val currentUserId = authSource.currentUserId
                ?: throw IllegalStateException("You must be signed in to sync match suggestions.")

            itemRepository.reconcilePendingMatchSyncs()

            val client = functionClient
            if (client != null) {
                val reportsResult = itemRepository.getMyReports(currentUserId)
                    .firstOrNull { it !is Resource.Loading }
                if (reportsResult is Resource.Error) {
                    throw reportsResult.cause ?: IllegalStateException(reportsResult.message)
                }
                val activeOwnedIds = (reportsResult as? Resource.Success)?.data
                    ?.filter { it.status == com.lpu.finditcampus.domain.model.ItemStatus.ACTIVE }
                    ?.take(10)
                    ?.map { it.itemId }
                    .orEmpty()

                var succeededCount = 0
                var lastWorkerError: Throwable? = null
                for (itemId in activeOwnedIds) {
                    runCatching {
                        client.postMap(
                            "api/matches/process",
                            mapOf("itemId" to itemId, "event" to "RECONCILE")
                        )
                    }.onSuccess {
                        succeededCount++
                    }.onFailure { err ->
                        if (err is kotlinx.coroutines.CancellationException) throw err
                        lastWorkerError = err
                    }
                }
                if (activeOwnedIds.isNotEmpty() && succeededCount == 0 && lastWorkerError != null) {
                    throw lastWorkerError!!
                }
            }
            emit(Resource.Success(Unit))
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            emit(Resource.Error(e.localizedMessage ?: "Failed to reconcile match suggestions.", e))
        }
    }

    private suspend fun enrichMatchesWithItems(
        matches: List<ItemMatch>,
        currentUserId: String
    ): List<MatchSuggestion> = coroutineScope {
        if (matches.isEmpty()) return@coroutineScope emptyList()

        val uniqueItemIds = matches
            .flatMap { listOf(it.lostItemId, it.foundItemId) }
            .filter { it.isNotBlank() }
            .distinct()

        val itemsById: Map<String, Item?> = uniqueItemIds
            .map { itemId ->
                async {
                    itemId to loadItemSafely(itemId)
                }
            }
            .awaitAll()
            .toMap()

        matches.map { match ->
            MatchSuggestion(
                match = match,
                lostItem = itemsById[match.lostItemId],
                foundItem = itemsById[match.foundItemId],
                currentUserId = currentUserId
            )
        }
    }

    private suspend fun loadItemSafely(itemId: String): Item? {
        return runCatching {
            val result = itemRepository.getItemById(itemId)
                .firstOrNull { it !is Resource.Loading }
            (result as? Resource.Success)?.data
        }.getOrNull()
    }
}
