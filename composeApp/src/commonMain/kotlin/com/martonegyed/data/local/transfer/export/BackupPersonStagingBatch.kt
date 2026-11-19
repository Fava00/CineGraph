package com.martonegyed.data.local.transfer.export

import app.cash.sqldelight.db.SqlDriver

internal class BackupPersonStagingBatch(
    private val driver: SqlDriver,
    private val checkActive: () -> Unit
) {
    private data class Person(val key: String, val movieKey: String, val payload: String)

    private val people = ArrayList<Person>(64)
    private val statements = mutableMapOf<Int, String>()
    private var characters = 0L
    var wroteRecords = false
        private set

    fun add(key: String, movieKey: String, payload: String) {
        val size = key.length.toLong() + movieKey.length + payload.length
        if (people.isNotEmpty() && characters + size > 262_144L) flush()
        people.add(Person(key, movieKey, payload))
        characters += size
        if (people.size >= 64 || characters >= 262_144L) flush()
    }

    fun flush() {
        if (people.isEmpty()) return
        checkActive()
        val sql = statements.getOrPut(people.size) {
            "INSERT INTO BackupMergeRecord(kind, recordKey, stableId, movieKey, listKey, payload) VALUES " +
                List(people.size) { "('people', ?, NULL, ?, NULL, ?)" }.joinToString(",")
        }
        driver.execute(null, sql, people.size * 3) {
            people.forEachIndexed { index, person ->
                bindString(index * 3, person.key)
                bindString(index * 3 + 1, person.movieKey)
                bindString(index * 3 + 2, person.payload)
            }
        }.value
        wroteRecords = true
        people.clear()
        characters = 0
    }
}
