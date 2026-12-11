package com.martonegyed.domain.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

internal enum class ListAudience(val wire: String, val label: String) {
    PRIVATE("private", "Only me"),
    FRIENDS("friends", "Friends"),
    PUBLIC("public", "Everybody");

    companion object {
        fun fromWire(value: String?) = entries.firstOrNull { it.wire == value } ?: PRIVATE
    }
}

@Serializable
internal data class SharedListFilm(
    val title: String,
    val year: Long,
    @SerialName("tmdb_id") val tmdbId: Long? = null,
    @SerialName("poster_path") val posterPath: String? = null,
    val note: String = ""
)

@Serializable
internal data class SharedListSummary(val id: String, val name: String, val ranked: Boolean)

@Serializable
internal data class SharedListSnapshot(
    val name: String,
    val description: String,
    val ranked: Boolean,
    val films: List<SharedListFilm>
)

internal data class PendingListPublication(
    val id: String,
    val revision: Long,
    val audience: ListAudience,
    val snapshot: SharedListSnapshot?
)
