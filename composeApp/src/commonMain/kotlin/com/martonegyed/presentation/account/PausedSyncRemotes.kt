package com.martonegyed.presentation.account

import com.martonegyed.data.database.WatchlistPendingOperation
import com.martonegyed.data.remote.account.*

internal class PausedWatchlistRemote(private val delegate: WatchlistRemote, private val pause: SyncPause) : WatchlistRemote {
    override suspend fun pull(after: Long): WatchlistPage { pause.requireAllowed(); return delegate.pull(after) }
    override suspend fun push(operation: WatchlistPendingOperation, remoteId: String): WatchlistReply {
        pause.requireAllowed()
        return delegate.push(operation, remoteId)
    }
}

internal class PausedViewingRemote(private val delegate: ViewingRemote, private val pause: SyncPause) : ViewingRemote {
    override suspend fun append(addition: ViewingAddition): ViewingReply { pause.requireAllowed(); return delegate.append(addition) }
    override suspend fun pull(after: Long): ViewingPage { pause.requireAllowed(); return delegate.pull(after) }
    override suspend fun resolve(request: ViewingResolutionRequest): ViewingResolutionReply { pause.requireAllowed(); return delegate.resolve(request) }
    override suspend fun mutate(request: ViewingMutationRequest): ViewingMutationReply { pause.requireAllowed(); return delegate.mutate(request) }
    override suspend fun resolveDeleted(request: DeletedViewingResolutionRequest): ViewingMutationReply { pause.requireAllowed(); return delegate.resolveDeleted(request) }
    override suspend fun appendRating(addition: RatingOnlyAddition): ViewingReply { pause.requireAllowed(); return delegate.appendRating(addition) }
    override suspend fun findViewing(id: String): ViewingLookup? { pause.requireAllowed(); return delegate.findViewing(id) }
    override suspend fun restoreFilm(request: FilmRestoreRequest): WatchlistReply { pause.requireAllowed(); return delegate.restoreFilm(request) }
    override suspend fun appendSelected(request: SelectedViewingRequest): ViewingReply { pause.requireAllowed(); return delegate.appendSelected(request) }
    override suspend fun findFilmCandidates(addition: ViewingAddition, linkedRemoteId: String?): List<WatchlistMovie> {
        pause.requireAllowed()
        return delegate.findFilmCandidates(addition, linkedRemoteId)
    }
}
