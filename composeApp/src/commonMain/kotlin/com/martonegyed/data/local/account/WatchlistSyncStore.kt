package com.martonegyed.data.local.account

import com.martonegyed.data.database.CineGraphDatabase
import com.martonegyed.data.database.WatchlistPendingOperation
import com.martonegyed.data.remote.account.*
import kotlinx.serialization.json.Json

data class WatchlistConflict(val key: String, val title: String, val local: Boolean?, val cloud: Boolean?, val canKeepLocal: Boolean)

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

    fun applyPage(page: WatchlistPage) = db.transaction {
        var revision = cursor
        page.changes.forEach { change ->
            require(change.revision > revision)
            validate(change.movie)
            receive(change.movie)
            revision = change.revision
        }
        require(page.nextRevision == revision)
        q.setCursor(revision)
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
                reply.movie?.let { it.inWatchlist && it.deletedAt == null }, reply.movie?.deletedAt == null)
        }
        val pendingKeys = db.watchlistSyncQueries.conflicts().executeAsList().map { it.movieStableId }.toSet()
        return outgoing + q.conflicts().executeAsList().filter { it.movieStableId !in pendingKeys }.map {
            val movie = json.decodeFromString<WatchlistMovie>(it.payload)
            WatchlistConflict("download:" + it.remoteId, it.title,
                it.movieStableId?.let { key -> q.dirty(key).executeAsOneOrNull()?.inWatchlist == 1L },
                movie.inWatchlist && movie.deletedAt == null, it.movieStableId?.let { key -> q.dirty(key).executeAsOneOrNull() != null } == true && movie.deletedAt == null)
        }
    }

    fun resolve(key: String, keepLocal: Boolean) = db.transaction {
        if (key.startsWith("download:")) {
            val row = q.conflicts().executeAsList().first { "download:" + it.remoteId == key }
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

    private fun resolveMovie(movie: WatchlistMovie, local: String, keepLocal: Boolean) {
        validate(movie)
        if (keepLocal) {
            require(movie.deletedAt == null)
            require(q.dirty(local).executeAsOneOrNull() != null) { "No pending local edit" }
            link(movie, local)
            db.watchlistSyncQueries.saveRemoteVersion(local, movie.version)
        } else {
            apply(movie, local)
            q.clearDirty(local)
        }
        q.clearPending(local)
    }
}
