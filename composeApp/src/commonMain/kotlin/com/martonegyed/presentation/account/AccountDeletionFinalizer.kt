package com.martonegyed.presentation.account

import com.martonegyed.data.local.account.AccountDeletionIntent
import com.martonegyed.data.local.account.AccountDeletionDeviceStore
import com.martonegyed.data.local.account.SavedLibraryStore
import com.martonegyed.data.local.account.SecureStore
import com.martonegyed.domain.model.LibraryOwner

internal class AccountDeletionFinalizer(
    private val storage: SecureStore,
    private val closeAccountLibrary: suspend () -> Unit,
    private val prepareLocalCopy: suspend (String) -> Unit,
    private val discardAccountLibrary: suspend (LibraryOwner.Account) -> Unit,
    private val clearSession: suspend () -> Unit,
    private val openGuest: suspend () -> Unit
) {
    suspend fun finish(intent: AccountDeletionIntent) {
        check(intent.serverConfirmed)
        closeAccountLibrary()
        if (intent.keepLocalCopy) {
            prepareLocalCopy(intent.owner.userId)
            SavedLibraryStore(storage).remember(LibraryOwner.LocalCopy(intent.owner.userId))
            storage.write("route", "local-copy:${intent.owner.userId}")
        } else {
            discardAccountLibrary(intent.owner)
            SavedLibraryStore(storage).remove(LibraryOwner.LocalCopy(intent.owner.userId))
            storage.write("route", "guest")
        }
        clearSession()
        storage.remove("password-recovery")
        storage.remove("profile-deferred-${intent.owner.userId}")
        storage.remove("profile-guest-review-${intent.owner.userId}")
        storage.remove("profile-complete-${intent.owner.userId}")
        storage.remove("account-deletion-observed-${intent.owner.userId}")
        AccountDeletionDeviceStore(storage).clear(intent.owner)
        if (!intent.keepLocalCopy) openGuest()
    }

    suspend fun keepUnconfirmedCopy(owner: LibraryOwner.Account) {
        closeAccountLibrary()
        prepareLocalCopy(owner.userId)
        clearSession()
        SavedLibraryStore(storage).remember(LibraryOwner.LocalCopy(owner.userId))
        storage.write("route", "local-copy:${owner.userId}")
        AccountDeletionDeviceStore(storage).clear(owner)
    }
}
