package com.martonegyed.data.local.database

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import java.io.File
import com.martonegyed.domain.model.LibraryOwner

actual class DatabaseDriverFactory(
    private val directory: File = File(System.getProperty("user.home"), ".cinegraph")
) {
    actual fun discardAccountLibrary(owner: LibraryOwner.Account) {
        val name = owner.databaseName()
        val files = listOf(name, "$name-wal", "$name-shm", "$name-journal").map { File(directory, it) } +
            directory.listFiles().orEmpty().filter { it.name.startsWith("$name.before-v") && it.name.endsWith(".bak") }
        files.forEach { check(!it.exists() || it.delete()) { "Could not remove the account library." } }
    }
    actual fun createDriver(owner: LibraryOwner): SqlDriver = openDesktopDatabase(
        File(directory, owner.databaseName())
    )
}

internal fun openDesktopDatabase(dbFile: File): SqlDriver {
    dbFile.parentFile?.mkdirs()
    val driver = JdbcSqliteDriver("jdbc:sqlite:${dbFile.absolutePath}", java.util.Properties().apply {
        setProperty("foreign_keys", "true")
    })
    try {
        DesktopDatabaseInitializer.initialize(driver) {
            val backup = File(
                dbFile.parentFile,
                "${dbFile.name}.before-v${com.martonegyed.data.database.CineGraphDatabase.Schema.version}-${java.util.UUID.randomUUID()}.bak"
            )
            driver.execute(null, "VACUUM INTO ?", 1) { bindString(0, backup.absolutePath) }
        }
        return driver
    } catch (error: Throwable) {
        driver.close()
        throw error
    }
}
