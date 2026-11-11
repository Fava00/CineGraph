package com.martonegyed.data.local.database

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import com.martonegyed.data.database.CineGraphDatabase
import com.martonegyed.domain.model.LibraryOwner

actual class DatabaseDriverFactory(private val context: Context) {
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
