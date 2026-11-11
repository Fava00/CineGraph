package com.martonegyed.data.remote.account

import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.query.Columns
import io.github.jan.supabase.postgrest.query.Count
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@Serializable
data class ViewingAddition(
    @SerialName("p_operation_id") val operationId: String,
    @SerialName("p_movie_id") val movieId: String,
    @SerialName("p_title") val title: String,
    @SerialName("p_year") val year: Int? = null,
    @SerialName("p_tmdb_id") val tmdbId: Long? = null,
    @SerialName("p_imdb_id") val imdbId: String? = null,
    @SerialName("p_letterboxd_uri") val letterboxdUri: String? = null,
    @SerialName("p_log_id") val logId: String? = null,
    @SerialName("p_watched_date") val watchedDate: String? = null,
    @SerialName("p_logged_date") val loggedDate: String? = null,
    @SerialName("p_is_rewatch") val rewatch: Boolean = false,
    @SerialName("p_source_type") val source: String = "MANUAL"
)

@Serializable
data class RatingOnlyAddition(
    @SerialName("p_operation_id") val operationId: String,
    @SerialName("p_movie_id") val movieId: String,
    @SerialName("p_title") val title: String,
    @SerialName("p_year") val year: Int?,
    @SerialName("p_tmdb_id") val tmdbId: Long?,
    @SerialName("p_imdb_id") val imdbId: String?,
    @SerialName("p_letterboxd_uri") val letterboxdUri: String?,
    @SerialName("p_log_id") val logId: String,
    @SerialName("p_logged_date") val loggedDate: String?,
    @SerialName("p_rated_date") val ratedDate: String?,
    @SerialName("p_rating") val rating: Double?,
    @SerialName("p_review") val review: String?,
    @SerialName("p_source_type") val source: String,
    @SerialName("p_created_at") val createdAt: String?
)

@Serializable
data class RemoteViewing(
    val id: String,
    @SerialName("owner_id") val ownerId: String,
    @SerialName("movie_id") val movieId: String,
    @SerialName("watched_date") val watchedDate: String? = null,
    @SerialName("logged_date") val loggedDate: String? = null,
    @SerialName("is_rewatch") val rewatch: Boolean = false,
    @SerialName("source_type") val source: String,
    @SerialName("deleted_at") val deletedAt: String? = null,
    val version: Long = 1,
    val rating: Double? = null,
    val review: String? = null,
    @SerialName("rated_date") val ratedDate: String? = null,
    @SerialName("created_at") val createdAt: String? = null
)

@Serializable
data class ViewingChange(val revision: Long, val movie: WatchlistMovie, val log: RemoteViewing? = null,
    val resolution: ViewingResolutionEvent? = null, val mutation: ViewingMutationEvent? = null)

@Serializable
data class ViewingMutationEvent(val before: RemoteViewing, val after: RemoteViewing)

@Serializable
data class ViewingMutationFields(
    @SerialName("watched_date") val watchedDate: String?,
    @SerialName("logged_date") val loggedDate: String?,
    @SerialName("rated_date") val ratedDate: String?,
    val rating: Double?, val review: String?,
    @SerialName("created_at") val createdAt: String?,
    @SerialName("is_rewatch") val rewatch: Boolean,
    @SerialName("source_type") val source: String
)

@Serializable
data class ViewingMutationRequest(
    @SerialName("p_operation_id") val operationId: String,
    @SerialName("p_log_id") val logId: String,
    @SerialName("p_expected_version") val expectedVersion: Long,
    @SerialName("p_delete") val delete: Boolean,
    @SerialName("p_fields") val fields: ViewingMutationFields?
)

@Serializable
data class ViewingMutationReply(val status: String, val revision: Long? = null, val movie: WatchlistMovie? = null,
    val log: RemoteViewing? = null, val mutation: ViewingMutationEvent? = null)

@Serializable
data class DeletedViewingResolutionRequest(
    @SerialName("p_operation_id") val operationId: String,
    @SerialName("p_log_id") val logId: String,
    @SerialName("p_expected_version") val expectedVersion: Long,
    @SerialName("p_choice") val choice: String,
    @SerialName("p_fields") val fields: ViewingMutationFields?
)

@Serializable
data class ViewingResolutionEvent(val logs: List<RemoteViewing>, val retired: List<String> = emptyList(),
    val before: List<RemoteViewing> = emptyList())

@Serializable
data class ViewingResolutionRequest(
    @SerialName("p_operation_id") val operationId: String,
    @SerialName("p_remote_log_id") val remoteLogId: String,
    @SerialName("p_expected_version") val expectedVersion: Long,
    @SerialName("p_local") val local: RemoteViewing?,
    @SerialName("p_choice") val choice: String,
    @SerialName("p_copy_id") val copyId: String
)

@Serializable
data class ViewingResolutionReply(val status: String, val change: ViewingChange? = null)
@Serializable
data class ViewingReply(val status: String, val movie: WatchlistMovie? = null, val log: RemoteViewing? = null, val revision: Long)
@Serializable
data class ViewingPage(val changes: List<ViewingChange>, @SerialName("next_revision") val nextRevision: Long,
    @SerialName("mutation_protocol") val mutationProtocol: Int = 0)

data class ViewingLookup(val movie: WatchlistMovie, val log: RemoteViewing)

@Serializable
data class FilmRestoreRequest(@SerialName("p_operation_id") val operationId: String,
    @SerialName("p_movie_id") val movieId: String, @SerialName("p_expected_version") val expectedVersion: Long)

@Serializable
data class SelectedViewingRequest(@SerialName("p_operation_id") val operationId: String,
    @SerialName("p_movie_id") val movieId: String, @SerialName("p_expected_movie_version") val expectedMovieVersion: Long,
    @SerialName("p_title") val title: String, @SerialName("p_year") val year: Int?,
    @SerialName("p_log_id") val logId: String?, @SerialName("p_watched_date") val watchedDate: String?,
    @SerialName("p_logged_date") val loggedDate: String?, @SerialName("p_is_rewatch") val rewatch: Boolean,
    @SerialName("p_source_type") val source: String)

interface ViewingRemote {
    suspend fun append(addition: ViewingAddition): ViewingReply
    suspend fun pull(after: Long): ViewingPage
    suspend fun resolve(request: ViewingResolutionRequest): ViewingResolutionReply = error("Viewing resolution is unavailable")
    suspend fun mutate(request: ViewingMutationRequest): ViewingMutationReply = error("Viewing changes are unavailable")
    suspend fun resolveDeleted(request: DeletedViewingResolutionRequest): ViewingMutationReply = error("Deletion resolution is unavailable")
    suspend fun appendRating(addition: RatingOnlyAddition): ViewingReply = error("Rating sync is unavailable")
    suspend fun findViewing(id: String): ViewingLookup? = error("Viewing lookup is unavailable")
    suspend fun restoreFilm(request: FilmRestoreRequest): WatchlistReply = error("Film restoration is unavailable")
    suspend fun appendSelected(request: SelectedViewingRequest): ViewingReply = error("Selected-film upload is unavailable")
    suspend fun findFilmCandidates(addition: ViewingAddition, linkedRemoteId: String?): List<WatchlistMovie> = error("Film lookup is unavailable")
}

class SupabaseViewingRemote(private val client: SupabaseClient, private val ownerId: String) : ViewingRemote {
    private val json = Json { encodeDefaults = true }
    private fun checkOwner() { if (client.auth.currentUserOrNull()?.id != ownerId) throw SyncSessionUnavailableException() }
    override suspend fun appendSelected(request: SelectedViewingRequest): ViewingReply {
        checkOwner()
        val reply = client.postgrest.rpc("append_viewing_to_selected_film", json.encodeToJsonElement(request).jsonObject).decodeAs<ViewingReply>()
        checkOwner()
        return reply
    }
    override suspend fun findFilmCandidates(addition: ViewingAddition, linkedRemoteId: String?): List<WatchlistMovie> {
        checkOwner()
        val compact = stableKey(addition.movieId)
        val uuid = "${compact.substring(0, 8)}-${compact.substring(8, 12)}-${compact.substring(12, 16)}-${compact.substring(16, 20)}-${compact.substring(20)}"
        val linkedUuid = linkedRemoteId?.let { stableKey(it) }?.let { "${it.substring(0, 8)}-${it.substring(8, 12)}-${it.substring(12, 16)}-${it.substring(16, 20)}-${it.substring(20)}" }
        val filters = listOfNotNull("id" to uuid, linkedUuid?.let { "id" to it }, addition.tmdbId?.let { "tmdb_id" to it },
            addition.imdbId?.let { "imdb_id" to it }, addition.letterboxdUri?.let { "letterboxd_uri" to it })
        val result = mutableListOf<WatchlistMovie>()
        for ((column, value) in filters.distinct()) {
            val response = client.postgrest.from("library_movies").select(Columns.list("id", "owner_id", "version", "import_title",
                "import_year", "tmdb_id", "imdb_id", "letterboxd_uri", "in_watchlist", "added_date", "deleted_at")) {
                count(Count.EXACT)
                limit(51)
                filter { eq("owner_id", ownerId); eq(column, value) }
            }
            val rows = response.decodeList<WatchlistMovie>()
            checkOwner()
            val total = requireNotNull(response.countOrNull()) { "Could not verify all matching account films." }
            check(total <= 50 && total == rows.size.toLong()) { "Too many matching account films to review safely." }
            rows.forEach { require(stableKey(it.ownerId) == stableKey(ownerId) && it.version > 0); stableKey(it.id) }
            result.addAll(rows)
        }
        return result.distinctBy { stableKey(it.id) }
    }
    override suspend fun restoreFilm(request: FilmRestoreRequest): WatchlistReply {
        checkOwner()
        val reply = client.postgrest.rpc("restore_deleted_library_movie", json.encodeToJsonElement(request).jsonObject).decodeAs<WatchlistReply>()
        checkOwner()
        return reply
    }
    override suspend fun findViewing(id: String): ViewingLookup? {
        checkOwner()
        val compact = stableKey(id)
        val uuid = "${compact.substring(0, 8)}-${compact.substring(8, 12)}-${compact.substring(12, 16)}-${compact.substring(16, 20)}-${compact.substring(20)}"
        val log = client.postgrest.from("movie_logs").select(Columns.list("id", "owner_id", "movie_id", "watched_date",
            "logged_date", "is_rewatch", "source_type", "deleted_at", "version", "rating", "review", "rated_date", "created_at")) {
            filter { eq("owner_id", ownerId); eq("id", uuid) }
        }.decodeSingleOrNull<RemoteViewing>()
        checkOwner()
        if (log == null) return null
        require(stableKey(log.ownerId) == stableKey(ownerId) && stableKey(log.id) == compact)
        val movie = client.postgrest.from("library_movies").select(Columns.list("id", "owner_id", "version", "import_title",
            "import_year", "tmdb_id", "imdb_id", "letterboxd_uri", "in_watchlist", "added_date", "deleted_at")) {
            filter { eq("owner_id", ownerId); eq("id", log.movieId) }
        }.decodeSingleOrNull<WatchlistMovie>() ?: error("The shared film is unavailable.")
        checkOwner()
        require(stableKey(movie.ownerId) == stableKey(ownerId) && stableKey(movie.id) == stableKey(log.movieId))
        return ViewingLookup(movie, log)
    }
    override suspend fun appendRating(addition: RatingOnlyAddition): ViewingReply {
        checkOwner()
        val reply = client.postgrest.rpc("append_rating_only", json.encodeToJsonElement(addition).jsonObject).decodeAs<ViewingReply>()
        checkOwner()
        return reply
    }
    override suspend fun resolveDeleted(request: DeletedViewingResolutionRequest): ViewingMutationReply {
        checkOwner()
        val reply = client.postgrest.rpc("resolve_deleted_viewing", json.encodeToJsonElement(request).jsonObject).decodeAs<ViewingMutationReply>()
        checkOwner()
        return reply
    }
    override suspend fun mutate(request: ViewingMutationRequest): ViewingMutationReply {
        checkOwner()
        val reply = client.postgrest.rpc("mutate_viewing", json.encodeToJsonElement(request).jsonObject).decodeAs<ViewingMutationReply>()
        checkOwner()
        return reply
    }
    override suspend fun resolve(request: ViewingResolutionRequest): ViewingResolutionReply {
        checkOwner()
        val reply = client.postgrest.rpc("resolve_viewing_review", json.encodeToJsonElement(request).jsonObject).decodeAs<ViewingResolutionReply>()
        checkOwner()
        return reply
    }
    override suspend fun append(addition: ViewingAddition): ViewingReply {
        checkOwner()
        val reply = client.postgrest.rpc("append_viewing", json.encodeToJsonElement(addition).jsonObject).decodeAs<ViewingReply>()
        checkOwner()
        return reply
    }
    override suspend fun pull(after: Long): ViewingPage {
        checkOwner()
        val page = client.postgrest.rpc("pull_viewing_additions", kotlinx.serialization.json.buildJsonObject {
            put("p_after_revision", kotlinx.serialization.json.JsonPrimitive(after))
            put("p_limit", kotlinx.serialization.json.JsonPrimitive(100))
        }).decodeAs<ViewingPage>()
        checkOwner()
        return page
    }
}
