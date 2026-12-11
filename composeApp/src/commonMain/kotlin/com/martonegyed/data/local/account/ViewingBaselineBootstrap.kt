package com.martonegyed.data.local.account

import com.martonegyed.data.remote.account.RemoteViewing
import com.martonegyed.data.remote.account.ViewingChange
import com.martonegyed.data.remote.account.ViewingPage
import com.martonegyed.data.remote.account.stableKey
import com.martonegyed.data.remote.account.validateAccountFilmMergeEvent
import com.martonegyed.domain.model.MovieLogRules

class ViewingBaselineBootstrap(private val store: ViewingSyncStore) {
    private val db get() = store.db
    private val q get() = db.viewingBaselineBootstrapQueries
    private val sync get() = db.viewingSyncQueries
    private val identities get() = db.watchlistDownloadQueries
    private val reviews get() = db.viewingResolutionQueries
    val state get() = q.state().executeAsOne()

    fun start() = db.transaction {
        q.start(store.control.revision)
        if (state.target == 0L) q.finish()
    }

    fun apply(page: ViewingPage) = db.transaction {
        val initial = state
        if (initial.complete == 1L) return@transaction
        val target = requireNotNull(initial.target)
        var previous = initial.cursor
        var processed = previous
        page.changes.forEach { change ->
            require(change.revision > previous)
            previous = change.revision
            if (change.revision <= target) {
                observe(change)
                processed = change.revision
            }
        }
        require(page.nextRevision == previous)
        if (processed > initial.cursor) q.advance(processed)
        if (processed >= target) q.finish()
        else check(page.changes.isNotEmpty() && previous <= target) { "Viewing history is incomplete; baseline preparation will retry" }
    }

    private fun observe(change: ViewingChange) {
        change.filmMerge?.let { merge ->
            validateAccountFilmMergeEvent(merge, store.ownerId)
            require(change.movie == merge.targetAfter && change.log == null && change.mutation == null && change.resolution == null)
            val remote = stableKey(merge.targetAfter.id)
            val local = identities.localIdentity(remote).executeAsOneOrNull() ?: remote
            val movie = identities.localMovie(local).executeAsOneOrNull()
            if (movie != null && db.canReceiveIdentity(merge.targetAfter, local)) {
                merge.viewingsAfter.forEach { record(it, remote, local, movie.id) }
            }
            return
        }
        val movie = change.movie
        require(stableKey(movie.ownerId) == stableKey(store.ownerId))
        val remoteMovie = stableKey(movie.id)
        val localKey = identities.localIdentity(remoteMovie).executeAsOneOrNull()
            ?: remoteMovie
        val localMovie = identities.localMovie(localKey).executeAsOneOrNull()
        if (localMovie != null && !db.canReceiveIdentity(movie, localKey)) return
        val snapshots = listOfNotNull(change.log, change.mutation?.after) + change.resolution?.logs.orEmpty()
        snapshots.forEach { log -> record(log, remoteMovie, localKey, localMovie?.id) }
    }

    private fun record(log: RemoteViewing, remoteMovie: String, localMovieKey: String, localMovieId: Long?) {
        val id = stableKey(log.id)
        require(stableKey(log.ownerId) == stableKey(store.ownerId) && stableKey(log.movieId) == remoteMovie && log.version > 0)
        MovieLogRules.dateOrNull(log.watchedDate)
        MovieLogRules.dateOrNull(log.loggedDate)
        MovieLogRules.dateOrNull(log.ratedDate)
        require(log.rating == null || (log.rating in 0.5..5.0 && log.rating * 2 % 1 == 0.0))
        if (log.deletedAt != null || reviews.isRetired(id).executeAsOne() > 0 ||
            reviews.heldOne("log:$id").executeAsOneOrNull() != null) return
        val local = sync.log(id).executeAsOneOrNull()
        val pending = db.viewingMutationQueries.dirtyOne(id).executeAsOneOrNull()
        if (local != null) {
            if (local.movieId != localMovieId || sync.removed("log:$id").executeAsOne() > 0) return
        } else if (pending == null || pending.deleted != 1L || pending.movieStableId != localMovieKey) return
        store.saveBaseline(log)
    }
}
