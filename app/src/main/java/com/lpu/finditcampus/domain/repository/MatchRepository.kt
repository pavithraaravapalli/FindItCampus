package com.lpu.finditcampus.domain.repository

import com.lpu.finditcampus.core.common.Resource
import com.lpu.finditcampus.domain.model.ItemMatch
import com.lpu.finditcampus.domain.model.MatchSuggestion
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

interface MatchRepository {
    fun observeMatches(): Flow<Resource<List<ItemMatch>>>

    fun observeMatchSuggestions(): Flow<Resource<List<MatchSuggestion>>>

    fun dismissMatch(matchId: String): Flow<Resource<Unit>> =
        flowOf(Resource.Error("Match dismissal is not configured."))

    fun reconcileMatches(): Flow<Resource<Unit>> =
        flowOf(Resource.Success(Unit))
}
