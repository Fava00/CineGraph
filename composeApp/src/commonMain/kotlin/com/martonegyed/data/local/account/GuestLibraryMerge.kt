package com.martonegyed.data.local.account

import com.martonegyed.data.database.CineGraphDatabase
import com.martonegyed.data.database.MovieLogEntity
import com.martonegyed.data.local.transfer.reconcileImportedLogs
import kotlinx.serialization.json.Json

sealed class GuestReviewConflict(message: String) : Exception(message) {
    abstract val key: String
    abstract val film: String
    var guestRevision: Long = -1
    var accountRevision: Long = -1
}

class GuestMergeConflict(
    override val key: String, override val film: String, val account: MovieLogEntity,
    val guest: MovieLogEntity
) : GuestReviewConflict("Choose which version of this log to keep.")

data class GuestFilmCandidate(
    val stableId: String,
    val title: String,
    val year: Long?,
    val tmdbId: String?,
    val imdbId: String?
)

data class GuestReviewDecision(val useGuest: Boolean, val context: String, val targetStableId: String? = null)
class GuestIdentityConflict(
    override val key: String, override val film: String, val detail: String,
    val candidates: List<GuestFilmCandidate> = emptyList(), val canCopyLog: Boolean = false,
    val canCreateSeparateFilm: Boolean = false
) : GuestReviewConflict("Movie identifiers disagree.") {
    var problem: String? = null
}

class GuestRemovalConflict(override val key: String, override val film: String, val detail: String) :
    GuestReviewConflict("Review guest data before restoring it.")

private class GuestPreviewComplete : Exception()

private fun fingerprint(vararg values: Any?): String = Json.encodeToString(values.map { it?.toString() })
private fun logFingerprint(log: MovieLogEntity): String = fingerprint(
    log.watchedDate, log.loggedDate, log.ratedDate,
    log.rating, log.review, log.isRewatch, log.sourceType, log.createdAt
)

fun guestReviewContext(item: GuestReviewConflict): String = when (item) {
    is GuestMergeConflict -> fingerprint(
        item.key, item.film, item.account.stableId, item.account.movieId,
        logFingerprint(item.account), item.guest.stableId, item.guest.movieId, logFingerprint(item.guest)
    )

    is GuestRemovalConflict -> fingerprint(item.key, item.film, item.detail)
    is GuestIdentityConflict -> fingerprint(
        item.key,
        item.film,
        item.detail,
        item.candidates.joinToString { it.stableId },
        item.canCopyLog,
        item.canCreateSeparateFilm
    )
}

class GuestLibraryMerge(private val source: CineGraphDatabase, private val target: CineGraphDatabase) {
    private fun observeGuest(): Map<String, String> {
        val snapshot = mutableMapOf<String, String>()
        val movieIds = mutableMapOf<Long, String>()
        var after = 0L
        while (true) {
            val batch = source.movieEntityQueries.selectBackupMovies(after).executeAsList()
            if (batch.isEmpty()) break
            batch.forEach { movie ->
                movieIds[movie.id] = movie.stableId
                snapshot["identity:${movie.stableId}"] = fingerprint(movie.tmdbId, movie.imdbId, movie.letterboxdUri)
                snapshot["watched:${movie.stableId}"] = movie.isWatched.toString()
                snapshot["watchlist:${movie.stableId}"] = movie.inWatchlist.toString()
                source.movieEntityQueries.getLogsForMovie(movie.id).executeAsList().forEach { log ->
                    snapshot["log:${log.stableId}"] = logFingerprint(log)
                    snapshot["logMovie:${log.stableId}"] = movie.stableId
                }
            }
            after = batch.last().id
        }
        val lists = source.movieEntityQueries.selectAllCustomLists().executeAsList()
        val listIds = lists.associate { it.id to it.stableId }
        lists.forEach { snapshot["list:${it.stableId}"] = fingerprint(it.name) }
        source.movieEntityQueries.selectAllListEntries().executeAsList().forEach {
            snapshot["entry:${listIds.getValue(it.listId)}:${movieIds.getValue(it.movieId)}"] = "1"
        }
        source.movieEntityQueries.selectAllIgnoredMovies().executeAsList()
            .forEach { snapshot["ignored:${it.tmdbId}"] = "1" }
        return snapshot
    }

    fun keepSeparate() {
        source.transaction {
            target.transaction {
                val setup = target.accountSetupQueries
                val previous = setup.readGuestChoice().executeAsOneOrNull()
                if ((previous == null || previous == "empty") && setup.guestMergeBaseline().executeAsList().isEmpty()) {
                    setup.saveGuestMergeBaseline("version", "1")
                }
                val observed = observeGuest()
                setup.clearGuestMergeObservation()
                observed.forEach { (key, value) -> setup.saveGuestMergeBaseline("observed:$key", value) }
                setup.saveGuestMergeBaseline("observedVersion", "1")
                setup.clearGuestMergeDecisions()
                setup.saveGuestChoice("separate")
            }
        }
    }

    fun hasNewGuestWork(): Boolean = source.transactionWithResult {
        target.transactionWithResult {
            val baseline = target.accountSetupQueries.guestMergeBaseline().executeAsList()
                .associate { it.entryKey to it.fingerprint }
            val observed = baseline.containsKey("observedVersion")
            if (!observed && !baseline.containsKey("version")) return@transactionWithResult source.accountSetupQueries.guestContentCount()
                .executeAsOne() > 0
            fun previous(key: String) = baseline[if (observed) "observed:$key" else key]
            val lists = source.movieEntityQueries.selectAllCustomLists().executeAsList()
            val listIds = lists.associate { it.id to it.stableId }
            if (lists.any { previous("list:${it.stableId}") != fingerprint(it.name) }) return@transactionWithResult true
            val entries = source.movieEntityQueries.selectAllListEntries().executeAsList()
            val moviesInLists = entries.map { it.movieId }.toSet()
            val movieIds = mutableMapOf<Long, String>()
            var after = 0L
            while (true) {
                val batch = source.movieEntityQueries.selectBackupMovies(after).executeAsList()
                if (batch.isEmpty()) break
                for (movie in batch) {
                    movieIds[movie.id] = movie.stableId
                    val logs = source.movieEntityQueries.getLogsForMovie(movie.id).executeAsList()
                    if (movie.isWatched == 1L && previous("watched:${movie.stableId}") != "1") return@transactionWithResult true
                    if (movie.inWatchlist == 1L && previous("watchlist:${movie.stableId}") != "1") return@transactionWithResult true
                    if (logs.any { previous("log:${it.stableId}") != logFingerprint(it) || previous("logMovie:${it.stableId}") != movie.stableId }) return@transactionWithResult true
                    if (observed && (movie.libraryStableId != null || logs.isNotEmpty() || movie.id in moviesInLists) &&
                        previous("identity:${movie.stableId}") != fingerprint(
                            movie.tmdbId,
                            movie.imdbId,
                            movie.letterboxdUri
                        )
                    ) return@transactionWithResult true
                }
                after = batch.last().id
            }
            if (entries.any { previous("entry:${listIds.getValue(it.listId)}:${movieIds.getValue(it.movieId)}") != "1" }) return@transactionWithResult true
            source.movieEntityQueries.selectAllIgnoredMovies().executeAsList()
                .any { previous("ignored:${it.tmdbId}") != "1" }
        }
    }

    fun saveDecision(item: GuestReviewConflict, useGuest: Boolean): Boolean =
        saveDecisions(
            mapOf(item.key to GuestReviewDecision(useGuest, guestReviewContext(item))),
            item.guestRevision,
            item.accountRevision
        )

    fun saveDecisions(choices: Map<String, GuestReviewDecision>, guestRevision: Long, accountRevision: Long): Boolean =
        source.transactionWithResult {
            target.transactionWithResult {
                val guestNow = source.accountSetupQueries.guestMergeRevision().executeAsOne()
                val accountNow = target.accountSetupQueries.guestMergeRevision().executeAsOne()
                if (guestNow != guestRevision || accountNow != accountRevision) false
                else {
                    choices.forEach { (key, decision) ->
                        target.accountSetupQueries.saveGuestMergeDecision(
                            key,
                            if (decision.useGuest) 1 else 0,
                            decision.context,
                            decision.targetStableId,
                            guestNow,
                            accountNow
                        )
                    }
                    true
                }
            }
        }

    fun preview(allowRepeat: Boolean = false): List<GuestReviewConflict> {
        val items = mutableListOf<GuestReviewConflict>()
        try {
            merge(allowRepeat = allowRepeat, previewItems = items)
        } catch (_: GuestPreviewComplete) {
        }
        return items
    }

    fun merge(
        resolutions: Map<String, Boolean> = emptyMap(), allowRepeat: Boolean = false,
        previewItems: MutableList<GuestReviewConflict>? = null
    ) {
        if (!allowRepeat && target.accountSetupQueries.readGuestChoice().executeAsOneOrNull() != null) return
        var guestRevision = -1L
        var accountRevision = -1L
        try {
            source.transaction {
                target.transaction merge@{
                    if (!allowRepeat && target.accountSetupQueries.readGuestChoice()
                            .executeAsOneOrNull() != null
                    ) return@merge
                    val q = target.movieEntityQueries
                    val setup = target.accountSetupQueries
                    guestRevision = source.accountSetupQueries.guestMergeRevision().executeAsOne()
                    accountRevision = setup.guestMergeRevision().executeAsOne()
                    val saved = setup.validGuestMergeDecisions(guestRevision, accountRevision).executeAsList()
                        .associateBy { it.entryKey }
                    val previousChoice = setup.readGuestChoice().executeAsOneOrNull()
                    val baseline =
                        setup.guestMergeBaseline().executeAsList().associate { it.entryKey to it.fingerprint }
                    val hasBaseline = baseline.containsKey("version")
                    val legacy = previousChoice != null && previousChoice != "empty" && !hasBaseline
                    val snapshot = mutableMapOf("version" to "1")
                    val sourceMovies = mutableMapOf<Long, String>()
                    val sourceMovieNames = mutableMapOf<Long, String>()
                    var snapshotAfter = 0L
                    while (true) {
                        val batch = source.movieEntityQueries.selectBackupMovies(snapshotAfter).executeAsList()
                        if (batch.isEmpty()) break
                        batch.forEach { movie ->
                            sourceMovies[movie.id] = movie.stableId
                            sourceMovieNames[movie.id] = movie.name
                            snapshot["identity:${movie.stableId}"] =
                                fingerprint(movie.tmdbId, movie.imdbId, movie.letterboxdUri)
                            snapshot["movie:${movie.stableId}"] =
                                fingerprint(movie.libraryStableId, movie.isWatched, movie.inWatchlist, movie.addedDate)
                            snapshot["watched:${movie.stableId}"] = movie.isWatched.toString()
                            snapshot["watchlist:${movie.stableId}"] = movie.inWatchlist.toString()
                            source.movieEntityQueries.getLogsForMovie(movie.id).executeAsList().forEach { log ->
                                snapshot["log:${log.stableId}"] = logFingerprint(log)
                                snapshot["logMovie:${log.stableId}"] = movie.stableId
                            }
                        }
                        snapshotAfter = batch.last().id
                    }
                    val sourceLists = source.movieEntityQueries.selectAllCustomLists().executeAsList()
                    val sourceListIds = sourceLists.associate { it.id to it.stableId }
                    sourceLists.forEach { snapshot["list:${it.stableId}"] = fingerprint(it.name) }
                    val sourceEntries = source.movieEntityQueries.selectAllListEntries().executeAsList()
                    fun entryKey(list: Long, movie: Long) =
                        "entry:${sourceListIds.getValue(list)}:${sourceMovies.getValue(movie)}"
                    sourceEntries.forEach { snapshot[entryKey(it.listId, it.movieId)] = "1" }
                    val changedEntryMovies = sourceEntries.filter {
                        val key = entryKey(it.listId, it.movieId)
                        baseline[key] != "1" || (baseline.containsKey("observedVersion") && baseline["observed:$key"] == null)
                    }.map { it.movieId }.toSet()
                    source.movieEntityQueries.selectAllIgnoredMovies().executeAsList()
                        .forEach { snapshot["ignored:${it.tmdbId}"] = "1" }
                    val observedSnapshot = snapshot.toMap()
                    fun changed(key: String) = !hasBaseline || baseline[key] != snapshot[key] ||
                            (baseline.containsKey("observedVersion") && (key.startsWith("entry:") || key.startsWith("ignored:")) &&
                                    baseline["observed:$key"] == null && snapshot[key] != null)

                    fun preserveBaseline(key: String) {
                        val old = baseline[key]
                        if (old == null) snapshot.remove(key) else snapshot[key] = old
                    }

                    fun review(conflict: GuestReviewConflict): Boolean {
                        conflict.guestRevision = guestRevision
                        conflict.accountRevision = accountRevision
                        if (previewItems == null) throw conflict
                        previewItems.add(conflict)
                        return false
                    }

                    fun decision(conflict: GuestReviewConflict): GuestReviewDecision? =
                        resolutions[conflict.key]?.let { GuestReviewDecision(it, guestReviewContext(conflict)) }
                            ?: saved[conflict.key]?.takeIf { it.context == guestReviewContext(conflict) }
                                ?.let { GuestReviewDecision(it.useGuest == 1L, it.context, it.targetStableId) }

                    fun approve(key: String, film: String, detail: String): Boolean {
                        val conflict = GuestRemovalConflict(key, film, detail)
                        val choice = decision(conflict) ?: return review(conflict)
                        return choice.useGuest
                    }

                    fun excludeIdentity(key: String, film: String, detail: String): Boolean {
                        val conflict = GuestIdentityConflict(key, film, detail)
                        return decision(conflict)?.useGuest == false || !review(conflict)
                    }

                    val movieIds = mutableMapOf<Long, Long>()
                    val newMovies = mutableSetOf<Long>()
                    var nextMovie = setup.nextMovieId().executeAsOne()
                    var nextLog = setup.nextLogId().executeAsOne()
                    var nextList = setup.nextListId().executeAsOne()
                    var after = 0L
                    while (true) {
                        val batch = source.movieEntityQueries.selectBackupMovies(after).executeAsList()
                        if (batch.isEmpty()) break
                        for (movie in batch) {
                            val movieKey = "movie:${movie.stableId}"
                            val legacyMovieKey = "legacyReview:movie:${movie.stableId}"
                            val legacyMovie = legacy || baseline.containsKey(legacyMovieKey)
                            val sourceLogs = source.movieEntityQueries.getLogsForMovie(movie.id).executeAsList()
                            val changedLogs =
                                sourceLogs.filter { changed("log:${it.stableId}") || changed("logMovie:${it.stableId}") }
                            val movieChanged = changed(movieKey)
                            val identityChanged =
                                baseline.containsKey("observedVersion") && baseline["observed:identity:${movie.stableId}"] != snapshot["identity:${movie.stableId}"]
                            val watchedKey = "watched:${movie.stableId}"
                            val watchlistKey = "watchlist:${movie.stableId}"
                            val watchedChanged =
                                changed(watchedKey) || (baseline["observed:$watchedKey"] == "0" && movie.isWatched == 1L)
                            val watchlistChanged =
                                changed(watchlistKey) || (baseline["observed:$watchlistKey"] == "0" && movie.inWatchlist == 1L)
                            if (!movieChanged && !identityChanged && !watchedChanged && !watchlistChanged && changedLogs.isEmpty() && movie.id !in changedEntryMovies) continue
                            fun deferMovie() {
                                listOf(
                                    movieKey,
                                    "watched:${movie.stableId}",
                                    "watchlist:${movie.stableId}"
                                ).forEach(::preserveBaseline)
                                sourceLogs.forEach { log ->
                                    preserveBaseline("log:${log.stableId}")
                                    preserveBaseline("logMovie:${log.stableId}")
                                    if (legacyMovie || baseline.containsKey("legacyReview:log:${log.stableId}")) snapshot["legacyReview:log:${log.stableId}"] =
                                        "1"
                                }
                                sourceEntries.filter { it.movieId == movie.id }
                                    .forEach { preserveBaseline(entryKey(it.listId, it.movieId)) }
                                snapshot["pendingIdentity:movie:${movie.stableId}"] = "1"
                                if (legacyMovie) snapshot[legacyMovieKey] = "1"
                            }

                            val matches =
                                setup.matchingMovies(movie.stableId, movie.imdbId, movie.letterboxdUri, movie.tmdbId)
                                    .executeAsList()
                            val mapping = setup.guestMergeFilmMapping(movie.stableId).executeAsOneOrNull()
                            val mappedTarget =
                                mapping?.let { setup.movieForBackupMerge(it.targetStableId).executeAsOneOrNull() }
                            val candidates = (matches + listOfNotNull(mappedTarget)).distinctBy { it.stableId }
                                .sortedBy { it.stableId }
                            val guestIdentity =
                                fingerprint(
                                    movie.stableId, movie.tmdbId, movie.imdbId, movie.letterboxdUri,
                                    matches.map { it.stableId }.sorted().joinToString()
                                )

                            fun targetIdentity(target: com.martonegyed.data.database.MovieWithLibraryState) =
                                fingerprint(target.stableId, target.tmdbId, target.imdbId, target.letterboxdUri)

                            val mappingValid =
                                mapping != null && mappedTarget != null && mapping.guestIdentity == guestIdentity &&
                                        mapping.targetIdentity == targetIdentity(mappedTarget)
                            val identityDetails =
                                "Guest: ${movie.name} (${movie.year}), TMDB ${movie.tmdbId ?: "—"}, IMDb ${movie.imdbId ?: "—"}.\n" +
                                        candidates.joinToString("\n") { "Account: ${it.name} (${it.year}), TMDB ${it.tmdbId ?: "—"}, IMDb ${it.imdbId ?: "—"}." }
                            var existing = if (mappingValid) mappedTarget else matches.singleOrNull()
                            var separateCreated = false
                            val incompatible =
                                existing != null && ((existing.tmdbId != null && movie.tmdbId != null && existing.tmdbId != movie.tmdbId) ||
                                        (existing.imdbId != null && movie.imdbId != null && existing.imdbId != movie.imdbId))
                            if (!mappingValid && (mapping != null || matches.size > 1 || incompatible)) {
                                val conflict = GuestIdentityConflict(
                                    "identity:movie:${movie.stableId}", movie.name,
                                    "Choose an account film only if it represents the same film. Guest identifiers will not replace account identifiers.\n\n$identityDetails",
                                    candidates.map {
                                        GuestFilmCandidate(
                                            it.stableId,
                                            it.name,
                                            it.year,
                                            it.tmdbId,
                                            it.imdbId
                                        )
                                    }, canCreateSeparateFilm = true
                                )
                                val selection = decision(conflict)
                                if (selection == null) {
                                    review(conflict); deferMovie(); continue
                                }
                                if (!selection.useGuest) {
                                    deferMovie(); continue
                                }
                                val targetSelection = selection.targetStableId
                                val separate =
                                    targetSelection?.takeIf { it.startsWith("separate:") || it.startsWith("verified:") }
                                        ?.substringAfter(':')
                                        ?.let { runCatching { Json.decodeFromString<GuestSeparateFilm>(it) }.getOrNull() }
                                if (separate != null) {
                                    val duplicates =
                                        setup.matchingSeparateMovie(separate.tmdbId.toString(), separate.imdbId)
                                            .executeAsList()
                                    val verifiedExisting = targetSelection.startsWith("verified:")
                                    val validExisting = duplicates.singleOrNull()?.takeIf {
                                        it.tmdbId == separate.tmdbId.toString() && (separate.imdbId == null || it.imdbId == null || it.imdbId == separate.imdbId)
                                    }
                                    if (separate.tmdbId <= 0 || separate.title.isBlank() ||
                                        (verifiedExisting && validExisting == null) || (!verifiedExisting && duplicates.isNotEmpty())
                                    ) {
                                        conflict.problem =
                                            "That TMDB or IMDb identity is already used by an account film, or the selection is no longer valid. Choose another film or leave this entry out."
                                        review(conflict); deferMovie(); continue
                                    }
                                    if (verifiedExisting) existing = validExisting
                                    else {
                                        val newId = nextMovie++
                                        q.createGuestSeparateMovie(
                                            newId,
                                            separate.title,
                                            separate.year,
                                            separate.tmdbId.toString(),
                                            separate.imdbId,
                                            separate.posterPath,
                                            separate.overview,
                                            separate.runtimeMinutes,
                                            movie.isWatched,
                                            movie.inWatchlist,
                                            movie.addedDate,
                                            if (movie.libraryStableId != null) 1 else 0
                                        )
                                        val stable = setup.backupMovieStableId(newId).executeAsOne()
                                        existing = setup.movieForBackupMerge(stable).executeAsOne()
                                        separateCreated = true
                                    }
                                } else existing = candidates.firstOrNull { it.stableId == selection.targetStableId }
                                if (existing == null) {
                                    review(conflict); deferMovie(); continue
                                }
                                val currentMatches = setup.matchingMovies(
                                    movie.stableId,
                                    movie.imdbId,
                                    movie.letterboxdUri,
                                    movie.tmdbId
                                ).executeAsList()
                                val mappedGuestIdentity =
                                    fingerprint(
                                        movie.stableId, movie.tmdbId, movie.imdbId, movie.letterboxdUri,
                                        currentMatches.map { it.stableId }.sorted().joinToString()
                                    )
                                setup.saveGuestMergeFilmMapping(
                                    movie.stableId,
                                    existing.stableId,
                                    mappedGuestIdentity,
                                    targetIdentity(existing)
                                )
                            }
                            if (existing == null && legacyMovie && !approve(
                                    "legacy:$movieKey", movie.name,
                                    "This film is in Guest but not in the account. It may have been removed from the account after an earlier merge."
                                )
                            ) continue
                            val id = existing?.id ?: nextMovie
                            movieIds[movie.id] = id
                            if (existing == null) {
                                newMovies.add(movie.id)
                                target.movieEntityQueries.restoreGuestMovie(
                                    id = nextMovie++,
                                    stableId = movie.stableId,
                                    libraryStableId = movie.libraryStableId,
                                    name = movie.name,
                                    year = movie.year,
                                    letterboxdUri = movie.letterboxdUri,
                                    imdbId = movie.imdbId,
                                    isWatched = if (watchedChanged || changedLogs.any {
                                            it.watchedDate != null || !it.sourceType.contains(
                                                "RATING"
                                            )
                                        }) movie.isWatched else 0,
                                    inWatchlist = if (watchlistChanged) movie.inWatchlist else 0,
                                    isCached = movie.isCached,
                                    posterPath = movie.posterPath,
                                    backdropPath = movie.backdropPath,
                                    overview = movie.overview,
                                    runtimeMinutes = movie.runtimeMinutes,
                                    tmdbId = movie.tmdbId,
                                    tagline = movie.tagline,
                                    originalTitle = movie.originalTitle,
                                    originalLanguage = movie.originalLanguage,
                                    budget = movie.budget,
                                    revenue = movie.revenue,
                                    genres = movie.genres,
                                    hungarianTitle = movie.hungarianTitle,
                                    tmdbPopularity = movie.tmdbPopularity,
                                    tmdbVoteAverage = movie.tmdbVoteAverage,
                                    tmdbVoteCount = movie.tmdbVoteCount,
                                    collectionName = movie.collectionName,
                                    trailerKey = movie.trailerKey,
                                    mpaaRating = movie.mpaaRating,
                                    addedDate = movie.addedDate,
                                    studios = movie.studios,
                                    productionCountries = movie.productionCountries,
                                    spokenLanguages = movie.spokenLanguages,
                                    similarMovies = movie.similarMovies,
                                    tmdbReviews = movie.tmdbReviews
                                )
                            } else if (!separateCreated && movie.libraryStableId != null && (movieChanged || watchedChanged || watchlistChanged)) {
                                val allowWatched =
                                    watchedChanged && movie.isWatched == 1L && (!legacyMovie || existing.isWatched == 1L || approve(
                                        "legacy:watched:${movie.stableId}",
                                        movie.name,
                                        "Guest marks this film watched, but the account does not."
                                    ))
                                val allowWatchlist =
                                    watchlistChanged && movie.inWatchlist == 1L && (!legacyMovie || existing.inWatchlist == 1L || approve(
                                        "legacy:watchlist:${movie.stableId}",
                                        movie.name,
                                        "This film is on the Guest watchlist but not on the account watchlist."
                                    ))
                                setup.mergeLibraryState(
                                    id, existing.libraryStableId ?: movie.libraryStableId,
                                    if (allowWatched) 1 else 0, if (allowWatchlist) 1 else 0, movie.addedDate
                                )
                            }
                            val stored = q.getLogsForMovie(id).executeAsList().toMutableList()
                            val protectedCopies =
                                setup.guestMergeMappedLogsForMovie(setup.backupMovieStableId(id).executeAsOne())
                                    .executeAsList().toMutableSet()
                            for (log in changedLogs) {
                                val direct = setup.logByIdentity(log.stableId).executeAsOneOrNull()
                                val mapping = setup.guestMergeLogMapping(log.stableId).executeAsOneOrNull()
                                val targetStableId = setup.backupMovieStableId(id).executeAsOne()
                                val mapped = mapping?.takeIf { it.accountMovieStableId == targetStableId }
                                    ?.let { setup.logByIdentity(it.accountStableId).executeAsOneOrNull() }
                                    ?.takeIf { it.movieId == id }
                                val sameIdentity = direct?.takeIf { it.movieId == id } ?: mapped
                                if (sameIdentity == null && (direct != null || mapping != null)) {
                                    val otherFilm =
                                        direct?.let { q.getMovieById(it.movieId).executeAsOneOrNull()?.name }
                                    val detail =
                                        if (otherFilm != null) "A log with this identity already belongs to $otherFilm on the account."
                                        else "An earlier separate copy of this Guest log was removed or moved on the account."
                                    val conflict = GuestIdentityConflict(
                                        "identity:log:${log.stableId}",
                                        movie.name,
                                        "$detail\n\nGuest viewing: ${log.watchedDate ?: "date unknown"}\nRating: ${log.rating?.let { "$it stars" } ?: "unrated"}${
                                            log.review?.takeIf { it.isNotBlank() }?.let { "\nReview: $it" }.orEmpty()
                                        }\n\nYou can leave it out or add a separate copy to this film. The existing account log will stay where it is.",
                                        canCopyLog = true
                                    )
                                    val selection = decision(conflict)?.useGuest ?: review(conflict)
                                    if (!selection) {
                                        preserveBaseline("log:${log.stableId}")
                                        preserveBaseline("logMovie:${log.stableId}")
                                        snapshot["pendingIdentity:log:${log.stableId}"] = "1"
                                        if (legacyMovie || baseline.containsKey("legacyReview:log:${log.stableId}")) snapshot["legacyReview:log:${log.stableId}"] =
                                            "1"
                                        continue
                                    }
                                    val logId = nextLog++
                                    q.copyGuestLog(
                                        logId,
                                        id,
                                        log.watchedDate,
                                        log.loggedDate,
                                        log.ratedDate,
                                        log.rating,
                                        log.review,
                                        log.isRewatch,
                                        log.sourceType,
                                        log.createdAt
                                    )
                                    val copy = q.guestLogById(logId).executeAsOne()
                                    setup.saveGuestMergeLogMapping(log.stableId, copy.stableId, targetStableId)
                                    protectedCopies.add(copy.stableId)
                                    stored.add(copy)
                                    continue
                                }
                                val imported = !log.sourceType.startsWith("MANUAL")
                                val same = sameIdentity ?: stored.firstOrNull {
                                    imported && it.stableId !in protectedCopies && !it.sourceType.startsWith("MANUAL") &&
                                            ((log.watchedDate != null && it.watchedDate == log.watchedDate) ||
                                                    (log.watchedDate == null && it.watchedDate == null && it.sourceType == log.sourceType && it.ratedDate == log.ratedDate))
                                }
                                if (same == null) {
                                    if ((legacyMovie || baseline.containsKey("legacyReview:log:${log.stableId}") || baseline.containsKey(
                                            "log:${log.stableId}"
                                        )) &&
                                        !approve(
                                            "missing:log:${log.stableId}", movie.name,
                                            "This Guest log has no matching account log and may have been deleted there.\n\nViewing: ${log.watchedDate ?: "date unknown"}\nRating: ${log.rating?.let { "$it stars" } ?: "unrated"}${
                                                log.review?.takeIf { it.isNotBlank() }?.let { "\nReview: $it" }
                                                    .orEmpty()
                                            }"
                                        )
                                    ) continue
                                    val logId = nextLog++
                                    q.restoreGuestLog(
                                        logId,
                                        log.stableId,
                                        id,
                                        log.watchedDate,
                                        log.loggedDate,
                                        log.ratedDate,
                                        log.rating,
                                        log.review,
                                        log.isRewatch,
                                        log.sourceType,
                                        log.createdAt
                                    )
                                    stored.add(log.copy(id = logId, movieId = id))
                                } else {
                                    val incompatible = if (sameIdentity != null) {
                                        same.copy(id = log.id, movieId = log.movieId, stableId = log.stableId) != log
                                    } else {
                                        (same.rating != null && log.rating != null && same.rating != log.rating) ||
                                                (!same.review.isNullOrBlank() && !log.review.isNullOrBlank() && same.review != log.review)
                                    }
                                    val accountUnchanged =
                                        sameIdentity != null && baseline["log:${log.stableId}"] == logFingerprint(same)
                                    val conflict = GuestMergeConflict(log.stableId, movie.name, same, log)
                                    val selected =
                                        if (incompatible && !accountUnchanged) decision(conflict)?.useGuest ?: review(
                                            conflict
                                        ) else null
                                    val chosen = when {
                                        incompatible && accountUnchanged -> log
                                        incompatible && selected == true -> log
                                        incompatible -> same
                                        else -> same.copy(
                                            rating = same.rating ?: log.rating, review = same.review ?: log.review,
                                            ratedDate = same.ratedDate ?: log.ratedDate
                                        )
                                    }
                                    q.updateMovieLog(
                                        chosen.watchedDate,
                                        chosen.loggedDate,
                                        chosen.rating,
                                        chosen.review,
                                        chosen.isRewatch,
                                        chosen.sourceType,
                                        same.id
                                    )
                                    q.restoreLogDates(chosen.ratedDate, chosen.createdAt, same.id)
                                    stored[stored.indexOfFirst { it.id == same.id }] =
                                        chosen.copy(id = same.id, movieId = id, stableId = same.stableId)
                                }
                            }
                            reconcileImportedLogs(
                                target,
                                stored.filterNot { it.sourceType.startsWith("MANUAL") || it.stableId in protectedCopies }
                                    .toMutableList()
                            )
                        }
                        after = batch.last().id
                    }
                    after = 0L
                    while (true) {
                        val batch = source.movieEntityQueries.selectBackupPeople(after).executeAsList()
                        if (batch.isEmpty()) break
                        batch.filter { it.movieId in newMovies }.forEach {
                            q.insertMoviePerson(
                                movieIds.getValue(it.movieId),
                                it.name,
                                it.job,
                                it.character,
                                it.profilePath
                            )
                        }
                        after = batch.last().id
                    }
                    val lists = mutableMapOf<Long, Long>()
                    sourceLists.forEach {
                        val matches = setup.matchingLists(it.stableId, it.name).executeAsList()
                        if ((matches.size > 1 || matches.any { match -> match.stableId == it.stableId && match.name != it.name }) &&
                            excludeIdentity(
                                "identity:list:${it.stableId}",
                                it.name,
                                "This Guest list conflicts with an account list. Exclude it from this merge and review it later."
                            )
                        ) {
                            preserveBaseline("list:${it.stableId}")
                            sourceEntries.filter { entry -> entry.listId == it.id }
                                .forEach { entry -> preserveBaseline(entryKey(entry.listId, entry.movieId)) }
                            snapshot["pendingIdentity:list:${it.stableId}"] = "1"
                            if (legacy || baseline.containsKey("legacyReview:list:${it.stableId}")) snapshot["legacyReview:list:${it.stableId}"] =
                                "1"
                            return@forEach
                        }
                        val needed = changed("list:${it.stableId}") || sourceEntries.any { entry ->
                            entry.listId == it.id && changed(entryKey(entry.listId, entry.movieId))
                        }
                        if (matches.isEmpty() && !needed) return@forEach
                        if (matches.isEmpty() && (legacy || baseline.containsKey("legacyReview:list:${it.stableId}") || baseline.containsKey(
                                "list:${it.stableId}"
                            )) && !approve(
                                "missing:list:${it.stableId}",
                                it.name,
                                "This Guest list is missing from the account. It may have been deleted there."
                            )
                        ) return@forEach
                        val id = matches.singleOrNull()?.id ?: nextList++.also { id ->
                            q.restoreCustomList(id, it.name)
                            q.restoreListIdentity(it.stableId, id)
                        }
                        lists[it.id] = id
                    }
                    sourceEntries.forEach {
                        if (!changed(entryKey(it.listId, it.movieId))) return@forEach
                        val listId = lists[it.listId] ?: return@forEach
                        val movieId = movieIds[it.movieId] ?: return@forEach
                        if (legacy && setup.hasListEntry(listId, movieId).executeAsOne() == 0L &&
                            !approve(
                                "legacy:${entryKey(it.listId, it.movieId)}",
                                sourceLists.first { list -> list.id == it.listId }.name,
                                "The Guest list contains ${sourceMovieNames.getValue(it.movieId)}, but it is missing from the account list."
                            )
                        ) return@forEach
                        setup.mergeListEntry(listId, movieId)
                    }
                    after = 0L
                    while (true) {
                        val batch = source.movieEntityQueries.selectBackupIgnored(after).executeAsList()
                        if (batch.isEmpty()) break
                        batch.filter {
                            changed("ignored:${it.tmdbId}") && setup.ignoredExists(it.tmdbId).executeAsOne() == 0L
                        }.forEach {
                            if (legacy && !approve(
                                    "legacy:ignored:${it.tmdbId}",
                                    it.title,
                                    "This ignored recommendation is not ignored in the account."
                                )
                            ) return@forEach
                            q.insertOrReplaceIgnoredMovie(
                                it.tmdbId,
                                it.title,
                                it.year,
                                it.posterPath,
                                it.overview,
                                it.runtimeMinutes,
                                it.tmdbVoteAverage,
                                it.createdAt
                            )
                        }
                        after = batch.last().tmdbId
                    }
                    if (previewItems != null) throw GuestPreviewComplete()
                    observedSnapshot.forEach { (key, value) -> snapshot["observed:$key"] = value }
                    snapshot["observedVersion"] = "1"
                    setup.clearGuestMergeBaseline()
                    snapshot.forEach { (key, value) -> setup.saveGuestMergeBaseline(key, value) }
                    setup.saveGuestChoice("merged")
                    setup.clearGuestMergeDecisions()
                }
            }
        } catch (error: GuestReviewConflict) {
            error.guestRevision = guestRevision
            error.accountRevision = accountRevision
            throw error
        }
    }
}
