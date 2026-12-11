package com.martonegyed.data.remote.account

import com.martonegyed.data.database.WatchlistPendingOperation
import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.postgrest
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

internal fun stableKey(value: String): String = value.replace("-", "").lowercase().also {
    require(it.matches(Regex("[0-9a-f]{32}"))) { "Invalid sync identity" }
}

@Serializable
data class WatchlistMovie(
    val id: String,
    @SerialName("owner_id") val ownerId: String,
    val version: Long,
    @SerialName("import_title") val title: String,
    @SerialName("import_year") val year: Int? = null,
    @SerialName("tmdb_id") val tmdbId: Long? = null,
    @SerialName("imdb_id") val imdbId: String? = null,
    @SerialName("letterboxd_uri") val letterboxdUri: String? = null,
    @SerialName("in_watchlist") val inWatchlist: Boolean,
    @SerialName("added_date") val addedDate: String? = null,
    @SerialName("deleted_at") val deletedAt: String? = null
)

@Serializable
data class WatchlistReply(val status: String, val movie: WatchlistMovie? = null, val revision: Long)
@Serializable
data class WatchlistChange(val revision: Long, val movie: WatchlistMovie,
    @SerialName("film_merge") val filmMerge: AccountFilmMergeEvent? = null)
@Serializable
data class WatchlistPage(val changes: List<WatchlistChange>, @SerialName("next_revision") val nextRevision: Long)

interface WatchlistRemote {
    suspend fun push(operation: WatchlistPendingOperation, remoteId: String): WatchlistReply
    suspend fun pull(after: Long): WatchlistPage
}

class SupabaseWatchlistRemote(private val client: SupabaseClient, private val ownerId: String) : WatchlistRemote {
    private fun checkOwner() {
        if (client.auth.currentUserOrNull()?.id != ownerId) throw SyncSessionUnavailableException()
    }

    override suspend fun push(operation: WatchlistPendingOperation, remoteId: String): WatchlistReply {
        checkOwner()
        val reply = client.postgrest.rpc("apply_watchlist_change", buildJsonObject {
            put("p_operation_id", operation.operationId)
            put("p_movie_id", remoteId)
            put("p_expected_version", operation.expectedVersion)
            put("p_in_watchlist", operation.inWatchlist == 1L)
            put("p_title", operation.title)
            put("p_year", operation.year?.let(::JsonPrimitive) ?: JsonNull)
            put("p_tmdb_id", operation.tmdbId?.toLongOrNull()?.takeIf { it > 0 }?.let(::JsonPrimitive) ?: JsonNull)
            put("p_imdb_id", operation.imdbId?.let(::JsonPrimitive) ?: JsonNull)
            put("p_letterboxd_uri", operation.letterboxdUri?.let(::JsonPrimitive) ?: JsonNull)
            put("p_added_date", operation.addedDate?.let(::JsonPrimitive) ?: JsonNull)
        }).decodeAs<WatchlistReply>()
        checkOwner()
        return reply
    }

    override suspend fun pull(after: Long): WatchlistPage {
        checkOwner()
        val page = client.postgrest.rpc("pull_watchlist_changes", buildJsonObject {
            put("p_after_revision", after)
            put("p_limit", 100)
        }).decodeAs<WatchlistPage>()
        checkOwner()
        return page
    }
}
