package com.martonegyed.domain.repository

internal data class PersonSummary(val ownerId: String, val username: String, val avatarId: String)

internal data class PublicProfileStats(
    val filmsWatched: Long,
    val averageRating: Double?,
    val knownWatchMinutes: Long?,
    val viewingsWithoutRuntime: Long
)

internal enum class FriendshipState { NONE, INCOMING, SENT, FRIENDS, BLOCKED }
internal enum class FriendshipAction { SEND, ACCEPT, DECLINE, CANCEL, REMOVE, BLOCK, UNBLOCK }
internal data class Friendship(val state: FriendshipState, val revision: String? = null)
internal data class PeopleConnection(val person: PersonSummary, val friendship: Friendship)
internal data class FriendshipChange(val friendship: Friendship, val applied: Boolean)

internal enum class FriendCollection(val label: String) {
    WATCHED("Watched"), RATINGS("Ratings"), WATCHLIST("Watchlist")
}

internal data class FriendMovie(
    val movieId: String,
    val title: String,
    val year: Int?,
    val rating: Double?,
    val tmdbId: Int? = null,
    val imdbId: String? = null,
    val posterPath: String? = null,
    val runtimeMinutes: Int? = null
)

internal data class PeopleProfile(val person: PersonSummary, val stats: PublicProfileStats?, val friendship: Friendship? = null)

internal data class FriendMovieActivity(
    val person: PersonSummary,
    val watched: Boolean,
    val inWatchlist: Boolean,
    val rating: Double?
)

internal interface PeopleRepository {
    suspend fun search(prefix: String): List<PersonSummary>
    suspend fun profile(ownerId: String): PeopleProfile?
    suspend fun connection(ownerId: String): Friendship?
    suspend fun connections(): List<PeopleConnection>
    suspend fun changeConnection(ownerId: String, action: FriendshipAction, revision: String?): FriendshipChange?
    suspend fun friendLibrary(ownerId: String, collection: FriendCollection, after: String? = null): List<FriendMovie>
    suspend fun friendMovieActivity(tmdbId: Int): List<FriendMovieActivity>
}
