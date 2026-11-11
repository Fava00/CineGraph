package com.martonegyed.data.local.database

import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.native.NativeSqliteDriver
import com.martonegyed.data.database.CineGraphDatabase
import com.martonegyed.domain.model.LibraryOwner

actual class DatabaseDriverFactory {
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
