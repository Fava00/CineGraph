package com.martonegyed.data.local.database

import app.cash.sqldelight.db.SqlDriver
import com.martonegyed.domain.model.LibraryOwner

expect class DatabaseDriverFactory {
    fun createDriver(owner: LibraryOwner = LibraryOwner.Guest): SqlDriver
}
