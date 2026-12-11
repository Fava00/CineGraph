package com.martonegyed.presentation.account

import com.martonegyed.data.local.account.AccountDeletionIntent
import com.martonegyed.data.local.account.AccountDeletionIntentStore
import com.martonegyed.data.remote.account.AccountDeletionResult
import com.martonegyed.data.remote.account.AccountDeletionStatus
import com.martonegyed.domain.model.LibraryOwner
import kotlinx.coroutines.CancellationException

internal sealed interface AccountDeletionProgress {
    data object Complete : AccountDeletionProgress
    data object InvalidPassword : AccountDeletionProgress
    data object SignInRequired : AccountDeletionProgress
    data object RateLimited : AccountDeletionProgress
    data object NeedsRecovery : AccountDeletionProgress
    data object AccountStillExists : AccountDeletionProgress
}

internal class AccountDeletionCoordinator(
    private val intents: AccountDeletionIntentStore,
    private val deleteRemote: suspend (LibraryOwner.Account, String, String) -> AccountDeletionResult,
    private val finishLocal: suspend (AccountDeletionIntent) -> Unit,
    private val checkRemote: suspend (LibraryOwner.Account, String) -> AccountDeletionStatus
) {
    suspend fun start(owner: LibraryOwner.Account, keepLocalCopy: Boolean, password: String): AccountDeletionProgress {
        val intent = intents.begin(owner, keepLocalCopy)
        val result = requestDeletion(intent, password)
        return when (result) {
            AccountDeletionResult.Deleted -> {
                intents.confirm(owner)
                finishConfirmed(owner)
            }
            AccountDeletionResult.InvalidPassword -> {
                intents.clear(owner)
                AccountDeletionProgress.InvalidPassword
            }
            AccountDeletionResult.SignInRequired -> {
                intents.clear(owner)
                AccountDeletionProgress.SignInRequired
            }
            AccountDeletionResult.RateLimited -> {
                intents.clear(owner)
                AccountDeletionProgress.RateLimited
            }
            AccountDeletionResult.OutcomeUnknown -> recover(owner)
        }
    }

    suspend fun recover(owner: LibraryOwner.Account): AccountDeletionProgress {
        val intent = requireNotNull(intents.read())
        check(intent.owner == owner)
        if (intent.serverConfirmed) return finishConfirmed(owner)
        val secret = intent.recoverySecret ?: return AccountDeletionProgress.NeedsRecovery
        return when (checkRemote(owner, secret)) {
            AccountDeletionStatus.DELETED -> {
                intents.confirm(owner)
                finishConfirmed(owner)
            }
            AccountDeletionStatus.NOT_DELETED -> AccountDeletionProgress.AccountStillExists
            AccountDeletionStatus.UNKNOWN -> AccountDeletionProgress.NeedsRecovery
        }
    }

    suspend fun finishConfirmed(owner: LibraryOwner.Account): AccountDeletionProgress {
        val intent = requireNotNull(intents.read())
        check(intent.owner == owner && intent.serverConfirmed)
        return try {
            finishLocal(intent)
            intents.clear(owner)
            AccountDeletionProgress.Complete
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            AccountDeletionProgress.NeedsRecovery
        }
    }

    suspend fun retryUncertain(
        owner: LibraryOwner.Account,
        password: String,
        authenticate: suspend () -> Boolean = { true }
    ): AccountDeletionProgress {
        val status = recover(owner)
        if (intents.read()?.serverConfirmed != false) return status
        if (!authenticate()) return AccountDeletionProgress.SignInRequired
        val intent = intents.ensureRecoverySecret(owner)
        return when (requestDeletion(intent, password)) {
            AccountDeletionResult.Deleted -> {
                intents.confirm(owner)
                finishConfirmed(owner)
            }
            AccountDeletionResult.InvalidPassword -> AccountDeletionProgress.InvalidPassword
            AccountDeletionResult.RateLimited -> AccountDeletionProgress.RateLimited
            AccountDeletionResult.SignInRequired -> AccountDeletionProgress.SignInRequired
            AccountDeletionResult.OutcomeUnknown -> recover(owner)
        }
    }

    private suspend fun requestDeletion(intent: AccountDeletionIntent, password: String): AccountDeletionResult =
        try {
            deleteRemote(intent.owner, password, requireNotNull(intent.recoverySecret))
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            AccountDeletionResult.OutcomeUnknown
        }
}
