package com.martonegyed.domain.model

sealed interface LibraryOwner {
    data object Guest : LibraryOwner

    data class Account(val userId: String) : LibraryOwner {
        init {
            require(USER_ID.matches(userId)) { "Account owner must be a canonical lowercase UUID" }
        }

        private companion object {
            val USER_ID = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        }
    }

    data class LocalCopy(val formerUserId: String) : LibraryOwner {
        init { Account(formerUserId) }
    }
}
