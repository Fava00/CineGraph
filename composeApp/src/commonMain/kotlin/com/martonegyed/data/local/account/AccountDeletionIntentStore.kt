package com.martonegyed.data.local.account

import com.martonegyed.domain.model.LibraryOwner

data class AccountDeletionIntent(
    val owner: LibraryOwner.Account,
    val keepLocalCopy: Boolean,
    val serverConfirmed: Boolean,
    val recoverySecret: String? = null
) {
    override fun toString(): String =
        "AccountDeletionIntent(keepLocalCopy=$keepLocalCopy, serverConfirmed=$serverConfirmed)"
}

class AccountDeletionIntentStore(private val storage: SecureStore) {
    private val key = "account-deletion-intent"

    suspend fun read(): AccountDeletionIntent? {
        val value = storage.read(key) ?: return null
        val parts = value.split('|')
        require(parts.size in 3..4 && parts[1] in setOf("keep", "discard") && parts[2] in setOf("requested", "confirmed"))
        val secret = parts.getOrNull(3)
        require(secret == null || isDeletionSecret(secret))
        return AccountDeletionIntent(LibraryOwner.Account(parts[0]), parts[1] == "keep", parts[2] == "confirmed", secret)
    }

    suspend fun begin(owner: LibraryOwner.Account, keepLocalCopy: Boolean): AccountDeletionIntent {
        check(read() == null) { "An account deletion is already pending." }
        return AccountDeletionIntent(owner, keepLocalCopy, false, newDeletionSecret()).also { write(it) }
    }

    suspend fun ensureRecoverySecret(owner: LibraryOwner.Account): AccountDeletionIntent {
        val intent = requireNotNull(read())
        check(intent.owner == owner && !intent.serverConfirmed)
        if (intent.recoverySecret != null) return intent
        return intent.copy(recoverySecret = newDeletionSecret()).also { write(it) }
    }

    suspend fun confirm(owner: LibraryOwner.Account) {
        val intent = requireNotNull(read())
        check(intent.owner == owner)
        write(intent.copy(serverConfirmed = true))
    }

    suspend fun beginConfirmed(owner: LibraryOwner.Account, keepLocalCopy: Boolean) {
        check(read() == null) { "An account deletion is already pending." }
        write(AccountDeletionIntent(owner, keepLocalCopy, true))
    }

    suspend fun retainUnconfirmedCopy(owner: LibraryOwner.Account) {
        val intent = requireNotNull(read())
        check(intent.owner == owner && !intent.serverConfirmed)
        write(intent.copy(keepLocalCopy = true))
    }

    suspend fun clear(owner: LibraryOwner.Account) {
        check(read()?.owner == owner)
        storage.remove(key)
    }

    private suspend fun write(intent: AccountDeletionIntent) {
        val decision = if (intent.keepLocalCopy) "keep" else "discard"
        val phase = if (intent.serverConfirmed) "confirmed" else "requested"
        val fields = listOfNotNull(intent.owner.userId, decision, phase, intent.recoverySecret)
        storage.write(key, fields.joinToString("|"))
    }
}
