package com.martonegyed.data.local.database

import com.martonegyed.domain.model.LibraryOwner

internal fun LibraryOwner.databaseName(): String = when (this) {
    LibraryOwner.Guest -> "cinegraph.db"
    is LibraryOwner.Account -> "cinegraph-account-$userId.db"
    is LibraryOwner.LocalCopy -> "cinegraph-account-$formerUserId.db"
}
