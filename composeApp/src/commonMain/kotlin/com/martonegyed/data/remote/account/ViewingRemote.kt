package com.martonegyed.data.remote.account

import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.query.Columns
import io.github.jan.supabase.postgrest.query.Count
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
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
    @SerialName("p_source_type") val source: String = "MANUAL",
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    @SerialName("p_details") val details: InitialViewingDetails? = null
)

@Serializable
data class InitialViewingDetails(val rating: Double?, @SerialName("rated_date") val ratedDate: String?,
    val review: String?, @SerialName("created_at") val createdAt: String?)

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
    val resolution: ViewingResolutionEvent? = null, val mutation: ViewingMutationEvent? = null,
    @SerialName("film_merge") val filmMerge: AccountFilmMergeEvent? = null)

@Serializable
data class AccountFilmMergeEvent(@SerialName("source_before") val sourceBefore: WatchlistMovie,
    @SerialName("source_after") val sourceAfter: WatchlistMovie,
    @SerialName("target_before") val targetBefore: WatchlistMovie,
    @SerialName("target_after") val targetAfter: WatchlistMovie,
    @SerialName("viewings_before") val viewingsBefore: List<RemoteViewing>,
    @SerialName("viewings_after") val viewingsAfter: List<RemoteViewing>,
    @SerialName("operation_id") val operationId: String? = null,
    @SerialName("target_viewings_before") val targetViewingsBefore: List<RemoteViewing>? = null,
    @SerialName("source_watched_before") val sourceWatchedBefore: Boolean? = null,
    @SerialName("target_watched_before") val targetWatchedBefore: Boolean? = null,
    @SerialName("target_watched_after") val targetWatchedAfter: Boolean? = null)

internal fun validateAccountFilmMergeEvent(event: AccountFilmMergeEvent, ownerId: String) {
    val owner = stableKey(ownerId)
    stableKey(requireNotNull(event.operationId))
    val source = stableKey(event.sourceBefore.id)
    val target = stableKey(event.targetBefore.id)
    require(source != target && stableKey(event.sourceAfter.id) == source && stableKey(event.targetAfter.id) == target)
    listOf(event.sourceBefore, event.sourceAfter, event.targetBefore, event.targetAfter).forEach {
        require(stableKey(it.ownerId) == owner && it.version > 0 && it.title.isNotBlank())
    }
    require(event.sourceBefore.deletedAt == null && event.targetBefore.deletedAt == null &&
        event.sourceAfter.deletedAt != null && event.targetAfter.deletedAt == null &&
        event.sourceAfter.version == event.sourceBefore.version + 1 && event.targetAfter.version == event.targetBefore.version + 1 &&
        !event.sourceAfter.inWatchlist && event.targetAfter.inWatchlist == (event.sourceBefore.inWatchlist || event.targetBefore.inWatchlist))
    require(event.viewingsBefore.size <= 500 && event.viewingsBefore.size == event.viewingsAfter.size)
    val before = event.viewingsBefore.associateBy { stableKey(it.id) }
    val after = event.viewingsAfter.associateBy { stableKey(it.id) }
    require(before.size == event.viewingsBefore.size && after.size == event.viewingsAfter.size && before.keys == after.keys)
    before.forEach { (id, old) ->
        val new = requireNotNull(after[id])
        require(stableKey(old.ownerId) == owner && stableKey(new.ownerId) == owner &&
            stableKey(old.movieId) == source && stableKey(new.movieId) == target && old.version > 0 && new.version == old.version + 1 &&
            old.deletedAt == null && new == old.copy(id = new.id, ownerId = new.ownerId, movieId = new.movieId, version = new.version))
    }
    event.targetViewingsBefore?.let { logs ->
        require(logs.size <= 500 && logs.map { stableKey(it.id) }.distinct().size == logs.size &&
            logs.all { stableKey(it.ownerId) == owner && stableKey(it.movieId) == target && it.version > 0 && it.deletedAt == null } &&
            logs.none { stableKey(it.id) in before })
    }
    if (event.sourceWatchedBefore != null && event.targetWatchedBefore != null && event.targetWatchedAfter != null) {
        require(event.targetWatchedAfter == (event.sourceWatchedBefore || event.targetWatchedBefore))
    }
}

@Serializable
data class AccountFilmMergeExpectedLog(val id: String, val version: Long)

@Serializable
data class AccountFilmMergeRequest(@SerialName("p_operation_id") val operationId: String,
    @SerialName("p_source_id") val sourceId: String, @SerialName("p_source_version") val sourceVersion: Long,
    @SerialName("p_target_id") val targetId: String, @SerialName("p_target_version") val targetVersion: Long,
    @SerialName("p_viewing_revision") val viewingRevision: Long, @SerialName("p_watchlist_revision") val watchlistRevision: Long,
    @SerialName("p_expected_logs") val expectedLogs: List<AccountFilmMergeExpectedLog>)

@Serializable
data class AccountFilmMergeReply(val status: String, val reason: String? = null,
    @SerialName("source_movie") val sourceMovie: WatchlistMovie? = null,
    @SerialName("target_movie") val targetMovie: WatchlistMovie? = null,
    @SerialName("viewing_revision") val viewingRevision: Long,
    @SerialName("watchlist_revision") val watchlistRevision: Long)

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
    val before: List<RemoteViewing> = emptyList(), @SerialName("pair_choice") val pairChoice: Boolean = false)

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
data class ViewingPairChoiceRequest(@SerialName("p_operation_id") val operationId: String,
    @SerialName("p_movie_id") val movieId: String, @SerialName("p_movie_version") val movieVersion: Long,
    @SerialName("p_source_id") val sourceId: String, @SerialName("p_source_version") val sourceVersion: Long,
    @SerialName("p_target_id") val targetId: String, @SerialName("p_target_version") val targetVersion: Long,
    @SerialName("p_choice") val choice: String)

@Serializable
data class ViewingPairChoiceReply(val status: String, val reason: String? = null, val revision: Long? = null,
    val change: ViewingChange? = null)
@Serializable
data class ViewingReply(val status: String, val movie: WatchlistMovie? = null, val log: RemoteViewing? = null, val revision: Long)
@Serializable
data class ViewingPage(val changes: List<ViewingChange>, @SerialName("next_revision") val nextRevision: Long,
    @SerialName("mutation_protocol") val mutationProtocol: Int = 0,
    @SerialName("complete_viewing") val completeViewing: Boolean = false,
    @SerialName("complete_selected_viewing") val completeSelectedViewing: Boolean = false,
    @SerialName("selected_rating") val selectedRating: Boolean = false,
    @SerialName("film_identity_upload") val filmIdentityUpload: Boolean = false,
    @SerialName("film_merge_preview") val filmMergePreview: Boolean = false,
    @SerialName("viewing_pair_choice") val viewingPairChoice: Boolean = false,
    @SerialName("account_film_merge") val accountFilmMerge: Boolean = false)

data class ViewingLookup(val movie: WatchlistMovie, val log: RemoteViewing)

@Serializable
data class FilmRestoreRequest(@SerialName("p_operation_id") val operationId: String,
    @SerialName("p_movie_id") val movieId: String, @SerialName("p_expected_version") val expectedVersion: Long)

@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
@Serializable
data class SelectedViewingRequest(@SerialName("p_operation_id") val operationId: String,
    @SerialName("p_movie_id") val movieId: String, @SerialName("p_expected_movie_version") val expectedMovieVersion: Long,
    @SerialName("p_title") val title: String, @SerialName("p_year") val year: Int?,
    @SerialName("p_log_id") val logId: String?, @SerialName("p_watched_date") val watchedDate: String?,
    @SerialName("p_logged_date") val loggedDate: String?, @SerialName("p_is_rewatch") val rewatch: Boolean,
    @SerialName("p_source_type") val source: String,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    @SerialName("p_details") val details: InitialViewingDetails? = null)

@Serializable
data class SelectedRatingRequest(
    @SerialName("p_operation_id") val operationId: String,
    @SerialName("p_movie_id") val movieId: String,
    @SerialName("p_expected_movie_version") val expectedMovieVersion: Long,
    @SerialName("p_title") val title: String,
    @SerialName("p_year") val year: Int?,
    @SerialName("p_log_id") val logId: String,
    @SerialName("p_logged_date") val loggedDate: String?,
    @SerialName("p_rated_date") val ratedDate: String?,
    @SerialName("p_rating") val rating: Double?,
    @SerialName("p_review") val review: String?,
    @SerialName("p_source_type") val source: String,
    @SerialName("p_created_at") val createdAt: String?
)

@Serializable
data class IdentityViewingEntry(
    @SerialName("log_id") val logId: String,
    @SerialName("watched_date") val watchedDate: String?,
    @SerialName("logged_date") val loggedDate: String?,
    @SerialName("rated_date") val ratedDate: String?,
    val rating: Double?, val review: String?,
    @SerialName("created_at") val createdAt: String?,
    @SerialName("is_rewatch") val rewatch: Boolean,
    @SerialName("source_type") val source: String
)

@Serializable
data class RelinkedViewingRequest(
    @SerialName("p_operation_id") val operationId: String,
    @SerialName("p_source_movie_id") val sourceMovieId: String,
    @SerialName("p_source_version") val sourceVersion: Long,
    @SerialName("p_target_movie_id") val targetMovieId: String,
    @SerialName("p_target_version") val targetVersion: Long,
    @SerialName("p_title") val title: String,
    @SerialName("p_year") val year: Int?,
    @SerialName("p_kind") val kind: String,
    @SerialName("p_entry") val entry: IdentityViewingEntry
)

@Serializable
data class SeparateFilmViewingRequest(
    @SerialName("p_operation_id") val operationId: String,
    @SerialName("p_source_movie_id") val sourceMovieId: String?,
    @SerialName("p_source_version") val sourceVersion: Long?,
    @SerialName("p_new_movie_id") val newMovieId: String,
    @SerialName("p_title") val title: String,
    @SerialName("p_year") val year: Int?,
    @SerialName("p_tmdb_id") val tmdbId: Long?,
    @SerialName("p_imdb_id") val imdbId: String?,
    @SerialName("p_letterboxd_uri") val letterboxdUri: String?,
    @SerialName("p_kind") val kind: String,
    @SerialName("p_entry") val entry: IdentityViewingEntry
)

@Serializable
data class IdentityViewingReply(val status: String,
    @SerialName("source_movie") val sourceMovie: WatchlistMovie? = null,
    @SerialName("target_movie") val targetMovie: WatchlistMovie? = null,
    val log: RemoteViewing? = null, val revision: Long)

@Serializable
data class AccountFilmRemoteSnapshot(val film: WatchlistMovie, val viewings: List<RemoteViewing>,
    val complete: Boolean, @SerialName("is_watched") val isWatched: Boolean)

@Serializable
data class AccountFilmSnapshotResponse(val films: List<AccountFilmRemoteSnapshot>,
    @SerialName("viewing_revision") val viewingRevision: Long,
    @SerialName("watchlist_revision") val watchlistRevision: Long)

@Serializable
private data class AccountFilmSnapshotRequest(@SerialName("p_first") val first: String, @SerialName("p_second") val second: String)

internal fun validateFilmSnapshots(response: AccountFilmSnapshotResponse, ownerId: String, first: String, second: String): AccountFilmSnapshotResponse {
    val owner = stableKey(ownerId)
    val requested = setOf(stableKey(first), stableKey(second))
    require(requested.size == 2 && response.viewingRevision >= 0 && response.watchlistRevision >= 0)
    require(response.films.size == 2 && response.films.map { stableKey(it.film.id) }.toSet() == requested)
    val allLogIds = response.films.flatMap { it.viewings }.map { stableKey(it.id) }
    require(allLogIds.distinct().size == allLogIds.size)
    response.films.forEach { snapshot ->
        require(stableKey(snapshot.film.ownerId) == owner && snapshot.film.version > 0 && snapshot.film.title.isNotBlank())
        require(snapshot.viewings.size <= 501 && snapshot.complete == (snapshot.viewings.size <= 500))
        require(snapshot.viewings.map { stableKey(it.id) }.distinct().size == snapshot.viewings.size)
        snapshot.viewings.forEach { log ->
            require(stableKey(log.ownerId) == owner && stableKey(log.movieId) == stableKey(snapshot.film.id) && log.version > 0)
        }
    }
    return response
}

interface ViewingRemote {
    suspend fun resolveViewingPair(request: ViewingPairChoiceRequest): ViewingPairChoiceReply = error("Shared viewing choices are unavailable")
    suspend fun mergeAccountFilms(request: AccountFilmMergeRequest): AccountFilmMergeReply = error("Film merge is unavailable")
    suspend fun filmMergeSnapshots(first: String, second: String): AccountFilmSnapshotResponse = error("Film merge snapshots are unavailable")
    suspend fun appendRelinked(request: RelinkedViewingRequest): IdentityViewingReply = error("Film relink upload is unavailable")
    suspend fun appendSeparate(request: SeparateFilmViewingRequest): IdentityViewingReply = error("Separate-film upload is unavailable")
    suspend fun append(addition: ViewingAddition): ViewingReply
    suspend fun pull(after: Long): ViewingPage
    suspend fun resolve(request: ViewingResolutionRequest): ViewingResolutionReply = error("Viewing resolution is unavailable")
    suspend fun mutate(request: ViewingMutationRequest): ViewingMutationReply = error("Viewing changes are unavailable")
    suspend fun resolveDeleted(request: DeletedViewingResolutionRequest): ViewingMutationReply = error("Deletion resolution is unavailable")
    suspend fun appendRating(addition: RatingOnlyAddition): ViewingReply = error("Rating sync is unavailable")
    suspend fun findViewing(id: String): ViewingLookup? = error("Viewing lookup is unavailable")
    suspend fun existingViewingIds(ids: List<String>): Set<String> = error("Viewing lookup is unavailable")
    suspend fun restoreFilm(request: FilmRestoreRequest): WatchlistReply = error("Film restoration is unavailable")
    suspend fun appendSelected(request: SelectedViewingRequest): ViewingReply = error("Selected-film upload is unavailable")
    suspend fun appendSelectedRating(request: SelectedRatingRequest): ViewingReply = error("Selected-film rating upload is unavailable")
    suspend fun findFilmCandidates(addition: ViewingAddition, linkedRemoteId: String?): List<WatchlistMovie> = error("Film lookup is unavailable")
}

class SupabaseViewingRemote(private val client: SupabaseClient, private val ownerId: String) : ViewingRemote {
    private val json = Json { encodeDefaults = true }
    private fun checkOwner() { if (client.auth.currentUserOrNull()?.id != ownerId) throw SyncSessionUnavailableException() }
    override suspend fun resolveViewingPair(request: ViewingPairChoiceRequest): ViewingPairChoiceReply {
        checkOwner()
        val reply = client.postgrest.rpc("resolve_viewing_pair", json.encodeToJsonElement(request).jsonObject).decodeAs<ViewingPairChoiceReply>()
        checkOwner()
        return reply
    }
    override suspend fun mergeAccountFilms(request: AccountFilmMergeRequest): AccountFilmMergeReply {
        checkOwner()
        val reply = client.postgrest.rpc("merge_account_films", json.encodeToJsonElement(request).jsonObject).decodeAs<AccountFilmMergeReply>()
        checkOwner()
        return reply
    }
    override suspend fun filmMergeSnapshots(first: String, second: String): AccountFilmSnapshotResponse {
        checkOwner()
        require(stableKey(first) != stableKey(second))
        val request = AccountFilmSnapshotRequest(first, second)
        val reply = client.postgrest.rpc("get_film_merge_snapshots", json.encodeToJsonElement(request).jsonObject).decodeAs<AccountFilmSnapshotResponse>()
        checkOwner()
        return validateFilmSnapshots(reply, ownerId, first, second)
    }
    override suspend fun appendRelinked(request: RelinkedViewingRequest): IdentityViewingReply {
        checkOwner()
        val reply = client.postgrest.rpc("append_to_relinked_film", json.encodeToJsonElement(request).jsonObject).decodeAs<IdentityViewingReply>()
        checkOwner()
        return reply
    }
    override suspend fun appendSeparate(request: SeparateFilmViewingRequest): IdentityViewingReply {
        checkOwner()
        val reply = client.postgrest.rpc("append_to_separate_film", json.encodeToJsonElement(request).jsonObject).decodeAs<IdentityViewingReply>()
        checkOwner()
        return reply
    }
    override suspend fun appendSelectedRating(request: SelectedRatingRequest): ViewingReply {
        checkOwner()
        val reply = client.postgrest.rpc("append_rating_to_selected_film", json.encodeToJsonElement(request).jsonObject).decodeAs<ViewingReply>()
        checkOwner()
        return reply
    }
    override suspend fun appendSelected(request: SelectedViewingRequest): ViewingReply {
        checkOwner()
        val operation = if (request.details == null) "append_viewing_to_selected_film" else "append_complete_viewing_to_selected_film"
        val reply = client.postgrest.rpc(operation, json.encodeToJsonElement(request).jsonObject).decodeAs<ViewingReply>()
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
    override suspend fun existingViewingIds(ids: List<String>): Set<String> {
        require(ids.size in 1..50)
        val requested = ids.map(::stableKey).toSet()
        val uuids = requested.map { id ->
            "${id.substring(0, 8)}-${id.substring(8, 12)}-${id.substring(12, 16)}-${id.substring(16, 20)}-${id.substring(20)}"
        }
        checkOwner()
        val response = client.postgrest.from("movie_logs").select(Columns.list("id", "owner_id")) {
            count(Count.EXACT)
            limit(50)
            filter { eq("owner_id", ownerId); isIn("id", uuids) }
        }
        checkOwner()
        val rows = response.decodeList<ViewingIdentity>()
        val found = rows.map { row ->
            require(stableKey(row.ownerId) == stableKey(ownerId))
            stableKey(row.id)
        }.toSet()
        check(response.countOrNull() == rows.size.toLong() && found.size == rows.size && requested.containsAll(found)) {
            "The account did not return a complete viewing lookup."
        }
        return found
    }

    @Serializable
    private data class ViewingIdentity(val id: String, @SerialName("owner_id") val ownerId: String)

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
        val operation = if (addition.details == null) "append_viewing" else "append_complete_viewing"
        val reply = client.postgrest.rpc(operation, json.encodeToJsonElement(addition).jsonObject).decodeAs<ViewingReply>()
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
