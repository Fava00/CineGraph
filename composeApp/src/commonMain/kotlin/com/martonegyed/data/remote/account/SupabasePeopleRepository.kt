package com.martonegyed.data.remote.account

import com.martonegyed.domain.model.LibraryOwner
import com.martonegyed.domain.repository.FriendCollection
import com.martonegyed.domain.repository.FriendMovie
import com.martonegyed.domain.repository.FriendMovieActivity
import com.martonegyed.domain.repository.Friendship
import com.martonegyed.domain.repository.FriendshipAction
import com.martonegyed.domain.repository.FriendshipChange
import com.martonegyed.domain.repository.FriendshipState
import com.martonegyed.domain.repository.PeopleConnection
import com.martonegyed.domain.repository.PeopleProfile
import com.martonegyed.domain.repository.PeopleRepository
import com.martonegyed.domain.repository.PersonSummary
import com.martonegyed.domain.repository.PublicProfileStats
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.exception.PostgrestRestException
import io.github.jan.supabase.postgrest.postgrest
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal class SupabasePeopleRepository(private val services: AccountServices, private val owner: LibraryOwner) : PeopleRepository {
    private fun checkSession() {
        if (owner !is LibraryOwner.Account || !services.isConfigured || services.client.auth.currentUserOrNull()?.id != owner.userId) {
            throw SyncSessionUnavailableException()
        }
    }

    override suspend fun search(prefix: String): List<PersonSummary> {
        checkSession()
        val matches = services.client.postgrest.rpc("search_people", buildJsonObject { put("p_prefix", prefix) })
            .decodeList<PersonPayload>()
        checkSession()
        return matches.map { it.summary() }
    }

    override suspend fun profile(ownerId: String): PeopleProfile? {
        checkSession()
        val profile = services.client.postgrest.rpc("get_people_profile", buildJsonObject { put("p_owner_id", ownerId) })
            .decodeAs<PersonPayload?>()
        checkSession()
        require(profile == null || profile.ownerId == ownerId)
        return profile?.let {
            PeopleProfile(it.summary(), it.stats?.let { stats ->
                PublicProfileStats(stats.filmsWatched, stats.averageRating, stats.knownWatchMinutes, stats.viewingsWithoutRuntime)
            }, it.relationship?.friendship())
        }
    }

    override suspend fun connections(): List<PeopleConnection> {
        checkSession()
        val rows = services.client.postgrest.rpc("list_people_connections").decodeList<PersonPayload>()
        checkSession()
        return rows.map { PeopleConnection(it.summary(), requireNotNull(it.relationship).friendship()) }
    }

    override suspend fun connection(ownerId: String): Friendship? {
        checkSession()
        val result = services.client.postgrest.rpc("get_people_connection", buildJsonObject { put("p_owner_id", ownerId) })
            .decodeAs<RelationshipPayload?>()
        checkSession()
        return result?.friendship()
    }

    override suspend fun changeConnection(ownerId: String, action: FriendshipAction, revision: String?): FriendshipChange? {
        checkSession()
        val result = services.client.postgrest.rpc("change_people_connection", buildJsonObject {
            put("p_owner_id", ownerId)
            put("p_action", action.name.lowercase())
            put("p_expected_revision", revision)
        }).decodeAs<RelationshipPayload?>()
        checkSession()
        return result?.let { FriendshipChange(it.friendship(), it.applied) }
    }

    override suspend fun friendLibrary(ownerId: String, collection: FriendCollection, after: String?): List<FriendMovie> {
        checkSession()
        val parameters = buildJsonObject {
            put("p_owner_id", ownerId)
            put("p_collection", collection.name.lowercase())
            if (after != null) put("p_after", after)
        }
        val rows = try {
            services.client.postgrest.rpc("get_friend_library_cards", parameters).decodeList<FriendMoviePayload>()
        } catch (error: PostgrestRestException) {
            if (error.code != "PGRST202") throw error
            checkSession()
            services.client.postgrest.rpc("get_friend_library", parameters).decodeList<FriendMoviePayload>()
        }
        checkSession()
        return rows.map {
            FriendMovie(it.movieId, it.title, it.year, it.rating,
                it.tmdbId?.takeIf { id -> id in 1..Int.MAX_VALUE.toLong() }?.toInt(),
                it.imdbId, it.posterPath, it.runtimeMinutes)
        }
    }

    override suspend fun friendMovieActivity(tmdbId: Int): List<FriendMovieActivity> {
        require(tmdbId > 0)
        checkSession()
        val rows = services.client.postgrest.rpc("get_friend_movie_activity", buildJsonObject { put("p_tmdb_id", tmdbId) })
            .decodeList<FriendMovieActivityPayload>()
        checkSession()
        return rows.map {
            FriendMovieActivity(PersonSummary(it.ownerId, it.username, it.avatarId), it.watched, it.inWatchlist, it.rating)
        }
    }
}

@Serializable
private data class PersonPayload(
    @SerialName("owner_id") val ownerId: String,
    val username: String,
    @SerialName("avatar_id") val avatarId: String,
    val stats: StatsPayload? = null,
    val relationship: RelationshipPayload? = null
) {
    fun summary() = PersonSummary(ownerId, username, avatarId)
}

@Serializable
private data class RelationshipPayload(val state: String, val revision: String? = null, val applied: Boolean = false) {
    fun friendship() = Friendship(FriendshipState.valueOf(state.uppercase()), revision)
}

@Serializable
private data class FriendMoviePayload(
    @SerialName("movie_id") val movieId: String,
    val title: String,
    val year: Int? = null,
    val rating: Double? = null,
    @SerialName("tmdb_id") val tmdbId: Long? = null,
    @SerialName("imdb_id") val imdbId: String? = null,
    @SerialName("poster_path") val posterPath: String? = null,
    @SerialName("runtime_minutes") val runtimeMinutes: Int? = null
)

@Serializable
private data class FriendMovieActivityPayload(
    @SerialName("owner_id") val ownerId: String,
    val username: String,
    @SerialName("avatar_id") val avatarId: String,
    val watched: Boolean,
    @SerialName("in_watchlist") val inWatchlist: Boolean,
    val rating: Double? = null
)

@Serializable
private data class StatsPayload(
    @SerialName("films_watched") val filmsWatched: Long,
    @SerialName("average_rating") val averageRating: Double? = null,
    @SerialName("known_watch_minutes") val knownWatchMinutes: Long? = null,
    @SerialName("viewings_without_runtime") val viewingsWithoutRuntime: Long
)
