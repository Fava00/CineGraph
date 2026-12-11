package com.martonegyed.presentation.account

import com.martonegyed.data.database.CineGraphDatabase
import com.martonegyed.data.local.account.GuestIdentityConflict
import com.martonegyed.data.local.account.GuestLibraryMerge
import com.martonegyed.data.local.account.GuestMergeConflict
import com.martonegyed.data.local.account.GuestRemovalConflict
import com.martonegyed.data.local.account.GuestReviewConflict
import com.martonegyed.data.local.account.guestReviewContext
import com.martonegyed.data.local.account.GuestReviewDecision
import com.martonegyed.data.local.account.GuestSeparateFilm
import com.martonegyed.data.local.account.lookupGuestSeparateFilm
import com.martonegyed.data.local.account.SecureStorageException
import com.martonegyed.data.local.account.AccountDeletionIntentStore
import com.martonegyed.data.local.account.AccountDeletionDeviceStore
import com.martonegyed.data.local.account.SavedLibraryStore
import com.martonegyed.data.local.account.SavedLibrary
import com.martonegyed.data.remote.account.AccountDeletionRemote
import com.martonegyed.data.remote.account.AccountDeletionStatus
import com.martonegyed.data.local.database.DatabaseDriverFactory
import com.martonegyed.data.local.transfer.export.BackupStagedPreview
import com.martonegyed.data.local.transfer.export.BackupMergeStaging
import com.martonegyed.data.remote.account.AccountServices
import com.martonegyed.data.remote.account.ProfileRemote
import com.martonegyed.data.remote.account.ProfileRules
import com.martonegyed.data.remote.account.AccountProfile
import io.github.jan.supabase.postgrest.exception.PostgrestRestException
import com.martonegyed.domain.model.LibraryOwner
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.OtpType
import io.github.jan.supabase.auth.providers.builtin.Email
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

enum class AccountPage { CLOSED, SIGN_IN, SIGN_UP, VERIFY, RESET, RESET_CONFIRM, CHOICE, RESTORING, RESTORE_ERROR, PROFILE_SETUP, PROFILE_ERROR, PROFILE_SETTINGS, DELETION_RECOVERY, DELETED_ON_ANOTHER_DEVICE, SAVED_LIBRARIES }

private val deletionPages = setOf(AccountPage.DELETION_RECOVERY, AccountPage.DELETED_ON_ANOTHER_DEVICE)

data class AccountUiState(
    val page: AccountPage = AccountPage.CLOSED,
    val busy: Boolean = false,
    val message: String? = null,
    val email: String = "",
    val owner: LibraryOwner.Account? = null,
    val conflict: GuestMergeConflict? = null,
    val guestRemovalConflict: GuestRemovalConflict? = null,
    val guestIdentityConflict: GuestIdentityConflict? = null,
    val guestReviewItems: List<GuestReviewConflict>? = null,
    val guestReviewTotal: Int = 0,
    val pendingGuestIdentity: Boolean = false,
    val guestSeparateFilm: GuestSeparateFilm? = null,
    val guestSeparateExisting: Boolean = false,
    val profile: AccountProfile? = null,
    val profileDeferred: Boolean = false,
    val profileSessionRequired: Boolean = false,
    val revisitingGuest: Boolean = false,
    val localOnly: Boolean = false,
    val deletionDialog: Boolean = false,
    val deletionPending: Long = 0,
    val deletionConfirmed: Boolean = false,
    val deletionAvailable: Boolean = false,
    val savedLibraries: List<SavedLibrary> = emptyList(),
    val pendingGuestImport: Boolean = false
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
    internal val libraryState get() = libraries.state
    private val mutableSavedMergePreview = MutableStateFlow<BackupStagedPreview?>(null)
    internal val savedMergePreview = mutableSavedMergePreview.asStateFlow()
    val configured get() = services.isConfigured
    private var profileWatcher: Job? = null
    private var deletionWatcher: Job? = null
    private val deletionIntents = AccountDeletionIntentStore(services.storage)
    private val deletionDevices = AccountDeletionDeviceStore(services.storage)
    private val savedLibraries = SavedLibraryStore(services.storage)
    private val deletionFinalizer = AccountDeletionFinalizer(services.storage, libraries::suspendLibrary,
        libraries::openDeletedAccountCopy, libraries::discardAccountLibrary, {
            if (configured) services.client.auth.clearSession() else services.sessions.deleteSession()
        }, libraries::openGuestAfterAccountDeletion)
    private val deletionCoordinator = AccountDeletionCoordinator(deletionIntents,
        { owner, password, secret -> AccountDeletionRemote(services.client, owner.userId).delete(password, secret) },
        deletionFinalizer::finish,
        { owner, secret ->
            if (configured) AccountDeletionRemote(services.client, owner.userId).status(secret)
            else AccountDeletionStatus.UNKNOWN
        })
    internal var guestSeparateFilmLookup: suspend (Int) -> GuestSeparateFilm? = ::lookupGuestSeparateFilm
    internal var profileNotifications: suspend (String, () -> Unit) -> Unit = { ownerId, wake ->
        watchProfileSetupNotifications(services.client, ownerId, wake)
    }

    fun show() {
        if (mutable.value.page in deletionPages || mutable.value.deletionDialog) return
        if (mutable.value.profileDeferred) { finishDeferredProfile(); return }
        if (mutable.value.owner == null) page(AccountPage.SIGN_IN)
    }
    fun page(page: AccountPage) {
        if (!mutable.value.busy && !mutable.value.deletionDialog &&
            mutable.value.page !in deletionPages &&
            mutable.value.page !in setOf(AccountPage.CHOICE, AccountPage.RESTORE_ERROR, AccountPage.PROFILE_SETUP, AccountPage.PROFILE_ERROR)) {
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
            catch (error: GuestRemovalConflict) { mutable.value = mutable.value.copy(guestRemovalConflict = error) }
            catch (error: GuestIdentityConflict) { mutable.value = mutable.value.copy(message = "${error.film}: movie identifiers disagree. Your libraries were not changed. Keep them separate and correct the identifiers before merging.") }
            catch (_: SecureStorageException) { mutable.value = mutable.value.copy(message = "Secure storage is unavailable. Your libraries have not been deleted. Please retry.") }
            catch (error: Exception) {
                mutable.value = mutable.value.copy(message = when (mutable.value.page) {
                    AccountPage.CHOICE -> "Could not merge your libraries. No merge changes were saved. Retry or keep them separate."
                    AccountPage.SAVED_LIBRARIES -> "Could not open or prepare the selected library. Your saved data is still on this device."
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
        deletionWatcher?.cancelAndJoin()
        val route = services.storage.read("route")
        val deletion = deletionIntents.read()
        if (deletion != null) {
            libraries.suspendLibrary()
            mutable.value = AccountUiState(page = AccountPage.DELETION_RECOVERY, owner = deletion.owner,
                deletionConfirmed = deletion.serverConfirmed, busy = true, localOnly = true)
            if (!deletion.serverConfirmed && deletion.keepLocalCopy && route == "local-copy:${deletion.owner.userId}") {
                retainUnconfirmedLibrary(deletion.owner)
                return@action
            }
            if (configured && !deletion.serverConfirmed) {
                val session = services.sessions.loadSession()
                if (session?.user?.id == deletion.owner.userId) {
                    services.client.auth.importSession(session, autoRefresh = false)
                    mutable.value = mutable.value.copy(email = session.user?.email.orEmpty())
                }
            }
            handleDeletion(deletionCoordinator.recover(deletion.owner))
            return@action
        }
        if (route?.startsWith("local-copy:") == true) {
            val formerOwner = LibraryOwner.Account(route.removePrefix("local-copy:"))
            if (configured) services.client.auth.clearSession()
            libraries.openDeletedAccountCopy(formerOwner.userId)
            savedLibraries.remember(LibraryOwner.LocalCopy(formerOwner.userId))
            mutable.value = AccountUiState(busy = true)
            return@action
        }
        if (!configured) {
            libraries.openGuest()
            mutable.value = AccountUiState(busy = true)
            return@action
        }
        mutable.value = mutable.value.copy(page = AccountPage.RESTORING)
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
            if (services.storage.read("account-deletion-observed-${owner.userId}") == "yes" ||
                withTimeoutOrNull(3_000.milliseconds) { accountWasDeleted(owner) } == true) {
                showDeletedAccount(owner)
                return@action
            }
            val deferredLibrary = services.storage.read("profile-deferred-${owner.userId}")
            if (deferredLibrary == "yes" || deferredLibrary == "account") {
                if (deferredLibrary == "account") libraries.switchTo(owner, allowSync = false) else libraries.openGuest()
                check(libraries.state.value is LibrarySessionState.Active)
                mutable.value = mutable.value.copy(page = AccountPage.CLOSED, profileDeferred = true,
                    profileSessionRequired = session?.user?.id != owner.userId)
                if (session?.user?.id == owner.userId) watchForCompletedProfile(owner)
            } else if (session?.user?.id == owner.userId) checkProfile(owner)
            else if (services.storage.read("profile-complete-${owner.userId}") == "yes") {
                mutable.value = mutable.value.copy(profileSessionRequired = true)
                enterAccount(owner)
            }
            else mutable.value = mutable.value.copy(page = AccountPage.PROFILE_ERROR,
                profileSessionRequired = true, message = "Sign in again to complete your profile. Your local libraries are still on this device.")
            watchForDeletedAccount(owner)
            if (session?.user?.id == owner.userId) {
                scope.launch {
                    try { services.client.auth.startAutoRefreshForCurrentSession() }
                    catch (error: CancellationException) { throw error }
                    catch (_: Exception) { }
                }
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
        deletionWatcher?.cancelAndJoin()
        val user = requireNotNull(services.client.auth.currentUserOrNull())
        val owner = LibraryOwner.Account(user.id)
        val sameOwner = mutable.value.owner == owner
        mutable.value = mutable.value.copy(page = AccountPage.RESTORING, owner = owner, email = user.email.orEmpty(), localOnly = false,
            profile = if (sameOwner) mutable.value.profile else null, profileDeferred = sameOwner && mutable.value.profileDeferred,
            profileSessionRequired = false, deletionAvailable = false)
        services.storage.write("route", owner.userId)
        services.storage.remove("password-recovery")
        checkProfile(owner)
        watchForDeletedAccount(owner)
    }

    private suspend fun checkProfile(owner: LibraryOwner.Account) {
        libraries.suspendLibrary()
        mutable.value = mutable.value.copy(page = AccountPage.RESTORING)
        val profile = try {
            ProfileRemote(services.client, owner.userId).get()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            val failure = classifyProfileFailure(error)
            mutable.value = mutable.value.copy(profileSessionRequired = failure == ProfileCheckFailure.SESSION)
            if (services.storage.read("profile-complete-${owner.userId}") == "yes") {
                mutable.value = mutable.value.copy(localOnly = true)
                enterAccount(owner)
            } else {
                mutable.value = mutable.value.copy(page = AccountPage.PROFILE_ERROR,
                    message = profileCheckMessage(failure))
            }
            return
        }
        if (profile?.username.isNullOrBlank() || profile?.deletedAt != null) {
            services.storage.remove("profile-complete-${owner.userId}")
            mutable.value = mutable.value.copy(page = AccountPage.PROFILE_SETUP)
            watchForCompletedProfile(owner)
        } else {
            services.storage.write("profile-complete-${owner.userId}", "yes")
            mutable.value = mutable.value.copy(profile = profile, profileSessionRequired = false)
            enterAccount(owner)
        }
    }

    fun retryProfile() = action { checkProfile(requireNotNull(mutable.value.owner)) }

    fun continueInGuest() = continueLocally(false)
    fun continueInAccount() = continueLocally(true)

    private fun continueLocally(useAccount: Boolean) = action {
        val owner = requireNotNull(mutable.value.owner)
        if (!useAccount) services.storage.write("profile-guest-review-${owner.userId}", "yes")
        services.storage.write("profile-deferred-${owner.userId}", if (useAccount) "account" else "yes")
        if (useAccount) libraries.switchTo(owner, allowSync = false) else libraries.openGuest()
        check(libraries.state.value is LibrarySessionState.Active)
        mutable.value = mutable.value.copy(page = AccountPage.CLOSED, profileDeferred = true, message = null)
        if (services.client.auth.currentUserOrNull()?.id == owner.userId) watchForCompletedProfile(owner)
    }

    fun finishDeferredProfile() {
        val state = mutable.value
        if (state.busy || !state.profileDeferred) return
        val owner = state.owner ?: return
        if (state.profileSessionRequired || services.client.auth.currentUserOrNull()?.id != owner.userId) {
            mutable.value = state.copy(page = AccountPage.SIGN_IN, message = "Sign in to finish setting up your account.")
        } else {
            action { checkProfile(owner) }
        }
    }

    private fun watchForCompletedProfile(owner: LibraryOwner.Account) {
        profileWatcher?.cancel()
        profileWatcher = scope.launch {
            coroutineScope {
                val signals = Channel<Unit>(Channel.CONFLATED)
                val subscription = launch {
                    try {
                        profileNotifications(owner.userId) { signals.trySend(Unit) }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                    }
                }
                val fallback = launch {
                    while (true) {
                        delay(30_000.milliseconds)
                        signals.trySend(Unit)
                    }
                }
                try {
                    for (signal in signals) {
                        val idle = mutable.first {
                            it.owner != owner || (it.page != AccountPage.PROFILE_SETUP && !it.profileDeferred) || !it.busy
                        }
                        if ((idle.page != AccountPage.PROFILE_SETUP && !idle.profileDeferred) || idle.owner != owner) break
                        val profile = try {
                            ProfileRemote(services.client, owner.userId).get()
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Exception) {
                            if (classifyProfileFailure(error) == ProfileCheckFailure.SESSION && mutable.value.owner == owner) {
                                mutable.value = mutable.value.copy(profileSessionRequired = true)
                            }
                            continue
                        }
                        if (!profile?.username.isNullOrBlank() && profile?.deletedAt == null) {
                            val current = mutable.first {
                                it.owner != owner || (it.page != AccountPage.PROFILE_SETUP && !it.profileDeferred) || !it.busy
                            }
                            if ((current.page != AccountPage.PROFILE_SETUP && !current.profileDeferred) || current.owner != owner) break
                            action {
                                services.storage.write("profile-complete-${owner.userId}", "yes")
                                mutable.value = mutable.value.copy(profile = profile, profileSessionRequired = false)
                                if (!mutable.value.profileDeferred || mutable.value.page == AccountPage.PROFILE_SETUP) enterAccount(owner)
                            }
                            break
                        }
                    }
                } finally {
                    subscription.cancel()
                    fallback.cancel()
                    signals.close()
                }
            }
        }
    }

    fun createProfile(username: String, avatar: String, visibility: String) = action {
        val owner = requireNotNull(mutable.value.owner)
        if (!ProfileRules.validUsername(username)) {
            mutable.value = mutable.value.copy(message = "Use 3–20 lowercase letters, numbers, underscores or periods. Periods cannot start, end or repeat.")
            return@action
        }
        try {
            val profile = ProfileRemote(services.client, owner.userId).setup(username, avatar, visibility)
            services.storage.write("profile-complete-${owner.userId}", "yes")
            mutable.value = mutable.value.copy(profile = profile)
            enterAccount(owner)
        } catch (error: CancellationException) {
            throw error
        } catch (error: PostgrestRestException) {
            if (recoverCompletedProfile(owner)) return@action
            mutable.value = mutable.value.copy(message = if (error.code == "23505") "That username is already in use. Choose another."
                else "Couldn't save your profile. Check your connection and try again.")
        } catch (_: Exception) {
            if (recoverCompletedProfile(owner)) return@action
            mutable.value = mutable.value.copy(message = "Couldn't save your profile. Check your connection and try again.")
        }
    }

    private suspend fun recoverCompletedProfile(owner: LibraryOwner.Account): Boolean {
        val existing = try {
            ProfileRemote(services.client, owner.userId).get()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            return false
        }
        if (existing?.username.isNullOrBlank() || existing?.deletedAt != null) return false
        if (mutable.value.owner != owner || mutable.value.page != AccountPage.PROFILE_SETUP) return false
        services.storage.write("profile-complete-${owner.userId}", "yes")
        mutable.value = mutable.value.copy(profile = existing)
        enterAccount(owner)
        return true
    }

    fun saveProfileSettings(avatar: String, visibility: String) = action {
        val owner = requireNotNull(mutable.value.owner)
        try {
            val profile = ProfileRemote(services.client, owner.userId).updateSettings(avatar, visibility)
            mutable.value = mutable.value.copy(profile = profile, page = AccountPage.CLOSED, message = "Profile updated.")
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            mutable.value = mutable.value.copy(message = "Couldn't update your profile. Check your connection and try again.")
        }
    }

    private suspend fun enterAccount(owner: LibraryOwner.Account) {
        profileWatcher?.cancel()
        profileWatcher = null
        libraries.suspendLibrary()
        val revisitGuest = services.storage.read("profile-guest-review-${owner.userId}") == "yes"
        val needsChoice = withContext(Dispatchers.Default) {
            val accountDriver = drivers.createDriver(owner)
            try {
                val target = CineGraphDatabase(accountDriver)
                val previousChoice = target.accountSetupQueries.readGuestChoice().executeAsOneOrNull()
                if (!revisitGuest && previousChoice != null) false
                else {
                    val guestDriver = drivers.createDriver(LibraryOwner.Guest)
                    try {
                        val empty = CineGraphDatabase(guestDriver).accountSetupQueries.guestContentCount().executeAsOne() == 0L
                        if (empty && previousChoice == null) target.accountSetupQueries.saveGuestChoice("empty")
                        if (empty) false else if (previousChoice == null) true
                        else GuestLibraryMerge(CineGraphDatabase(guestDriver), target).hasNewGuestWork()
                    } finally { guestDriver.close() }
                }
            } finally { accountDriver.close() }
        }
        if (needsChoice) mutable.value = mutable.value.copy(page = AccountPage.CHOICE, conflict = null, guestRemovalConflict = null, guestIdentityConflict = null, guestReviewItems = null, revisitingGuest = revisitGuest)
        else {
            services.storage.remove("profile-deferred-${owner.userId}")
            services.storage.remove("profile-guest-review-${owner.userId}")
            val pending = withContext(Dispatchers.Default) {
                val driver = drivers.createDriver(owner)
                try { CineGraphDatabase(driver).accountSetupQueries.pendingGuestIdentities().executeAsOne() > 0 }
                finally { driver.close() }
            }
            libraries.switchTo(owner, allowSync = !mutable.value.profileSessionRequired)
            mutable.value = mutable.value.copy(page = AccountPage.CLOSED, profileDeferred = false, pendingGuestIdentity = pending)
        }
    }

    fun choose(merge: Boolean) = action { performChoice(merge) }

    private suspend fun performChoice(merge: Boolean) {
        val owner = requireNotNull(mutable.value.owner)
        val allowRepeat = services.storage.read("profile-guest-review-${owner.userId}") == "yes"
        val reviews = withContext(Dispatchers.Default) {
            val targetDriver = drivers.createDriver(owner)
            try {
                val target = CineGraphDatabase(targetDriver)
                if (merge) {
                    val guestDriver = drivers.createDriver(LibraryOwner.Guest)
                    try {
                        val merger = GuestLibraryMerge(CineGraphDatabase(guestDriver), target)
                        val pending = merger.preview(allowRepeat)
                        if (pending.isEmpty()) merger.merge(allowRepeat = allowRepeat)
                        pending
                    }
                    finally { guestDriver.close() }
                } else {
                    val guestDriver = drivers.createDriver(LibraryOwner.Guest)
                    try { GuestLibraryMerge(CineGraphDatabase(guestDriver), target).keepSeparate() }
                    finally { guestDriver.close() }
                    emptyList<GuestReviewConflict>()
                }
            } finally { targetDriver.close() }
        }
        if (reviews.isNotEmpty()) {
            mutable.value = mutable.value.copy(guestReviewItems = reviews, guestReviewTotal = reviews.size, conflict = null,
                guestRemovalConflict = null, guestIdentityConflict = null)
            return
        }
        services.storage.remove("profile-deferred-${owner.userId}")
        val pendingIdentity = withContext(Dispatchers.Default) {
            val driver = drivers.createDriver(owner)
            try { CineGraphDatabase(driver).accountSetupQueries.pendingGuestIdentities().executeAsOne() > 0 }
            finally { driver.close() }
        }
        services.storage.remove("profile-guest-review-${owner.userId}")
        libraries.switchTo(owner, allowSync = !mutable.value.profileSessionRequired)
        mutable.value = mutable.value.copy(page = AccountPage.CLOSED, conflict = null, guestRemovalConflict = null, guestIdentityConflict = null,
            guestReviewItems = null, profileDeferred = false, revisitingGuest = false, pendingGuestIdentity = pendingIdentity)
    }

    fun resolveConflict(useGuest: Boolean) {
        val conflict = mutable.value.conflict ?: return
        saveGuestDecision(conflict, useGuest)
    }

    fun resolveGuestRemoval(useGuest: Boolean) {
        val conflict = mutable.value.guestRemovalConflict ?: return
        saveGuestDecision(conflict, useGuest)
    }

    fun selectGuestReview(conflict: GuestReviewConflict) {
        if (mutable.value.busy || mutable.value.guestReviewItems?.contains(conflict) != true) return
        mutable.value = mutable.value.copy(conflict = conflict as? GuestMergeConflict,
            guestRemovalConflict = conflict as? GuestRemovalConflict, guestIdentityConflict = conflict as? GuestIdentityConflict,
            guestSeparateFilm = null, guestSeparateExisting = false)
    }

    fun backToGuestReviews() {
        if (!mutable.value.busy) mutable.value = mutable.value.copy(conflict = null, guestRemovalConflict = null, guestIdentityConflict = null)
    }

    fun reviewPendingGuestIdentities() = action {
        val owner = requireNotNull(mutable.value.owner)
        services.storage.write("profile-guest-review-${owner.userId}", "yes")
        libraries.suspendLibrary()
        mutable.value = mutable.value.copy(page = AccountPage.CHOICE, revisitingGuest = true,
            guestReviewItems = null, guestIdentityConflict = null, guestRemovalConflict = null, conflict = null)
    }

    fun excludeIdentityConflict() {
        val conflict = mutable.value.guestIdentityConflict ?: return
        saveGuestDecision(conflict, false)
    }

    fun copyGuestIdentityLog() {
        val conflict = mutable.value.guestIdentityConflict ?: return
        if (conflict.canCopyLog) saveGuestDecision(conflict, true)
    }

    fun selectAccountFilmForGuest(stableId: String) {
        val conflict = mutable.value.guestIdentityConflict ?: return
        if (conflict.candidates.none { it.stableId == stableId }) return
        saveGuestDecisions(mapOf(conflict.key to GuestReviewDecision(true, guestReviewContext(conflict), stableId)),
            conflict.guestRevision, conflict.accountRevision)
    }

    fun lookupSeparateGuestFilm(input: String) = action {
        val conflict = mutable.value.guestIdentityConflict
        if (conflict == null || !conflict.canCreateSeparateFilm) return@action
        val value = input.trim()
        val id = value.toIntOrNull() ?: Regex("^https?://(?:www\\.)?themoviedb\\.org/movie/(\\d+)(?:[-/?#].*)?$", RegexOption.IGNORE_CASE)
            .matchEntire(value)?.groupValues?.get(1)?.toIntOrNull()
        if (id == null || id <= 0) {
            mutable.value = mutable.value.copy(guestSeparateFilm = null, message = "Enter a valid TMDB movie URL or ID.")
            return@action
        }
        val film = guestSeparateFilmLookup(id)
        if (film == null) {
            mutable.value = mutable.value.copy(guestSeparateFilm = null, message = "Could not verify that TMDB movie. Check the ID and connection, then try again.")
            return@action
        }
        val owner = requireNotNull(mutable.value.owner)
        val duplicates = withContext(Dispatchers.Default) {
            val driver = drivers.createDriver(owner)
            try { CineGraphDatabase(driver).accountSetupQueries.matchingSeparateMovie(film.tmdbId.toString(), film.imdbId).executeAsList() }
            finally { driver.close() }
        }
        val existing = duplicates.singleOrNull()?.takeIf { it.tmdbId == film.tmdbId.toString() &&
            (film.imdbId == null || it.imdbId == null || it.imdbId == film.imdbId) }
        mutable.value = if (duplicates.isNotEmpty() && existing == null) mutable.value.copy(guestSeparateFilm = null,
            guestSeparateExisting = false, message = "This TMDB or IMDb identity conflicts with account records. Review those identities before creating a separate film.")
        else mutable.value.copy(guestSeparateFilm = film, guestSeparateExisting = existing != null, message = null)
    }

    fun clearSeparateGuestFilm() {
        if (!mutable.value.busy) mutable.value = mutable.value.copy(guestSeparateFilm = null, guestSeparateExisting = false)
    }

    fun createSeparateGuestFilm() {
        val conflict = mutable.value.guestIdentityConflict ?: return
        val film = mutable.value.guestSeparateFilm ?: return
        if (!conflict.canCreateSeparateFilm) return
        val payload = (if (mutable.value.guestSeparateExisting) "verified:" else "separate:") + Json.encodeToString(film)
        saveGuestDecisions(mapOf(conflict.key to GuestReviewDecision(true, guestReviewContext(conflict), payload)),
            conflict.guestRevision, conflict.accountRevision)
    }

    fun keepAccountForAllGuestReviews() {
        val items = mutable.value.guestReviewItems.orEmpty()
        if (items.isNotEmpty()) saveGuestDecisions(items.associate { it.key to GuestReviewDecision(false, guestReviewContext(it)) }, items.first().guestRevision, items.first().accountRevision)
    }

    private fun saveGuestDecision(item: GuestReviewConflict, useGuest: Boolean) =
        saveGuestDecisions(mapOf(item.key to GuestReviewDecision(useGuest, guestReviewContext(item))), item.guestRevision, item.accountRevision)

    private fun saveGuestDecisions(choices: Map<String, GuestReviewDecision>, guestRevision: Long, accountRevision: Long) = action {
        val owner = requireNotNull(mutable.value.owner)
        val saved = withContext(Dispatchers.Default) {
            val targetDriver = drivers.createDriver(owner)
            try {
                val guestDriver = drivers.createDriver(LibraryOwner.Guest)
                try { GuestLibraryMerge(CineGraphDatabase(guestDriver), CineGraphDatabase(targetDriver)).saveDecisions(choices, guestRevision, accountRevision) }
                finally { guestDriver.close() }
            } finally { targetDriver.close() }
        }
        mutable.value = mutable.value.copy(conflict = null, guestRemovalConflict = null, guestIdentityConflict = null)
        if (saved) mutable.value = mutable.value.copy(guestReviewItems = mutable.value.guestReviewItems.orEmpty().filterNot { it.key in choices })
        else performChoice(true)
    }

    fun signInAgain() {
        if (!mutable.value.busy && mutable.value.page !in deletionPages) {
            mutable.value = mutable.value.copy(page = AccountPage.SIGN_IN, message = "Sign in again to continue. Your local data remains on this device.")
        }
    }

    suspend fun refreshAccountDeletionAvailability() {
        val owner = mutable.value.owner ?: return
        if (!configured || mutable.value.page != AccountPage.CLOSED || mutable.value.profileSessionRequired) return
        val available = AccountDeletionRemote(services.client, owner.userId).available()
        if (mutable.value.owner == owner && mutable.value.page == AccountPage.CLOSED && !mutable.value.deletionDialog) {
            mutable.value = mutable.value.copy(deletionAvailable = available)
        }
    }

    fun prepareAccountDeletion() = action {
        val owner = requireNotNull(mutable.value.owner)
        if (!AccountDeletionRemote(services.client, owner.userId).available()) {
            mutable.value = mutable.value.copy(deletionAvailable = false,
                message = "Account deletion is currently unavailable. Try again later.")
            return@action
        }
        profileWatcher?.cancel()
        libraries.suspendLibrary()
        val pending = withContext(Dispatchers.Default) {
            val driver = drivers.createDriver(owner)
            try { CineGraphDatabase(driver).accountSetupQueries.accountDeletionPendingWork().executeAsOne() }
            finally { driver.close() }
        }
        libraries.switchTo(owner, allowSync = false)
        check(libraries.state.value is LibrarySessionState.Active)
        mutable.value = mutable.value.copy(deletionDialog = true, deletionPending = pending)
    }

    fun cancelAccountDeletion() = action {
        val owner = requireNotNull(mutable.value.owner)
        if (deletionIntents.read() != null) {
            handleDeletion(deletionCoordinator.recover(owner))
            return@action
        }
        libraries.switchTo(owner, allowSync = !mutable.value.profileSessionRequired)
        mutable.value = mutable.value.copy(deletionDialog = false, message = null)
    }

    fun deleteAccount(password: String, keepCopy: Boolean) = action {
        val owner = requireNotNull(mutable.value.owner)
        check(mutable.value.deletionDialog)
        handleDeletion(deletionCoordinator.start(owner, keepCopy, password))
    }

    fun checkAccountDeletion() = action {
        val owner = requireNotNull(mutable.value.owner)
        handleDeletion(deletionCoordinator.recover(owner))
    }

    fun keepLibraryAfterUncertainDeletion() = action {
        val owner = requireNotNull(mutable.value.owner)
        check(mutable.value.page == AccountPage.DELETION_RECOVERY && !mutable.value.deletionConfirmed)
        retainUnconfirmedLibrary(owner)
    }

    private suspend fun retainUnconfirmedLibrary(owner: LibraryOwner.Account) {
        deletionIntents.retainUnconfirmedCopy(owner)
        deletionFinalizer.keepUnconfirmedCopy(owner)
        deletionIntents.clear(owner)
        showRetainedLibraryChoices()
    }

    private fun watchForDeletedAccount(owner: LibraryOwner.Account) {
        deletionWatcher?.cancel()
        deletionWatcher = scope.launch {
            val remote = AccountDeletionRemote(services.client, owner.userId)
            var nextRegistrationAttempt = 0L
            while (mutable.value.owner == owner) {
                val now = Clock.System.now().toEpochMilliseconds()
                val current = mutable.value
                if (current.page in deletionPages) break
                if (!current.deletionDialog && now >= nextRegistrationAttempt &&
                    services.client.auth.currentUserOrNull()?.id == owner.userId) {
                    nextRegistrationAttempt = now + 15.minutes.inWholeMilliseconds
                    withTimeoutOrNull(8_000.milliseconds) { registerDeletionDeviceIfDue(owner, remote, now) }
                }
                delay(60_000.milliseconds)
                val state = mutable.value
                if (state.owner != owner || state.page in deletionPages) break
                if (state.busy || state.deletionDialog || !accountWasDeleted(owner, remote)) continue
                action {
                    if (mutable.value.owner == owner && mutable.value.page !in deletionPages && !mutable.value.deletionDialog) {
                        showDeletedAccount(owner)
                    }
                }
            }
        }
    }

    private suspend fun accountWasDeleted(
        owner: LibraryOwner.Account,
        remote: AccountDeletionRemote = AccountDeletionRemote(services.client, owner.userId)
    ): Boolean = when (remote.sessionAccountStatus()) {
        AccountDeletionStatus.DELETED -> true
        AccountDeletionStatus.NOT_DELETED -> false
        AccountDeletionStatus.UNKNOWN -> readDeletionDevice(owner)?.let {
            remote.deviceStatus(it.secret) == AccountDeletionStatus.DELETED
        } ?: false
    }

    private suspend fun readDeletionDevice(owner: LibraryOwner.Account): AccountDeletionDeviceStore.Credential? =
        try { deletionDevices.read(owner) } catch (_: SecureStorageException) { null }

    private suspend fun registerDeletionDeviceIfDue(
        owner: LibraryOwner.Account,
        remote: AccountDeletionRemote,
        now: Long
    ) {
        try {
            val credential = deletionDevices.read(owner) ?: deletionDevices.create(owner)
            if (now >= credential.renewAfter && remote.registerDevice(credential.secret)) {
                deletionDevices.save(owner, credential.secret, now + 7.days.inWholeMilliseconds)
            }
        } catch (_: SecureStorageException) {
            return
        }
    }

    private suspend fun showDeletedAccount(owner: LibraryOwner.Account) {
        profileWatcher?.cancel()
        deletionWatcher?.cancel()
        libraries.suspendLibrary()
        mutable.value = AccountUiState(page = AccountPage.DELETED_ON_ANOTHER_DEVICE, owner = owner,
            deletionConfirmed = true, busy = true, localOnly = true)
        services.storage.write("account-deletion-observed-${owner.userId}", "yes")
    }

    fun finishDeletionOnThisDevice(keepCopy: Boolean) = action {
        val owner = requireNotNull(mutable.value.owner)
        check(mutable.value.page == AccountPage.DELETED_ON_ANOTHER_DEVICE)
        deletionIntents.beginConfirmed(owner, keepCopy)
        handleDeletion(deletionCoordinator.finishConfirmed(owner))
    }

    fun retryAccountDeletion(password: String, email: String = "") = action(AuthAction.SIGN_IN) {
        val owner = requireNotNull(mutable.value.owner)
        if (!configured) {
            handleDeletion(deletionCoordinator.recover(owner))
            return@action
        }
        handleDeletion(deletionCoordinator.retryUncertain(owner, password) {
            if (email.isBlank()) return@retryUncertain services.client.auth.currentUserOrNull()?.id == owner.userId
            services.client.auth.signInWith(Email) { this.email = email.trim(); this.password = password }
            if (services.client.auth.currentUserOrNull()?.id == owner.userId) true
            else {
                services.client.auth.clearSession()
                false
            }
        })
    }

    private suspend fun handleDeletion(result: AccountDeletionProgress) {
        when (result) {
            AccountDeletionProgress.Complete -> {
                if ((libraryState.value as? LibrarySessionState.Active)?.runtime?.owner is LibraryOwner.LocalCopy) {
                    showRetainedLibraryChoices()
                } else mutable.value = AccountUiState(busy = true)
            }
            AccountDeletionProgress.InvalidPassword -> mutable.value = mutable.value.copy(message = "Incorrect password. Try again.")
            AccountDeletionProgress.SignInRequired -> mutable.value = mutable.value.copy(
                message = if (mutable.value.page == AccountPage.DELETION_RECOVERY) "Enter the email and password for the original account to retry."
                else "Sign in again before deleting your account.")
            AccountDeletionProgress.RateLimited -> mutable.value = mutable.value.copy(message = "Too many attempts. Wait and try again.")
            AccountDeletionProgress.NeedsRecovery, AccountDeletionProgress.AccountStillExists -> {
                val intent = requireNotNull(deletionIntents.read())
                mutable.value = mutable.value.copy(page = AccountPage.DELETION_RECOVERY, deletionDialog = false,
                    deletionConfirmed = intent.serverConfirmed,
                    message = when {
                        intent.serverConfirmed -> "Deletion was confirmed. Finish the local cleanup."
                        result == AccountDeletionProgress.AccountStillExists -> "The account was still present when checked. You can retry deletion with your password."
                        else -> "Deletion could not be confirmed. Your local data is kept and sync remains paused."
                    })
            }
        }
    }

    private suspend fun showRetainedLibraryChoices() {
        mutableSavedMergePreview.value = null
        mutable.value = AccountUiState(page = AccountPage.SAVED_LIBRARIES, busy = true,
            savedLibraries = savedLibraries.read())
    }

    fun showSavedLibraries() = action {
        if (mutable.value.owner != null || mutable.value.page !in setOf(AccountPage.CLOSED, AccountPage.SIGN_IN, AccountPage.SIGN_UP)) return@action
        mutableSavedMergePreview.value = null
        val hasPendingImport = (libraryState.value as? LibrarySessionState.Active)?.runtime?.owner == LibraryOwner.Guest &&
            hasStagedGuestImport()
        mutable.value = mutable.value.copy(page = AccountPage.SAVED_LIBRARIES, savedLibraries = savedLibraries.read(),
            pendingGuestImport = hasPendingImport)
    }

    fun openLocalLibrary(owner: LibraryOwner) = action {
        if (mutable.value.owner != null || mutable.value.page != AccountPage.SAVED_LIBRARIES) return@action
        val route = when (owner) {
            LibraryOwner.Guest -> "guest"
            is LibraryOwner.LocalCopy -> {
                check(savedLibraries.contains(owner))
                "local-copy:${owner.formerUserId}"
            }
            is LibraryOwner.Account -> error("Account libraries require sign-in")
        }
        switchLocalLibrary(owner, route)
        mutable.value = AccountUiState(busy = true)
    }

    fun previewSavedLibraryMerge(source: LibraryOwner.LocalCopy) = action {
        if (mutable.value.page != AccountPage.SAVED_LIBRARIES || mutable.value.owner != null) return@action
        check(savedLibraries.contains(source))
        mutableSavedMergePreview.value = null
        switchLocalLibrary(LibraryOwner.Guest, "guest")
        if (hasStagedGuestImport()) {
            mutable.value = mutable.value.copy(pendingGuestImport = true)
            return@action
        }
        mutableSavedMergePreview.value = libraries.stageSavedLibraryIntoGuest(source)
        mutable.value = mutable.value.copy(pendingGuestImport = true)
    }

    fun discardPendingGuestImport() = action {
        if (mutable.value.page != AccountPage.SAVED_LIBRARIES || !mutable.value.pendingGuestImport ||
            mutable.value.owner != null) return@action
        libraries.withBackupSyncHandoff(LibraryOwner.Guest) { BackupMergeStaging(it).discard() }
        mutableSavedMergePreview.value = null
        mutable.value = mutable.value.copy(pendingGuestImport = false)
    }

    fun refreshPendingGuestImport() = action {
        if (mutable.value.page != AccountPage.SAVED_LIBRARIES || !mutable.value.pendingGuestImport ||
            (libraryState.value as? LibrarySessionState.Active)?.runtime?.owner != LibraryOwner.Guest) return@action
        if (!hasStagedGuestImport()) {
            mutableSavedMergePreview.value = null
            mutable.value = mutable.value.copy(pendingGuestImport = false)
        }
    }

    fun removeSavedLibrary(owner: LibraryOwner.LocalCopy) = action {
        if (mutable.value.page != AccountPage.SAVED_LIBRARIES || mutable.value.owner != null ||
            !savedLibraries.contains(owner)) return@action
        if ((libraryState.value as? LibrarySessionState.Active)?.runtime?.owner == owner) {
            switchLocalLibrary(LibraryOwner.Guest, "guest")
            mutable.value = mutable.value.copy(pendingGuestImport = hasStagedGuestImport())
        }
        try {
            withContext(NonCancellable) {
                libraries.removeInactiveSavedLibrary(owner)
                savedLibraries.remove(owner)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            mutable.value = mutable.value.copy(message = "Could not finish removing the saved library. Please retry.")
        }
        mutable.value = mutable.value.copy(savedLibraries = savedLibraries.read())
    }

    private suspend fun hasStagedGuestImport() = libraries.withBackupSyncHandoff(LibraryOwner.Guest) {
        it.backupMergeQueries.session().executeAsOneOrNull() != null
    }

    private suspend fun switchLocalLibrary(owner: LibraryOwner, route: String) {
        if ((libraryState.value as? LibrarySessionState.Active)?.runtime?.owner != owner) {
            libraries.switchTo(owner, allowSync = false)
            check((libraryState.value as? LibrarySessionState.Active)?.runtime?.owner == owner)
        }
        services.storage.write("route", route)
    }

    fun signOut() = action {
        if (mutable.value.page in deletionPages || mutable.value.deletionDialog) return@action
        leaveAccount()
        libraries.openGuest()
        mutable.value = AccountUiState(busy = true)
    }

    private suspend fun leaveAccount() {
        deletionWatcher?.cancelAndJoin()
        profileWatcher?.cancel()
        profileWatcher = null
        val owner = mutable.value.owner
        val credential = owner?.let { readDeletionDevice(it) }
        libraries.suspendLibrary()
        services.storage.write("route", "guest")
        if (owner != null) {
            deletionDevices.clear(owner)
            if (credential != null && configured) withTimeoutOrNull(3_000.milliseconds) {
                AccountDeletionRemote(services.client, owner.userId).revokeDevice(credential.secret)
            }
        }
        withTimeoutOrNull(5_000.milliseconds) {
            try { services.client.auth.signOut() }
            catch (error: CancellationException) { throw error }
            catch (_: Exception) { }
        }
        services.client.auth.clearSession()
        services.storage.remove("password-recovery")
    }

    fun dispose() { scope.cancel() }
}
