package com.martonegyed.data.local.transfer.export

import com.martonegyed.data.database.CineGraphDatabase
import kotlinx.serialization.json.Json

internal class BackupMovieDecisions(private val database: CineGraphDatabase) {
    private val json = Json { encodeDefaults = true; explicitNulls = false }

    private fun identity(movie: MovieBackupRow) = BackupMovieIdentity(requireNotNull(movie.stableId),
        movie.tmdbId, movie.imdbId, movie.letterboxdUri, movie.name, movie.year)

    fun match(movie: MovieBackupRow): BackupMatch? {
        val identity = identity(movie)
        val decision = database.backupMergeQueries.movieDecision(identity.stableId, json.encodeToString(identity)).executeAsOneOrNull()
            ?: return null
        val original = database.accountSetupQueries.movieForBackupMerge(identity.stableId).executeAsOneOrNull()
        val target = database.accountSetupQueries.movieForBackupMerge(decision.localStableId).executeAsOneOrNull()
        val targetIdentity = target?.let { BackupMovieIdentity(it.stableId, it.tmdbId, it.imdbId, it.letterboxdUri, it.name, it.year) }
        return if (targetIdentity == null || json.encodeToString(targetIdentity) != decision.localSnapshot ||
            original != null && original.stableId != decision.localStableId)
            BackupMatch.Review(emptyList()) else BackupMatch.Merge(decision.localStableId)
    }

    fun save(movie: MovieBackupRow, targetStableId: String) {
        val identity = identity(movie)
        val target = requireNotNull(database.accountSetupQueries.movieForBackupMerge(targetStableId).executeAsOneOrNull())
        val targetIdentity = BackupMovieIdentity(target.stableId, target.tmdbId, target.imdbId, target.letterboxdUri, target.name, target.year)
        database.backupMergeQueries.saveMovieDecision(identity.stableId, json.encodeToString(identity), targetStableId, json.encodeToString(targetIdentity))
    }
}
