package com.martonegyed.data.local.account

import com.martonegyed.domain.model.LibraryOwner

internal class AccountDeletionDeviceStore(private val storage: SecureStore) {
    internal class Credential(val secret: String, val renewAfter: Long)

    suspend fun read(owner: LibraryOwner.Account): Credential? {
        val value = storage.read(key(owner)) ?: return null
        val secret = value.substringBefore('|')
        val renewAfter = value.substringAfter('|', "").toLongOrNull() ?: return null
        if (!isDeletionSecret(secret)) return null
        return Credential(secret, renewAfter)
    }

    suspend fun create(owner: LibraryOwner.Account): Credential =
        Credential(newDeletionSecret(), 0).also { save(owner, it.secret, it.renewAfter) }

    suspend fun save(owner: LibraryOwner.Account, secret: String, renewAfter: Long) {
        storage.write(key(owner), "$secret|$renewAfter")
    }

    suspend fun clear(owner: LibraryOwner.Account) {
        storage.remove(key(owner))
    }

    private fun key(owner: LibraryOwner.Account) = "account-deletion-device-${owner.userId}"
}
