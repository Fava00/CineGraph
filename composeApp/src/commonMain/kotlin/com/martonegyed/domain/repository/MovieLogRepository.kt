package com.martonegyed.domain.repository

import com.martonegyed.domain.model.ManualMovieLog
import com.martonegyed.domain.model.MovieLog

interface MovieLogRepository {
    suspend fun addViewing(movieId: Long, log: ManualMovieLog)
    suspend fun rateMovie(movieId: Long, rating: Double)
    suspend fun updateLog(movieId: Long, logId: Long, log: ManualMovieLog, expected: MovieLog? = null)
    suspend fun deleteLog(movieId: Long, logId: Long, expected: MovieLog? = null)
    suspend fun removeMovie(movieId: Long)
}
