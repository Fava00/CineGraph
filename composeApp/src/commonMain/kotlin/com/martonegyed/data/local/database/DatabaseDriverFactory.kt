@file:Suppress("EXPECT_ACTUAL_CLASSIFIERS_ARE_IN_BETA_WARNING")

package com.martonegyed.data.local.database

import app.cash.sqldelight.db.SqlDriver
import com.martonegyed.domain.model.LibraryOwner

expect class DatabaseDriverFactory {
    fun createDriver(owner: LibraryOwner = LibraryOwner.Guest): SqlDriver
    fun discardAccountLibrary(owner: LibraryOwner.Account)
}
