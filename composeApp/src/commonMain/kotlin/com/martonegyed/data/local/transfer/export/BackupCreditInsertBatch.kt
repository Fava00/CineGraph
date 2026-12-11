package com.martonegyed.data.local.transfer.export

import app.cash.sqldelight.db.SqlDriver

internal class BackupCreditInsertBatch(private val driver: SqlDriver, private val checkActive: () -> Unit) {
    private data class Credit(val movieId: Long, val person: MoviePersonBackupRow)

    private val credits = ArrayList<Credit>(64)
    private val statements = mutableMapOf<Int, String>()
    var wroteRecords = false
        private set

    fun add(movieId: Long, person: MoviePersonBackupRow) {
        credits.add(Credit(movieId, person))
        if (credits.size == 64) flush()
    }

    fun flush() {
        if (credits.isEmpty()) return
        checkActive()
        val sql = statements.getOrPut(credits.size) {
            "INSERT INTO MoviePersonEntity(movieId, name, job, character, profilePath) VALUES " +
                List(credits.size) { "(?, ?, ?, ?, ?)" }.joinToString(",")
        }
        driver.execute(null, sql, credits.size * 5) {
            credits.forEachIndexed { index, credit ->
                val offset = index * 5
                bindLong(offset, credit.movieId)
                bindString(offset + 1, credit.person.name)
                bindString(offset + 2, credit.person.job)
                bindString(offset + 3, credit.person.character)
                bindString(offset + 4, credit.person.profilePath)
            }
        }.value
        wroteRecords = true
        credits.clear()
    }
}
