package com.martonegyed.data.local.account

import com.martonegyed.data.database.CineGraphDatabase
import com.martonegyed.data.database.MovieEntity
import com.martonegyed.data.remote.account.AccountFilmMergeEvent
import com.martonegyed.data.remote.account.RemoteViewing
import com.martonegyed.data.remote.account.FilmIdentityAssessment
import com.martonegyed.data.remote.account.stableKey
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class MergeCreditSnapshot(
    val id: Long,
    val name: String,
    val job: String,
    val character: String?,
    val profilePath: String?
)

@Serializable
data class MergeFilmSnapshot(
    val stableId: String, val fields: Map<String, String?>, val credits: List<MergeCreditSnapshot>,
    val viewings: List<RemoteViewing>, val pending: List<Map<String, String?>>,
    val watchlist: MergeWatchlistSnapshot? = null
)

@Serializable
data class MergeWatchlistSnapshot(val sequence: Long, val inWatchlist: Boolean, val addedDate: String?)

@Serializable
data class MergeLocalSnapshot(val eventPayload: String, val source: MergeFilmSnapshot, val target: MergeFilmSnapshot)

data class MergeMetadataDifference(val label: String, val source: String, val target: String)
data class LocalFilmMergeReview(
    val operationId: String,
    val title: String,
    val snapshot: MergeLocalSnapshot,
    val differences: List<MergeMetadataDifference>,
    val creditsDiffer: Boolean,
    val viewingConflicts: List<FilmViewingReview>,
    val choiceCurrent: Boolean,
    val watchlistConflict: Boolean = false,
    val canChooseSharedViewing: Boolean = false
)

class AccountFilmMergeReviewStore(private val db: CineGraphDatabase) {
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

    private fun snapshot(movie: MovieEntity, owner: String, remoteMovie: String): MergeFilmSnapshot {
        val fields = linkedMapOf(
            "Name" to movie.name,
            "Year" to movie.year.toString(),
            "TMDB ID" to movie.tmdbId,
            "IMDb ID" to movie.imdbId,
            "Letterboxd URL" to movie.letterboxdUri,
            "Cached" to movie.isCached.toString(),
            "Poster" to movie.posterPath,
            "Backdrop" to movie.backdropPath,
            "Overview" to movie.overview,
            "Runtime" to movie.runtimeMinutes?.toString(),
            "Tagline" to movie.tagline,
            "Original title" to movie.originalTitle,
            "Original language" to movie.originalLanguage,
            "Budget" to movie.budget?.toString(),
            "Revenue" to movie.revenue?.toString(),
            "Genres" to movie.genres,
            "Hungarian title" to movie.hungarianTitle,
            "Popularity" to movie.tmdbPopularity?.toString(),
            "TMDB rating" to movie.tmdbVoteAverage?.toString(),
            "Vote count" to movie.tmdbVoteCount?.toString(),
            "Collection" to movie.collectionName,
            "Trailer" to movie.trailerKey,
            "Certification" to movie.mpaaRating,
            "Studios" to movie.studios,
            "Countries" to movie.productionCountries,
            "Languages" to movie.spokenLanguages,
            "Similar films" to movie.similarMovies,
            "TMDB reviews" to movie.tmdbReviews
        )
        val credits = db.movieEntityQueries.getPersonsForMovie(movie.id).executeAsList().sortedBy { it.id }
            .map { MergeCreditSnapshot(it.id, it.name, it.job, it.character, it.profilePath) }
        val viewings = db.movieEntityQueries.getLogsForMovie(movie.id).executeAsList().map {
            RemoteViewing(
                it.stableId, owner, remoteMovie, it.watchedDate, it.loggedDate, it.isRewatch == 1L, it.sourceType,
                rating = it.rating, review = it.review, ratedDate = it.ratedDate, createdAt = it.createdAt
            )
        }.sortedBy { stableKey(it.id) }
        val pending = db.viewingMutationQueries.dirty().executeAsList().filter { it.movieStableId == movie.stableId }
            .sortedBy { it.logStableId }.map {
                linkedMapOf(
                    "id" to it.logStableId,
                    "sequence" to it.sequence.toString(),
                    "deleted" to it.deleted.toString(),
                    "watched" to it.watchedDate,
                    "logged" to it.loggedDate,
                    "rated" to it.ratedDate,
                    "rating" to it.rating?.toString(),
                    "review" to it.review,
                    "created" to it.createdAt,
                    "rewatch" to it.isRewatch.toString(),
                    "source" to it.sourceType
                )
            }
        val watchlist = db.watchlistDownloadQueries.dirty(movie.stableId).executeAsOneOrNull()?.let {
            MergeWatchlistSnapshot(it.sequence, it.inWatchlist == 1L, it.addedDate)
        }
        return MergeFilmSnapshot(movie.stableId, fields, credits, viewings, pending, watchlist)
    }

    fun review(operationId: String): LocalFilmMergeReview? {
        val key = stableKey(operationId)
        val row = db.accountFilmMergeInboxQueries.get(key).executeAsOneOrNull() ?: return null
        if (row.applied != 0L) return null
        val event = json.decodeFromString<AccountFilmMergeEvent>(row.payload)
        val identities = db.watchlistDownloadQueries
        val sourceId = identities.localIdentity(stableKey(event.sourceBefore.id)).executeAsOneOrNull() ?: return null
        val targetId = identities.localIdentity(stableKey(event.targetBefore.id)).executeAsOneOrNull() ?: return null
        if (sourceId == targetId) return null
        val source = identities.localMovie(sourceId).executeAsOneOrNull() ?: return null
        val target = identities.localMovie(targetId).executeAsOneOrNull() ?: return null
        val owner = event.sourceBefore.ownerId
        val snapshot = MergeLocalSnapshot(
            row.payload,
            snapshot(source, owner, event.sourceBefore.id),
            snapshot(target, owner, event.targetBefore.id)
        )
        val differences = snapshot.source.fields.mapNotNull { (label, value) ->
            val other = snapshot.target.fields[label]
            if (label in setOf(
                    "TMDB ID",
                    "IMDb ID",
                    "Letterboxd URL",
                    "Cached"
                ) || value == null || other == null || value == other
            ) null
            else MergeMetadataDifference(label, value, other)
        }

        fun creditContent(value: MergeFilmSnapshot) =
            value.credits.map { listOf(it.name, it.job, it.character, it.profilePath) }

        val creditsDiffer =
            snapshot.source.credits.isNotEmpty() && snapshot.target.credits.isNotEmpty() && creditContent(snapshot.source) != creditContent(
                snapshot.target
            )
        val viewingConflicts = AccountFilmMergePreviewer.preview(
            AccountFilmSnapshot(event.targetBefore, snapshot.target.viewings, true, event.targetWatchedBefore, false),
            AccountFilmSnapshot(event.sourceBefore, snapshot.source.viewings, true, event.sourceWatchedBefore, false),
            FilmIdentityAssessment.SAME_FILM
        ).reviews
        val sourceWatch = snapshot.source.watchlist
        val targetWatch = snapshot.target.watchlist
        val watchlistConflict = sourceWatch != null && targetWatch != null &&
                (sourceWatch.inWatchlist != targetWatch.inWatchlist ||
                        sourceWatch.inWatchlist && sourceWatch.addedDate != targetWatch.addedDate)
        if (differences.isEmpty() && !creditsDiffer && viewingConflicts.isEmpty() && !watchlistConflict) return null
        val pair = viewingConflicts.singleOrNull()
        val targetViewingId = pair?.candidateIds?.singleOrNull()
        val canChooseSharedViewing = pair != null && targetViewingId != null &&
                event.viewingsBefore.any { stableKey(it.id) == pair.sourceId } &&
                event.targetViewingsBefore.orEmpty().any { stableKey(it.id) == targetViewingId }
        val decision = db.accountFilmMergeDecisionQueries.get(key).executeAsOneOrNull()
        return LocalFilmMergeReview(
            key, target.name, snapshot, differences, creditsDiffer, viewingConflicts,
            decision != null && runCatching { json.decodeFromString<MergeLocalSnapshot>(decision.snapshot) == snapshot }.getOrDefault(
                false
            ),
            watchlistConflict, canChooseSharedViewing
        )
    }

    fun reviews(): List<LocalFilmMergeReview> =
        db.accountFilmMergeInboxQueries.held().executeAsList().mapNotNull { review(it.operationId) }

    fun save(
        shown: LocalFilmMergeReview,
        metadataChoice: String,
        creditsChoice: String,
        viewingChoice: String,
        watchlistChoice: String? = null
    ) = db.transaction {
        require(metadataChoice in setOf("source", "target") && creditsChoice in setOf("source", "target"))
        require(viewingChoice in setOf("none", "keep_both", "source", "target", "combine", "both"))
        require(shown.viewingConflicts.isEmpty() || viewingChoice != "none")
        require(if (shown.watchlistConflict) watchlistChoice in setOf("source", "target") else watchlistChoice == null)
        val current = requireNotNull(review(shown.operationId))
        require(current.snapshot == shown.snapshot) { "The films changed; compare them again." }
        val queue = db.viewingPairChoiceQueries
        require(
            queue.get(shown.operationId).executeAsOneOrNull()?.attempted != 1L
        ) { "This viewing choice is already being synced." }
        if (viewingChoice in setOf("source", "target", "combine", "both")) {
            require(current.canChooseSharedViewing) { "Both viewings need to be synced before making a shared choice." }
            val conflict = shown.viewingConflicts.singleOrNull() ?: error("Choose one pair of viewings at a time.")
            val targetId = conflict.candidateIds.singleOrNull() ?: error("Choose one matching viewing at a time.")
            val source = shown.snapshot.source.viewings.single { stableKey(it.id) == conflict.sourceId }
            val target = shown.snapshot.target.viewings.single { stableKey(it.id) == targetId }
            queue.save(
                shown.operationId,
                conflict.sourceId,
                targetId,
                viewingChoice,
                json.encodeToString(source),
                json.encodeToString(target)
            )
        } else queue.remove(shown.operationId)
        db.accountFilmMergeDecisionQueries.save(
            shown.operationId,
            json.encodeToString(shown.snapshot),
            metadataChoice,
            creditsChoice,
            viewingChoice,
            watchlistChoice
        )
    }

    fun choice(operationId: String): Triple<String, String, String>? {
        val row = db.accountFilmMergeDecisionQueries.get(stableKey(operationId)).executeAsOneOrNull() ?: return null
        val current = review(operationId) ?: return null
        if (json.decodeFromString<MergeLocalSnapshot>(row.snapshot) != current.snapshot) return null
        if (row.metadataChoice !in setOf("source", "target") || row.creditsChoice !in setOf("source", "target") ||
            row.viewingChoice !in setOf(
                "none",
                "keep_both",
                "source",
                "target",
                "combine",
                "both"
            ) || current.viewingConflicts.isNotEmpty() && row.viewingChoice == "none"
        ) return null
        return Triple(row.metadataChoice, row.creditsChoice, row.viewingChoice)
    }
}
