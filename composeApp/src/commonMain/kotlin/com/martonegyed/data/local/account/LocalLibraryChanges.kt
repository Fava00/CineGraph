package com.martonegyed.data.local.account

import app.cash.sqldelight.coroutines.asFlow
import com.martonegyed.data.database.CineGraphDatabase
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge

@OptIn(ExperimentalCoroutinesApi::class)
internal fun CineGraphDatabase.localLibraryChanges() = merge(
    movieEntityQueries.syncLocalMovieActivity().asFlow().drop(1).map { Unit },
    movieEntityQueries.syncLocalLogActivity().asFlow().drop(1).map { Unit },
    movieEntityQueries.syncLocalLibraryActivity().asFlow().drop(1).map { Unit }
)
