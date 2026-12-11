package com.martonegyed.data.local.account

import com.martonegyed.data.database.CineGraphDatabase
import com.martonegyed.data.database.WatchlistPendingOperation
import com.martonegyed.data.remote.account.*
import kotlinx.serialization.json.Json

data class WatchlistFilmCandidate(val id: String, val title: String, val year: Long, val tmdbId: String?,
    val imdbId: String?, val letterboxdUri: String?, val inWatchlist: Boolean, val selectable: Boolean)

data class WatchlistConflict(val key: String, val title: String, val local: Boolean?, val cloud: Boolean?, val canKeepLocal: Boolean,
    val candidates: List<WatchlistFilmCandidate> = emptyList(), val needsFilmChoice: Boolean = false,
    val cloudVersion: Long? = null, val pendingUpload: Boolean = false)

internal class WatchlistFilmMergeHeld :
    IllegalStateException("A film merge needs to be reconciled before watchlist sync can continue.")

class WatchlistSyncStore(internal val db: CineGraphDatabase, private val ownerId: String) {
    val outbox = WatchlistOutbox(db)
    private val q get() = db.watchlistDownloadQueries
    private val json = Json { ignoreUnknownKeys = true }
    val enabled get() = db.watchlistSyncQueries.tracking().executeAsOne().enabled == 1L
    val paused get() = q.control().executeAsOne().paused == 1L
    val cursor get() = q.control().executeAsOne().revision
    val backupPending get() = db.backupMergeQueries.deferredWatchlistCount().executeAsOne()
    val pending get() = db.watchlistSyncQueries.pendingCount().executeAsOne() + backupPending
    internal fun reconcileBackup() = db.transactionWithResult {
        val moved = BackupWatchlistReconciliation(db).reconcile()
        db.watchlistSyncQueries.conflicts().executeAsList().forEach { conflict ->
            val operation = db.watchlistSyncQueries.pendingByOperation(conflict.operationId).executeAsOneOrNull()
            val reply = runCatching { json.decodeFromString<WatchlistReply>(requireNotNull(conflict.conflict)) }.getOrNull()
            if (operation != null && reply != null) rebaseNewViewingFilm(operation, reply)
        }
        moved
    }
    fun pause(value: Boolean) = q.setPaused(if (value) 1 else 0)
    fun remoteId(operation: WatchlistPendingOperation): String = q.remoteIdentity(operation.movieStableId).executeAsOneOrNull() ?: operation.movieStableId

    private fun link(movie: WatchlistMovie, local: String) {
        val remote = stableKey(movie.id)
        q.linkIdentity(remote, local)
        require(q.localIdentity(remote).executeAsOneOrNull() == local && q.remoteIdentity(local).executeAsOneOrNull() == remote) {
            "Movie is already linked to a different identity"
        }
    }

    private fun validate(movie: WatchlistMovie) {
        require(stableKey(movie.ownerId) == stableKey(ownerId))
        stableKey(movie.id)
        require(movie.version > 0 && movie.title.isNotBlank())
    }

    fun acceptReply(operation: WatchlistPendingOperation, reply: WatchlistReply) = db.transaction {
        val movie = reply.movie
        movie?.let(::validate)
        require(reply.status in setOf("applied", "conflict", "identity_conflict"))
        if (reply.status == "applied") {
            require(movie != null && stableKey(movie.id) == stableKey(remoteId(operation)))
            require(movie.inWatchlist == (operation.inWatchlist == 1L) && movie.deletedAt == null)
            link(movie, operation.movieStableId)
            outbox.acknowledge(operation.operationId, movie.version)
        } else if (!rebaseNewViewingFilm(operation, reply)) outbox.conflict(operation.operationId, json.encodeToString(reply))
    }

    private fun rebaseNewViewingFilm(operation: WatchlistPendingOperation, reply: WatchlistReply): Boolean {
        val movie = reply.movie ?: return false
        val local = operation.movieStableId
        val remote = stableKey(movie.id)
        val current = db.watchlistSyncQueries.pendingByOperation(operation.operationId).executeAsOneOrNull() ?: return false
        val viewing = db.viewingSyncQueries.record("movie:$local").executeAsOneOrNull()
        val dirty = q.dirty(local).executeAsOneOrNull()
        if (reply.status != "conflict" || current.expectedVersion != 0L || current.inWatchlist != 1L ||
            dirty?.inWatchlist != 1L || movie.deletedAt != null || movie.version != 1L || movie.inWatchlist ||
            stableKey(remoteId(current)) != remote || q.version(local).executeAsOneOrNull() != null ||
            viewing?.state != "sent" || viewing.movieStableId != local || viewing.logStableId != null ||
            q.localIdentity(remote).executeAsOneOrNull()?.let { it != local } == true ||
            q.remoteIdentity(local).executeAsOneOrNull()?.let { stableKey(it) != remote } == true ||
            !db.canReceiveIdentity(movie, local)) return false
        validate(movie)
        link(movie, local)
        db.watchlistSyncQueries.saveRemoteVersion(local, movie.version)
        q.clearPending(local)
        q.removeConflict(remote)
        return true
    }

    fun applyPage(page: WatchlistPage) {
        val inbox = AccountFilmMergeInbox(db, ownerId)
        val mergeIndex = page.changes.indexOfFirst { it.filmMerge != null && !inbox.isApplied(it.filmMerge) }
        if (mergeIndex >= 0) {
            var previousRevision = cursor
            page.changes.forEach { require(it.revision > previousRevision); previousRevision = it.revision }
            require(page.nextRevision == previousRevision)
            val change = page.changes[mergeIndex]
            val event = requireNotNull(change.filmMerge)
            require(change.revision > cursor && (change.movie == event.sourceAfter || change.movie == event.targetAfter))
            validateAccountFilmMergeEvent(event, ownerId)
            val prefix = page.changes.take(mergeIndex)
            require(prefix.isEmpty() || change.revision > prefix.last().revision)
            if (prefix.isNotEmpty()) applyPage(WatchlistPage(prefix, prefix.last().revision))
            inbox.stage(event, viewing = false)
            if (!inbox.reconcileUnchangedSource(requireNotNull(event.operationId))) {
                throw WatchlistFilmMergeHeld()
            }
            applyPage(page.copy(changes = page.changes.drop(mergeIndex)))
            return
        }
        db.transaction {
        var revision = cursor
        page.changes.forEach { change ->
            require(change.revision > revision)
            if (change.filmMerge != null) {
                require((change.movie == change.filmMerge.sourceAfter || change.movie == change.filmMerge.targetAfter) && inbox.isApplied(change.filmMerge))
                revision = change.revision
                return@forEach
            }
            validate(change.movie)
            receive(change.movie)
            revision = change.revision
        }
        require(page.nextRevision == revision)
        q.setCursor(revision)
        }
    }

    private fun localKey(movie: WatchlistMovie): String? {
        val remote = stableKey(movie.id)
        return q.localIdentity(remote).executeAsOneOrNull()
            ?: q.localMovie(remote).executeAsOneOrNull()?.stableId
    }

    private fun candidates(movie: WatchlistMovie) = q.identityCandidates(movie.tmdbId?.toString(), movie.imdbId, movie.letterboxdUri).executeAsList()

    private fun receive(movie: WatchlistMovie) {
        val remote = stableKey(movie.id)
        val local = localKey(movie)
        if (local != null && (q.version(local).executeAsOneOrNull() ?: 0) >= movie.version) {
            if (movie.deletedAt == null && db.canReceiveIdentity(movie, local)) {
                outbox.applyingRemote { db.receiveMissingIdentity(movie, local) }
            }
            return
        }
        val collisions = if (local == null) candidates(movie) else emptyList()
        val key = local ?: collisions.singleOrNull()?.stableId
        if (collisions.isNotEmpty() || (key != null && (q.dirty(key).executeAsOneOrNull() != null || !db.canReceiveIdentity(movie, key)))) {
            q.saveConflict(remote, key, movie.title, json.encodeToString(movie))
            return
        }
        apply(movie, local ?: remote)
        q.removeConflict(remote)
    }

    private fun apply(movie: WatchlistMovie, local: String) = outbox.applyingRemote {
        if (q.localMovie(local).executeAsOneOrNull() == null) {
            require(candidates(movie).isEmpty()) { "Movie identifiers need review before linking" }
            q.createMovie(local, movie.title, movie.year?.toLong() ?: 0L, movie.tmdbId?.toString(), movie.imdbId, movie.letterboxdUri)
        }
        link(movie, local)
        db.receiveMissingIdentity(movie, local)
        q.applyFlag(local, if (movie.inWatchlist && movie.deletedAt == null) 1 else 0, movie.addedDate)
        db.watchlistSyncQueries.saveRemoteVersion(local, movie.version)
    }

    fun conflicts(): List<WatchlistConflict> {
        val outgoing = db.watchlistSyncQueries.conflicts().executeAsList().map { operation ->
            val reply = json.decodeFromString<WatchlistReply>(requireNotNull(operation.conflict))
            WatchlistConflict(operation.operationId, operation.title,
                q.dirty(operation.movieStableId).executeAsOneOrNull()?.inWatchlist == 1L,
                reply.movie?.let { it.inWatchlist && it.deletedAt == null }, reply.movie?.deletedAt == null,
                cloudVersion = reply.movie?.version)
        }
        val pendingKeys = db.watchlistSyncQueries.conflicts().executeAsList().map { it.movieStableId }.toSet()
        return outgoing + q.conflicts().executeAsList().filter { it.movieStableId !in pendingKeys }.map {
            val movie = json.decodeFromString<WatchlistMovie>(it.payload)
            val matches = if (it.movieStableId == null) candidates(movie) else emptyList()
            val options = matches.map { local ->
                val localFlag = db.movieEntityQueries.getMovieById(local.id).executeAsOneOrNull()?.inWatchlist == 1L
                val remoteId = stableKey(movie.id)
                val compatible = (movie.tmdbId == null || local.tmdbId == null || local.tmdbId.toLongOrNull() == movie.tmdbId) &&
                    (movie.imdbId == null || local.imdbId == null || movie.imdbId == local.imdbId) &&
                    (movie.letterboxdUri == null || local.letterboxdUri == null || movie.letterboxdUri == local.letterboxdUri) &&
                    q.remoteIdentity(local.stableId).executeAsOneOrNull()?.let(::stableKey).let { linked -> linked == null || linked == remoteId } &&
                    q.localIdentity(remoteId).executeAsOneOrNull().let { linked -> linked == null || linked == local.stableId } &&
                    db.watchlistSyncQueries.pendingForMovie(local.stableId).executeAsOneOrNull() == null
                WatchlistFilmCandidate(local.stableId, local.name, local.year, local.tmdbId, local.imdbId, local.letterboxdUri, localFlag, compatible)
            }
            WatchlistConflict("download:" + it.remoteId, it.title,
                it.movieStableId?.let { key -> q.localMovie(key).executeAsOneOrNull()?.let { local ->
                    db.movieEntityQueries.getMovieById(local.id).executeAsOneOrNull()?.inWatchlist == 1L
                } },
                movie.inWatchlist && movie.deletedAt == null, it.movieStableId?.let { key -> q.localMovie(key).executeAsOneOrNull() != null } == true && movie.deletedAt == null,
                options, matches.isNotEmpty(), movie.version,
                it.movieStableId?.let { id -> db.watchlistSyncQueries.pendingForMovie(id).executeAsOneOrNull() != null } == true)
        }
    }

    fun chooseFilm(shown: WatchlistConflict, localId: String) = db.transaction {
        require(shown.key.startsWith("download:") && conflicts().singleOrNull { it.key == shown.key } == shown)
        require(shown.candidates.any { it.id == localId && it.selectable }) { "This film changed; reopen review." }
        val row = q.conflicts().executeAsList().single { "download:" + it.remoteId == shown.key }
        val movie = json.decodeFromString<WatchlistMovie>(row.payload)
        validate(movie)
        link(movie, localId)
        if (db.requiresIdentityApproval(movie, localId)) db.approveIdentity(movie, localId)
        q.saveConflict(row.remoteId, localId, row.title, row.payload)
    }

    fun resolve(key: String, keepLocal: Boolean) = db.transaction {
        if (key.startsWith("download:")) {
            val row = q.conflicts().executeAsList().first { "download:" + it.remoteId == key }
            require(row.movieStableId?.let { db.watchlistSyncQueries.pendingForMovie(it).executeAsOneOrNull() } == null) {
                "A watchlist upload is still pending for this film."
            }
            require(row.movieStableId != null || candidates(json.decodeFromString<WatchlistMovie>(row.payload)).isEmpty()) {
                "Choose a local film before resolving this conflict."
            }
            val movie = json.decodeFromString<WatchlistMovie>(row.payload)
            val local = row.movieStableId ?: stableKey(movie.id)
            resolveMovie(movie, local, keepLocal)
            q.removeConflict(row.remoteId)
        } else {
            val operation = db.watchlistSyncQueries.pendingByOperation(key).executeAsOneOrNull() ?: return@transaction
            val reply = json.decodeFromString<WatchlistReply>(requireNotNull(operation.conflict))
            val movie = reply.movie
            if (movie != null) {
                resolveMovie(movie, operation.movieStableId, keepLocal)
                q.removeConflict(stableKey(movie.id))
            } else {
                if (keepLocal) db.watchlistSyncQueries.saveRemoteVersion(operation.movieStableId, 0)
                else {
                    outbox.applyingRemote { q.applyFlag(operation.movieStableId, 0, null) }
                    q.clearDirty(operation.movieStableId)
                }
                q.clearPending(operation.movieStableId)
            }
        }
    }

    fun resolve(shown: WatchlistConflict, keepLocal: Boolean) = db.transaction {
        require(conflicts().singleOrNull { it.key == shown.key } == shown) { "This watchlist conflict changed; reopen review." }
        resolve(shown.key, keepLocal)
    }

    private fun resolveMovie(movie: WatchlistMovie, local: String, keepLocal: Boolean) {
        validate(movie)
        if (keepLocal) {
            require(movie.deletedAt == null)
            require(q.localMovie(local).executeAsOneOrNull() != null) { "The local film is no longer available." }
            if (q.dirty(local).executeAsOneOrNull() == null) q.queueBackupState(local)
            link(movie, local)
            db.watchlistSyncQueries.saveRemoteVersion(local, movie.version)
        } else {
            apply(movie, local)
            q.clearDirty(local)
        }
        q.clearPending(local)
    }
}
