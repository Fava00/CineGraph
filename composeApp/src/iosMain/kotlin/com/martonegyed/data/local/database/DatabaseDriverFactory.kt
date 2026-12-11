package com.martonegyed.data.local.database

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.native.NativeSqliteDriver
import com.martonegyed.data.database.CineGraphDatabase
import com.martonegyed.domain.model.LibraryOwner
import co.touchlab.sqliter.DatabaseFileContext
import platform.Foundation.NSFileManager

actual class DatabaseDriverFactory {
    actual fun discardAccountLibrary(owner: LibraryOwner.Account) {
        val name = owner.databaseName()
        val path = DatabaseFileContext.databasePath(name, null)
        DatabaseFileContext.deleteDatabase(name, null)
        val files = NSFileManager.defaultManager
        check(listOf("", "-wal", "-shm", "-journal").none { files.fileExistsAtPath(path + it) })
    }
    actual fun createDriver(owner: LibraryOwner): SqlDriver {
        return NativeSqliteDriver(
            schema = CineGraphDatabase.Schema,
            name = owner.databaseName(),
            onConfiguration = { configuration ->
                configuration.copy(extendedConfig = configuration.extendedConfig.copy(foreignKeyConstraints = true))
            }
        )
    }
}
