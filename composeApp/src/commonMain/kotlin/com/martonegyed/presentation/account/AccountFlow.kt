package com.martonegyed.presentation.account

import com.martonegyed.data.database.CineGraphDatabase
import com.martonegyed.data.local.account.GuestIdentityConflict
import com.martonegyed.data.local.account.GuestLibraryMerge
import com.martonegyed.data.local.account.GuestMergeConflict
import com.martonegyed.data.local.account.SecureStorageException
import com.martonegyed.data.local.database.DatabaseDriverFactory
import com.martonegyed.data.remote.account.AccountServices
import com.martonegyed.domain.model.LibraryOwner
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.OtpType
import io.github.jan.supabase.auth.providers.builtin.Email
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class AccountPage { CLOSED, SIGN_IN, SIGN_UP, VERIFY, RESET, RESET_CONFIRM, ACCOUNT, CHOICE, RESTORING, RESTORE_ERROR }

data class AccountUiState(
    val page: AccountPage = AccountPage.CLOSED,
    val busy: Boolean = false,
    val message: String? = null,
    val email: String = "",
    val owner: LibraryOwner.Account? = null,
    val conflict: GuestMergeConflict? = null,
    val localOnly: Boolean = false
)

class AccountFlow internal constructor(
    private val libraries: LibrarySessionController,
    private val services: AccountServices,
    private val drivers: DatabaseDriverFactory
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutable = MutableStateFlow(AccountUiState())
    val state = mutable.asStateFlow()
    val watchlistSync get() = libraries.watchlistSync
    val configured get() = services.isConfigured
    private val resolutions = mutableMapOf<String, Boolean>()

    fun show() { if (!mutable.value.busy) mutable.value = mutable.value.copy(page = if (mutable.value.owner == null) AccountPage.SIGN_IN else AccountPage.ACCOUNT, message = null) }
    fun page(page: AccountPage) {
        if (!mutable.value.busy && mutable.value.page !in setOf(AccountPage.CHOICE, AccountPage.RESTORE_ERROR)) {
            mutable.value = mutable.value.copy(page = page, message = null)
        }
    }

    private fun action(authAction: AuthAction? = null, block: suspend () -> Unit) {
        if (mutable.value.busy) return
        mutable.value = mutable.value.copy(busy = true, message = null)
        scope.launch {
            try { block() }
            catch (error: CancellationException) { throw error }
            catch (error: GuestMergeConflict) { mutable.value = mutable.value.copy(conflict = error) }
            catch (error: GuestIdentityConflict) { mutable.value = mutable.value.copy(message = "${error.film}: movie identifiers disagree. Your libraries were not changed. Keep them separate and correct the identifiers before merging.") }
            catch (_: SecureStorageException) { mutable.value = mutable.value.copy(message = "Secure storage is unavailable. Your libraries have not been deleted. Please retry.") }
            catch (error: Exception) {
                mutable.value = mutable.value.copy(message = when (mutable.value.page) {
                    AccountPage.CHOICE -> "Could not merge your libraries. No merge changes were saved. Retry or keep them separate."
                    AccountPage.RESTORING, AccountPage.RESTORE_ERROR -> "Could not open your account library. Your local data is still on this device. Please retry."
                    else -> authAction?.let { authErrorMessage(error, it) }
                        ?: "Could not complete this step. Please try again."
                })
            }
            finally {
                mutable.value = mutable.value.copy(busy = false,
                    page = if (mutable.value.page == AccountPage.RESTORING) AccountPage.RESTORE_ERROR else mutable.value.page)
            }
        }
    }

    fun restore() = action {
        if (!configured) {
            libraries.openGuest()
            mutable.value = AccountUiState(busy = true)
            return@action
        }
        mutable.value = mutable.value.copy(page = AccountPage.RESTORING)
        val route = services.storage.read("route")
        val recovery = services.storage.read("password-recovery")
        if (recovery != null) {
            services.client.auth.clearSession()
            services.storage.remove("password-recovery")
            services.storage.write("route", "guest")
            libraries.openGuest()
            mutable.value = AccountUiState(page = AccountPage.RESET, email = recovery,
                busy = true, message = "Password reset was interrupted. Request a new code to continue.")
            return@action
        }
        if (route == "guest") {
            services.client.auth.clearSession()
            libraries.openGuest()
            mutable.value = AccountUiState(busy = true)
            return@action
        }
        val session = services.sessions.loadSession()
        val owner = route?.let { LibraryOwner.Account(it) }
            ?: session?.user?.id?.let { LibraryOwner.Account(it) }
        if (owner == null) {
            libraries.openGuest()
            mutable.value = AccountUiState(busy = true)
        } else {
            if (session?.user?.id == owner.userId) services.client.auth.importSession(session, autoRefresh = false)
            mutable.value = mutable.value.copy(owner = owner, email = session?.user?.email.orEmpty(), localOnly = true)
            enterAccount(owner)
            if (session?.user?.id == owner.userId) scope.launch {
                try { services.client.auth.startAutoRefreshForCurrentSession() }
                catch (error: CancellationException) { throw error }
                catch (_: Exception) { }
            }
        }
    }

    fun signIn(email: String, password: String) = action(AuthAction.SIGN_IN) {
        services.client.auth.signInWith(Email) { this.email = email.trim(); this.password = password }
        signedIn()
    }

    fun signUp(email: String, password: String) = action(AuthAction.SIGN_UP) {
        services.client.auth.signUpWith(Email) { this.email = email.trim(); this.password = password }
        if (services.client.auth.currentSessionOrNull() != null) signedIn()
        else mutable.value = mutable.value.copy(page = AccountPage.VERIFY, email = email.trim(), message = "Enter the code from your confirmation email, or confirm using its link and then sign in.")
    }

    fun verify(email: String, code: String) = action(AuthAction.VERIFY) {
        services.client.auth.verifyEmailOtp(OtpType.Email.SIGNUP, email.trim(), code.trim())
        signedIn()
    }

    fun resend(email: String) = action(AuthAction.RESEND) {
        services.client.auth.resendEmail(OtpType.Email.SIGNUP, email.trim())
        mutable.value = mutable.value.copy(message = "Confirmation requested. Check your inbox and spam folder.")
    }

    fun requestReset(email: String) = action(AuthAction.REQUEST_RESET) {
        services.client.auth.resetPasswordForEmail(email.trim())
        mutable.value = mutable.value.copy(page = AccountPage.RESET_CONFIRM, email = email.trim(),
            message = "If this address can receive a reset email, a code has been sent. Enter it with your new password.")
    }

    fun resetPassword(email: String, code: String, password: String) = action(AuthAction.RESET_PASSWORD) {
        services.storage.write("password-recovery", email.trim())
        try {
            services.client.auth.verifyEmailOtp(OtpType.Email.RECOVERY, email.trim(), code.trim())
            services.client.auth.updateUser { this.password = password }
        } finally {
            services.client.auth.clearSession()
        }
        services.storage.write("route", "guest")
        services.storage.remove("password-recovery")
        mutable.value = AccountUiState(page = AccountPage.SIGN_IN, email = email.trim(), busy = true,
            message = "Password updated. Sign in with your new password.")
    }

    private suspend fun signedIn() {
        val user = requireNotNull(services.client.auth.currentUserOrNull())
        val owner = LibraryOwner.Account(user.id)
        mutable.value = mutable.value.copy(page = AccountPage.RESTORING, owner = owner, email = user.email.orEmpty(), localOnly = false)
        services.storage.write("route", owner.userId)
        services.storage.remove("password-recovery")
        enterAccount(owner)
    }

    private suspend fun enterAccount(owner: LibraryOwner.Account) {
        libraries.suspendLibrary()
        val needsChoice = withContext(Dispatchers.Default) {
            val accountDriver = drivers.createDriver(owner)
            try {
                val target = CineGraphDatabase(accountDriver)
                if (target.accountSetupQueries.readGuestChoice().executeAsOneOrNull() != null) false
                else {
                    val guestDriver = drivers.createDriver(LibraryOwner.Guest)
                    try {
                        val empty = CineGraphDatabase(guestDriver).accountSetupQueries.guestContentCount().executeAsOne() == 0L
                        if (empty) target.accountSetupQueries.saveGuestChoice("empty")
                        !empty
                    } finally { guestDriver.close() }
                }
            } finally { accountDriver.close() }
        }
        if (needsChoice) mutable.value = mutable.value.copy(page = AccountPage.CHOICE, conflict = null)
        else {
            libraries.switchTo(owner)
            mutable.value = mutable.value.copy(page = AccountPage.CLOSED)
        }
    }

    fun choose(merge: Boolean) = action {
        val owner = requireNotNull(mutable.value.owner)
        withContext(Dispatchers.Default) {
            val targetDriver = drivers.createDriver(owner)
            try {
                val target = CineGraphDatabase(targetDriver)
                if (merge) {
                    val guestDriver = drivers.createDriver(LibraryOwner.Guest)
                    try { GuestLibraryMerge(CineGraphDatabase(guestDriver), target).merge(resolutions) }
                    finally { guestDriver.close() }
                } else target.accountSetupQueries.saveGuestChoice("separate")
            } finally { targetDriver.close() }
        }
        resolutions.clear()
        libraries.switchTo(owner)
        mutable.value = mutable.value.copy(page = AccountPage.CLOSED, conflict = null)
    }

    fun resolveConflict(useGuest: Boolean) {
        val conflict = mutable.value.conflict ?: return
        resolutions[conflict.key] = useGuest
        mutable.value = mutable.value.copy(conflict = null)
        choose(true)
    }

    fun signOut() = action {
        libraries.suspendLibrary()
        services.storage.write("route", "guest")
        withTimeoutOrNull(5_000) {
            try { services.client.auth.signOut() }
            catch (error: CancellationException) { throw error }
            catch (_: Exception) { }
        }
        services.client.auth.clearSession()
        services.storage.remove("password-recovery")
        resolutions.clear()
        libraries.openGuest()
        mutable.value = AccountUiState(busy = true)
    }

    fun dispose() { scope.cancel() }
}
