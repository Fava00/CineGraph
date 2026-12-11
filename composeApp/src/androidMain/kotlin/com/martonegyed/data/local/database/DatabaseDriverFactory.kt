package com.martonegyed.data.local.database

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import com.martonegyed.data.database.CineGraphDatabase
import com.martonegyed.domain.model.LibraryOwner

@Suppress("EXPECT_ACTUAL_CLASSIFIERS_ARE_IN_BETA_WARNING")
actual class DatabaseDriverFactory(private val context: Context) {
    actual fun discardAccountLibrary(owner: LibraryOwner.Account) {
        val name = owner.databaseName()
        context.deleteDatabase(name)
        val path = context.getDatabasePath(name).absolutePath
        check(listOf("", "-wal", "-shm", "-journal").none { java.io.File(path + it).exists() })
    }
    actual fun createDriver(owner: LibraryOwner): SqlDriver {
        return AndroidSqliteDriver(
            schema = CineGraphDatabase.Schema,
            context = context,
            name = owner.databaseName(),
            callback = object : AndroidSqliteDriver.Callback(CineGraphDatabase.Schema) {
                override fun onConfigure(db: SupportSQLiteDatabase) {
                    db.setForeignKeyConstraintsEnabled(true)
                }
            }
        )
    }
}
