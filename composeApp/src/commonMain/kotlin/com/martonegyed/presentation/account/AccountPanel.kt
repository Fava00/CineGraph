package com.martonegyed.presentation.account

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.martonegyed.core.ui.CineGraphTheme
import com.martonegyed.data.remote.account.ProfileRules
import com.martonegyed.data.local.account.GuestIdentityConflict
import com.martonegyed.data.local.account.GuestFilmCandidate
import com.martonegyed.data.local.account.GuestMergeConflict
import com.martonegyed.data.local.account.GuestRemovalConflict
import com.martonegyed.data.local.account.SavedLibrary
import com.martonegyed.domain.model.LibraryOwner
import com.martonegyed.presentation.screens.import.BackupRestoreDialogs
import com.martonegyed.presentation.screens.import.BackupRestoreModel
import kotlin.random.Random

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AccountPanel(flow: AccountFlow, onOpenData: (() -> Unit)? = null) {
    val state by flow.state.collectAsState()
    if (state.page == AccountPage.CLOSED) {
        if (state.deletionDialog) AccountDeletionDialog(state.busy, state.message, state.deletionPending, flow::cancelAccountDeletion, flow::deleteAccount)
        return
    }
    if (state.page == AccountPage.RESTORING) {
        StartupScreen()
        return
    }
    val session by flow.libraryState.collectAsState()
    val activeRuntime = (session as? LibrarySessionState.Active)?.runtime
    val activeLibrary = activeRuntime?.owner
    val mergePreview by flow.savedMergePreview.collectAsState()
    var reviewModel by remember(state.page, activeRuntime, state.pendingGuestImport) { mutableStateOf<BackupRestoreModel?>(null) }
    var reviewOpen by remember(state.page, activeRuntime, state.pendingGuestImport) { mutableStateOf(false) }
    var email by remember(state.email) { mutableStateOf(state.email) }
    var password by remember(state.page) { mutableStateOf("") }
    var confirmation by remember(state.page) { mutableStateOf("") }
    var code by remember(state.page) { mutableStateOf("") }
    var attemptedSubmit by remember(state.page) { mutableStateOf(false) }
    var showPassword by remember(state.page) { mutableStateOf(false) }
    var confirmSignOut by remember { mutableStateOf(false) }
    var confirmCachedLibraryDiscard by remember(state.page) { mutableStateOf(false) }
    var confirmGuestImportDiscard by remember(state.page) { mutableStateOf(false) }
    var savedLibraryToRemove by remember(state.page) { mutableStateOf<SavedLibrary?>(null) }
    var confirmUncertainKeep by remember(state.page) { mutableStateOf(false) }
    var confirmKeepAccount by remember { mutableStateOf(false) }
    var confirmGuestFilm by remember { mutableStateOf<GuestFilmCandidate?>(null) }
    var confirmGuestLogCopy by remember { mutableStateOf(false) }
    var confirmSeparateFilm by remember { mutableStateOf(false) }
    var separateTmdbInput by remember(state.guestIdentityConflict?.key) { mutableStateOf("") }
    var username by remember(state.owner) { mutableStateOf("") }
    var avatar by remember(state.owner, state.profile, state.page) { mutableStateOf(state.profile?.avatarId ?: "default") }
    var visibility by remember(state.owner, state.profile, state.page) { mutableStateOf(state.profile?.visibility ?: "private") }
    val emailValid = email.trim().let {
        it.count { char -> char == '@' } == 1 && it.none { char -> char.isWhitespace() } &&
            it.substringBefore('@').isNotEmpty() && it.substringAfter('@').let { domain ->
                domain.contains('.') && !domain.startsWith('.') && !domain.endsWith('.')
            }
    }
    val passwordValid = password.length >= 8 && password == confirmation
    CineGraphTheme {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                AccountScaffold(state.page, state.busy, state.message) {
                    when (state.page) {
                        AccountPage.CHOICE -> {
                            AccountNotice("Your guest library stays on this device either way. You can enable watchlist sync after making this choice.")
                            AccountNotice("Merging adds or updates Guest entries. Films and logs deleted in Guest are not deleted from your account.")
                            if (state.revisitingGuest) AccountNotice("New or changed Guest entries can be added. We'll ask when an older entry may have been removed from your account.")
                            val conflict = state.conflict
                            val removal = state.guestRemovalConflict
                            val identity = state.guestIdentityConflict
                            val reviews = state.guestReviewItems
                            if (identity != null) {
                                Card {
                                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                        Text(identity.film, style = MaterialTheme.typography.titleMedium)
                                        Text(identity.detail)
                                        identity.problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                                        Text("Leaving this entry out keeps its Guest data on this device without changing the account film.")
                                        identity.candidates.forEach { candidate ->
                                            OutlinedButton(onClick = { confirmGuestFilm = candidate }, enabled = !state.busy,
                                                modifier = Modifier.fillMaxWidth()) {
                                                Text("${candidate.title} (${candidate.year ?: "unknown year"}) · TMDB ${candidate.tmdbId ?: "—"} · IMDb ${candidate.imdbId ?: "—"}")
                                            }
                                        }
                                        if (identity.canCopyLog) OutlinedButton(onClick = { confirmGuestLogCopy = true }, enabled = !state.busy,
                                            modifier = Modifier.fillMaxWidth()) { Text("Add a separate copy") }
                                        if (identity.canCreateSeparateFilm) {
                                            Text("If this is a different film, find its correct TMDB movie.")
                                            OutlinedTextField(separateTmdbInput, { separateTmdbInput = it; flow.clearSeparateGuestFilm() }, label = { Text("TMDB movie URL or ID") },
                                                singleLine = true, enabled = !state.busy, modifier = Modifier.fillMaxWidth())
                                            OutlinedButton(onClick = { flow.lookupSeparateGuestFilm(separateTmdbInput) }, enabled = !state.busy && separateTmdbInput.isNotBlank()) { Text("Check TMDB movie") }
                                            state.guestSeparateFilm?.let { film ->
                                                Text("${film.title} (${film.year.takeIf { it > 0 } ?: "unknown year"}) · TMDB ${film.tmdbId}")
                                                if (state.guestSeparateExisting) Text("This film already exists in your account.")
                                                Button(onClick = { confirmSeparateFilm = true }, enabled = !state.busy) { Text(if (state.guestSeparateExisting) "Use existing account film" else "Create separate film") }
                                            }
                                        }
                                        Button(onClick = flow::excludeIdentityConflict, enabled = !state.busy) { Text("Leave out of this merge") }
                                        TextButton(onClick = flow::backToGuestReviews, enabled = !state.busy) { Text("Back to reviews") }
                                    }
                                }
                            } else if (removal != null) {
                                Card {
                                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                        Text(removal.film, style = MaterialTheme.typography.titleMedium)
                                        Text(removal.detail)
                                        Text("Nothing has been merged yet. Choose whether to include this Guest entry.")
                                        OutlinedButton(onClick = { flow.resolveGuestRemoval(false) }, enabled = !state.busy) { Text("Leave out") }
                                        Button(onClick = { flow.resolveGuestRemoval(true) }, enabled = !state.busy) { Text("Include from Guest") }
                                        TextButton(onClick = flow::backToGuestReviews, enabled = !state.busy) { Text("Back to reviews") }
                                    }
                                }
                            } else if (conflict != null) {
                                Card {
                                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                        Text(conflict.film, style = MaterialTheme.typography.titleMedium)
                                        Text("Two versions of a log disagree. Choose one to continue. Nothing has been merged yet.")
                                        for ((label, log) in listOf("Account" to conflict.account, "Guest" to conflict.guest)) {
                                            Text("$label: ${log.watchedDate ?: "Viewing date unknown"}\nRating: ${log.rating ?: "Unrated"} · Rated: ${log.ratedDate ?: "Unknown"}\n${log.review.orEmpty()}")
                                        }
                                        OutlinedButton(onClick = { flow.resolveConflict(false) }, enabled = !state.busy) { Text("Keep account version") }
                                        Button(onClick = { flow.resolveConflict(true) }, enabled = !state.busy) { Text("Use guest version") }
                                        TextButton(onClick = flow::backToGuestReviews, enabled = !state.busy) { Text("Back to reviews") }
                                    }
                                }
                            } else if (reviews != null) {
                                Text("${state.guestReviewTotal - reviews.size} of ${state.guestReviewTotal} in this group reviewed", style = MaterialTheme.typography.titleMedium)
                                if (reviews.isNotEmpty()) {
                                    Text("Choose an entry to compare. More questions may appear if a choice reveals additional entries.")
                                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        items(reviews, key = { it.key }) { item ->
                                            Surface(Modifier.fillMaxWidth().clickable(enabled = !state.busy) { flow.selectGuestReview(item) },
                                                shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                                                Column(Modifier.padding(12.dp)) {
                                                    Text(item.film, style = MaterialTheme.typography.titleSmall)
                                                    Text(when (item) {
                                                        is GuestMergeConflict -> "${item.guest.watchedDate ?: "Date unknown"} · Guest ${item.guest.rating ?: "unrated"} · Account ${item.account.rating ?: "unrated"}"
                                                        is GuestRemovalConflict -> item.detail
                                                        is GuestIdentityConflict -> "Film or list identity needs attention"
                                                    }, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                                }
                                            }
                                        }
                                    }
                                    TextButton(onClick = { confirmKeepAccount = true }, enabled = !state.busy) { Text("Keep account for remaining") }
                                } else {
                                    Text("All current entries have a choice. Continue to check for any remaining conflicts and complete the merge.")
                                    AccountPrimaryButton("Continue merge", !state.busy) { flow.choose(true) }
                                }
                            } else {
                                Text("Add your guest films, ratings and logs to this account.", style = MaterialTheme.typography.bodyMedium)
                                AccountPrimaryButton("Merge guest library", !state.busy) { flow.choose(true) }
                            }
                            Text("Or use a separate account library and leave your guest library as it is.", style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            OutlinedButton(onClick = { flow.choose(false) }, enabled = !state.busy,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = RoundedCornerShape(14.dp)) { Text("Keep separate") }
                            TextButton(onClick = { confirmSignOut = true }, enabled = !state.busy) { Text("Sign out and return to Guest") }
                        }
                        AccountPage.PROFILE_SETUP -> {
                            OutlinedTextField(username, { username = it.lowercase() }, label = { Text("Username") },
                                singleLine = true, enabled = !state.busy, modifier = Modifier.fillMaxWidth(),
                                supportingText = { Text("3–20 characters. Usernames can't be changed yet.") })
                            TextButton(onClick = { username = "movie_" + Random.nextInt(100000, 1000000) }, enabled = !state.busy) {
                                Text("Generate username")
                            }
                            Text("Choose an avatar", style = MaterialTheme.typography.titleSmall)
                            ProfileAvatarPicker(avatar, !state.busy) { avatar = it }
                            Text("Profile privacy", style = MaterialTheme.typography.titleSmall)
                            listOf("private" to "Private", "public" to "Public").forEach { (id, label) ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    RadioButton(selected = visibility == id, onClick = { visibility = id }, enabled = !state.busy)
                                    Text(label)
                                }
                            }
                            Text("When community features are available, others can find you and send friend requests. Private profiles hide statistics from non-friends.",
                                style = MaterialTheme.typography.bodySmall)
                            AccountPrimaryButton("Create profile", !state.busy && ProfileRules.validUsername(username)) {
                                flow.createProfile(username, avatar, visibility)
                            }
                            Text("You can keep using the guest library on this device and finish your profile later. Account data stays separate until you choose how to combine it.", style = MaterialTheme.typography.bodySmall)
                            OutlinedButton(onClick = flow::continueInGuest, enabled = !state.busy,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = RoundedCornerShape(14.dp)) { Text("Continue in guest library") }
                            OutlinedButton(onClick = flow::continueInAccount, enabled = !state.busy,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = RoundedCornerShape(14.dp)) { Text("Use cached account library") }
                            Text("The account library shows only data already on this device. Sync stays off until setup is complete.", style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = { confirmSignOut = true }, enabled = !state.busy) { Text("Sign out") }
                        }
                        AccountPage.PROFILE_ERROR -> {
                            AccountPrimaryButton("Try again", !state.busy, flow::retryProfile)
                            if (state.profileSessionRequired) OutlinedButton(onClick = flow::signInAgain, enabled = !state.busy,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = RoundedCornerShape(14.dp)) { Text("Sign in again") }
                            Text("You can use this device's guest library while you wait. Your account library and pending changes remain separate.", style = MaterialTheme.typography.bodySmall)
                            OutlinedButton(onClick = flow::continueInGuest, enabled = !state.busy,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = RoundedCornerShape(14.dp)) { Text("Continue in guest library") }
                            OutlinedButton(onClick = flow::continueInAccount, enabled = !state.busy,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = RoundedCornerShape(14.dp)) { Text("Use cached account library") }
                            Text("The account library shows only data already on this device. Sync stays off until setup is complete.", style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = { confirmSignOut = true }, enabled = !state.busy) { Text("Sign out") }
                        }
                        AccountPage.PROFILE_SETTINGS -> {
                            Text("@${state.profile?.username.orEmpty()}", style = MaterialTheme.typography.titleMedium)
                            Text("Usernames can't be changed yet.", style = MaterialTheme.typography.bodySmall)
                            Text("Choose an avatar", style = MaterialTheme.typography.titleSmall)
                            ProfileAvatarPicker(avatar, !state.busy) { avatar = it }
                            Text("Profile privacy", style = MaterialTheme.typography.titleSmall)
                            listOf("private" to "Private", "public" to "Public").forEach { (id, label) ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    RadioButton(selected = visibility == id, onClick = { visibility = id }, enabled = !state.busy)
                                    Text(label)
                                }
                            }
                            Text("A private profile shares statistics with friends only.", style = MaterialTheme.typography.bodySmall)
                            AccountPrimaryButton("Save changes", !state.busy) { flow.saveProfileSettings(avatar, visibility) }
                            TextButton(onClick = { flow.page(AccountPage.CLOSED) }, enabled = !state.busy) { Text("Cancel") }
                        }
                        AccountPage.RESTORE_ERROR -> {
                            AccountPrimaryButton("Try again", !state.busy, flow::restore)
                            TextButton(onClick = { confirmSignOut = true }, enabled = !state.busy) { Text("Sign out") }
                        }
                        AccountPage.DELETION_RECOVERY -> {
                            AccountPrimaryButton(if (state.deletionConfirmed) "Finish local cleanup" else "Check deletion status",
                                !state.busy, flow::checkAccountDeletion)
                            if (!state.deletionConfirmed && flow.configured) {
                                Text("To retry deletion, use the credentials for the original account.")
                                OutlinedTextField(email, { email = it }, label = { Text("Account email") },
                                    singleLine = true, enabled = !state.busy, modifier = Modifier.fillMaxWidth())
                                OutlinedTextField(password, { password = it }, label = { Text("Password") },
                                    singleLine = true, enabled = !state.busy, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                                OutlinedButton(onClick = {
                                    val value = password
                                    password = ""
                                    flow.retryAccountDeletion(value, email)
                                }, enabled = !state.busy && emailValid && password.isNotEmpty()) { Text("Retry deletion") }
                            }
                            if (!state.deletionConfirmed) {
                                OutlinedButton(onClick = { confirmUncertainKeep = true }, enabled = !state.busy) {
                                    Text("Keep library and sign out")
                                }
                            }
                        }
                        AccountPage.DELETED_ON_ANOTHER_DEVICE -> {
                            AccountPrimaryButton("Keep a local library copy", !state.busy) {
                                flow.finishDeletionOnThisDevice(keepCopy = true)
                            }
                            OutlinedButton(onClick = { confirmCachedLibraryDiscard = true }, enabled = !state.busy) {
                                Text("Remove this device’s account library", color = MaterialTheme.colorScheme.error)
                            }
                        }
                        AccountPage.SAVED_LIBRARIES -> {
                            mergePreview?.let { preview ->
                                Text("Merge into Guest", style = MaterialTheme.typography.titleMedium)
                                Text("${preview.newFilms} new movies · ${preview.existingFilms} matching movies")
                                Text("${preview.newLogs} new logs · ${preview.existingLogs} matching logs")
                                Text("Uncertain matches are held for review. Your saved library stays available.",
                                    style = MaterialTheme.typography.bodySmall)
                            }
                            if (state.pendingGuestImport && state.owner == null) {
                                if (mergePreview == null) {
                                    Text("Guest has a merge or backup awaiting review.", style = MaterialTheme.typography.bodyMedium)
                                }
                                if (activeRuntime != null && activeLibrary == LibraryOwner.Guest) {
                                    AccountPrimaryButton(if (mergePreview == null) "Review pending import" else "Review merge", !state.busy) {
                                        val existing = reviewModel
                                        if (existing == null) reviewModel = activeRuntime.application.koin.get<BackupRestoreModel>()
                                        else existing.refresh()
                                        reviewOpen = true
                                    }
                                }
                                OutlinedButton(
                                    onClick = { confirmGuestImportDiscard = true },
                                    enabled = !state.busy,
                                    modifier = Modifier.fillMaxWidth(),
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                                ) {
                                    Text("Discard pending import")
                                }
                            }
                            LibraryChoiceCard("Guest library", activeLibrary == LibraryOwner.Guest, !state.busy,
                                onOpen = { flow.openLocalLibrary(LibraryOwner.Guest) })
                            state.savedLibraries.forEach { saved ->
                                val canPreview = state.owner == null && !state.pendingGuestImport
                                LibraryChoiceCard("Saved library ${saved.number}", saved.owner == activeLibrary, !state.busy,
                                    onOpen = { flow.openLocalLibrary(saved.owner) },
                                    onPreview = if (canPreview) { { flow.previewSavedLibraryMerge(saved.owner) } } else null,
                                    onRemove = if (state.owner == null) { { savedLibraryToRemove = saved } } else null)
                            }
                            HorizontalDivider()
                            OutlinedButton(onClick = { flow.page(AccountPage.CLOSED) }, enabled = !state.busy,
                                modifier = Modifier.fillMaxWidth()) {
                                Text("Back to current library")
                            }
                        }
                        else -> {
                            val signIn = state.page == AccountPage.SIGN_IN
                            val createAccount = state.page == AccountPage.SIGN_UP
                            val requestReset = state.page == AccountPage.RESET
                            val confirmReset = state.page == AccountPage.RESET_CONFIRM
                            val credentialsPage = signIn || createAccount
                            val canSubmit = !state.busy && flow.configured
                            val emailFocus = remember(state.page) { FocusRequester() }
                            val codeFocus = remember(state.page) { FocusRequester() }
                            val passwordFocus = remember(state.page) { FocusRequester() }
                            val confirmationFocus = remember(state.page) { FocusRequester() }
                            val keyboard = LocalSoftwareKeyboardController.current
                            fun submitAuthForm() {
                                if (!canSubmit || (confirmReset && !emailValid)) return
                                attemptedSubmit = true
                                when {
                                    !emailValid && !confirmReset -> emailFocus.requestFocus()
                                    confirmReset && code.isBlank() -> codeFocus.requestFocus()
                                    !requestReset && (password.isEmpty() || (!signIn && password.length < 8)) -> passwordFocus.requestFocus()
                                    (createAccount || confirmReset) && !passwordValid -> confirmationFocus.requestFocus()
                                    else -> {
                                        keyboard?.hide()
                                        when {
                                            signIn -> flow.signIn(email, password)
                                            createAccount -> flow.signUp(email, password)
                                            requestReset -> flow.requestReset(email)
                                            confirmReset -> {
                                                flow.resetPassword(email, code, password)
                                                code = ""
                                            }
                                        }
                                        password = ""
                                        confirmation = ""
                                        attemptedSubmit = false
                                    }
                                }
                            }
                            if (!flow.configured) Text("Supabase is not configured for this build. You can continue using Guest.")
                            OutlinedTextField(email, { email = it }, label = { Text("Email") }, singleLine = true,
                                shape = RoundedCornerShape(12.dp),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email,
                                    imeAction = when {
                                        credentialsPage -> ImeAction.Next
                                        requestReset -> ImeAction.Done
                                        else -> ImeAction.Default
                                    }),
                                keyboardActions = when {
                                    credentialsPage -> KeyboardActions(onNext = { passwordFocus.requestFocus() })
                                    requestReset -> KeyboardActions(onDone = { submitAuthForm() })
                                    else -> KeyboardActions.Default
                                },
                                enabled = !state.busy && state.page != AccountPage.RESET_CONFIRM,
                                modifier = Modifier.fillMaxWidth().then(if (credentialsPage) {
                                    Modifier.focusRequester(emailFocus).onFieldEnter { passwordFocus.requestFocus() }
                                } else if (requestReset) {
                                    Modifier.focusRequester(emailFocus).onFieldEnter(::submitAuthForm)
                                } else Modifier),
                                isError = attemptedSubmit && !emailValid,
                                supportingText = if (attemptedSubmit && !emailValid) {
                                    { Text("Enter a valid email address, such as name@example.com.") }
                                } else null)
                            if (state.page in setOf(AccountPage.VERIFY, AccountPage.RESET_CONFIRM)) {
                                OutlinedTextField(code, { code = it }, label = { Text("Email code") }, singleLine = true,
                                    shape = RoundedCornerShape(12.dp),
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number,
                                        imeAction = if (confirmReset) ImeAction.Next else ImeAction.Default),
                                    keyboardActions = if (confirmReset) KeyboardActions(onNext = { passwordFocus.requestFocus() }) else KeyboardActions.Default,
                                    enabled = !state.busy,
                                    modifier = Modifier.fillMaxWidth().then(if (confirmReset) {
                                        Modifier.focusRequester(codeFocus).onFieldEnter { passwordFocus.requestFocus() }
                                    } else Modifier),
                                    isError = attemptedSubmit && code.isBlank(),
                                    supportingText = { if (attemptedSubmit && code.isBlank()) Text("Enter the code from your email.") })
                            }
                            if (state.page in setOf(AccountPage.SIGN_IN, AccountPage.SIGN_UP, AccountPage.RESET_CONFIRM)) {
                                Column(Modifier.fillMaxWidth()) {
                                    val passwordLabel = if (state.page == AccountPage.RESET_CONFIRM) "New password" else "Password"
                                    val passwordError = attemptedSubmit && if (signIn) password.isEmpty() else password.length < 8
                                    OutlinedTextField(password, { password = it },
                                        label = { Text(passwordLabel) },
                                        singleLine = true, visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                                        shape = RoundedCornerShape(12.dp),
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = when {
                                            signIn -> ImeAction.Done
                                            createAccount || confirmReset -> ImeAction.Next
                                            else -> ImeAction.Default
                                        }),
                                        keyboardActions = when {
                                            signIn -> KeyboardActions(onDone = { submitAuthForm() })
                                            createAccount || confirmReset -> KeyboardActions(onNext = { confirmationFocus.requestFocus() })
                                            else -> KeyboardActions.Default
                                        },
                                        trailingIcon = {
                                            IconButton(onClick = { showPassword = !showPassword }, enabled = !state.busy) {
                                                Icon(if (showPassword) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                                    contentDescription = if (showPassword) "Hide passwords" else "Show passwords")
                                            }
                                        },
                                        isError = passwordError,
                                        supportingText = when {
                                            !signIn -> { { Text("Use at least 8 characters.") } }
                                            passwordError -> { { Text("Enter your password.") } }
                                            else -> null
                                        },
                                        enabled = !state.busy,
                                        modifier = Modifier.fillMaxWidth().then(if (credentialsPage || confirmReset) {
                                            Modifier.focusRequester(passwordFocus).onFieldEnter {
                                                if (signIn) submitAuthForm() else confirmationFocus.requestFocus()
                                            }
                                        } else Modifier))
                                    if (signIn) {
                                        SignInLink("Forgot password?", !state.busy && flow.configured, { flow.page(AccountPage.RESET) },
                                            emphasized = true, modifier = Modifier.align(Alignment.End))
                                    }
                                }
                            }
                            if (state.page in setOf(AccountPage.SIGN_UP, AccountPage.RESET_CONFIRM)) {
                                OutlinedTextField(confirmation, { confirmation = it }, label = { Text("Confirm password") }, singleLine = true,
                                    shape = RoundedCornerShape(12.dp),
                                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password,
                                        imeAction = ImeAction.Done),
                                    keyboardActions = KeyboardActions(onDone = { submitAuthForm() }),
                                    enabled = !state.busy,
                                    modifier = Modifier.fillMaxWidth().focusRequester(confirmationFocus).onFieldEnter(::submitAuthForm),
                                    isError = (attemptedSubmit || confirmation.isNotEmpty()) && password != confirmation,
                                    supportingText = {
                                        if ((attemptedSubmit || confirmation.isNotEmpty()) && password != confirmation) Text("Passwords must match exactly, including spaces and capitalization.")
                                    })
                            }
                            val ready = !state.busy && flow.configured && emailValid
                            when (state.page) {
                                AccountPage.SIGN_IN -> {
                                    AccountPrimaryButton("Sign in", canSubmit, ::submitAuthForm)
                                    FlowRow(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                                        itemVerticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text("New to CineGraph?", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        SignInLink("Create an account", !state.busy && flow.configured, { flow.page(AccountPage.SIGN_UP) }, emphasized = true)
                                    }
                                }
                                AccountPage.SIGN_UP -> AccountPrimaryButton("Create account", canSubmit, ::submitAuthForm)
                                AccountPage.VERIFY -> {
                                    AccountPrimaryButton("Confirm email", ready && code.isNotBlank()) { flow.verify(email, code); code = "" }
                                    EmailDeliveryHint()
                                    TextButton(onClick = { flow.resend(email) }, enabled = ready,
                                        modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("Resend confirmation code") }
                                }
                                AccountPage.RESET -> AccountPrimaryButton("Send reset code", canSubmit, ::submitAuthForm)
                                AccountPage.RESET_CONFIRM -> {
                                    AccountPrimaryButton("Update password", canSubmit && emailValid, ::submitAuthForm)
                                    EmailDeliveryHint()
                                    TextButton(onClick = { flow.requestReset(email) }, enabled = ready,
                                        modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("Resend reset code") }
                                    TextButton(onClick = { flow.page(AccountPage.RESET) }, enabled = !state.busy,
                                        modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("Use another email") }
                                }
                                else -> Unit
                            }
                            if (signIn || createAccount) {
                                if (createAccount) {
                                    SignInLink("Back to sign in", !state.busy, { flow.page(AccountPage.SIGN_IN) },
                                        modifier = Modifier.align(Alignment.CenterHorizontally))
                                }
                                if (state.owner == null && (activeLibrary == LibraryOwner.Guest || activeLibrary is LibraryOwner.LocalCopy)) {
                                    LocalLibrarySection(activeLibrary, !state.busy, flow::showSavedLibraries) { flow.page(AccountPage.CLOSED) }
                                } else if (activeLibrary != null) {
                                    SignInLink("Back to library", !state.busy, { flow.page(AccountPage.CLOSED) })
                                }
                                if (signIn) {
                                    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)) {
                                        SignInLink("Confirm email", !state.busy && flow.configured, { flow.page(AccountPage.VERIFY) })
                                        if (onOpenData != null) SignInLink("Data & backups", !state.busy, onOpenData)
                                    }
                                }
                            } else {
                                TextButton(onClick = { flow.page(AccountPage.SIGN_IN) }, enabled = !state.busy,
                                    modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("Back to sign in") }
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                                TextButton(onClick = { flow.page(AccountPage.CLOSED) }, enabled = !state.busy,
                                    modifier = Modifier.align(Alignment.CenterHorizontally),
                                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant)) {
                                    Text(if (activeLibrary is LibraryOwner.LocalCopy) "Back to saved library" else "Continue as Guest")
                                }
                            }
                        }
                    }
                }
        }
        if (confirmSignOut) AccountSignOutDialog(flow) { confirmSignOut = false }
    }
    if (state.deletionDialog) AccountDeletionDialog(state.busy, state.message, state.deletionPending, flow::cancelAccountDeletion, flow::deleteAccount)
    reviewModel?.let { model ->
        val reviewState by model.state.collectAsState()
        DisposableEffect(model) { onDispose { model.onDispose() } }
        LaunchedEffect(model, reviewState.staged, reviewState.busy, reviewState.messageIsError) {
            if (!reviewState.staged && !reviewState.busy && !reviewState.messageIsError) {
                reviewOpen = false
                flow.refreshPendingGuestImport()
            }
        }
        if (reviewOpen) {
            if (reviewState.staged || reviewState.busy) {
                BackupRestoreDialogs(model, reviewState) { reviewOpen = false }
            } else if (reviewState.messageIsError) {
                AlertDialog(
                    onDismissRequest = { reviewOpen = false },
                    title = { Text("Couldn’t open pending import") },
                    text = { Text(reviewState.message.orEmpty()) },
                    confirmButton = { TextButton(onClick = model::refresh) { Text("Retry") } },
                    dismissButton = { TextButton(onClick = { reviewOpen = false }) { Text("Close") } }
                )
            }
        }
    }
    savedLibraryToRemove?.let { saved ->
        AlertDialog(
            onDismissRequest = { savedLibraryToRemove = null },
            title = { Text("Remove saved library ${saved.number}?") },
            text = {
                Text("This permanently removes the saved movies, logs, ratings, and reviews in this copy. Guest and any entries already merged into it stay on this device." +
                    if (saved.owner == activeLibrary) " Guest will open after removal." else "")
            },
            confirmButton = {
                Button(
                    onClick = { savedLibraryToRemove = null; flow.removeSavedLibrary(saved.owner) },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError)
                ) { Text("Remove library") }
            },
            dismissButton = { TextButton(onClick = { savedLibraryToRemove = null }) { Text("Cancel") } }
        )
    }
    if (confirmGuestImportDiscard && state.pendingGuestImport) AlertDialog(
        onDismissRequest = { confirmGuestImportDiscard = false },
        title = { Text("Discard pending import?") },
        text = { Text("This clears the preview and any unresolved entries. Changes already added to Guest stay there. Your saved library and any backup file are kept.") },
        confirmButton = {
            Button(
                onClick = {
                    confirmGuestImportDiscard = false
                    flow.discardPendingGuestImport()
                },
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError)
            ) { Text("Discard") }
        },
        dismissButton = { TextButton(onClick = { confirmGuestImportDiscard = false }) { Text("Cancel") } }
    )
    if (confirmUncertainKeep) AlertDialog(
        onDismissRequest = { confirmUncertainKeep = false },
        title = { Text("Keep your library on this device?") },
        text = { Text("You’ll be signed out, and this device will stop checking whether the deletion succeeded. You can still use and export the local library.") },
        confirmButton = { TextButton(onClick = { confirmUncertainKeep = false; flow.keepLibraryAfterUncertainDeletion() }) { Text("Keep and sign out") } },
        dismissButton = { TextButton(onClick = { confirmUncertainKeep = false }) { Text("Cancel") } }
    )
    if (confirmCachedLibraryDiscard) AlertDialog(
        onDismissRequest = { confirmCachedLibraryDiscard = false },
        title = { Text("Remove the local account library?") },
        text = { Text("This permanently removes the account library on this device, including any unsynced changes and pending reviews. Your Guest library stays on this device.") },
        confirmButton = { TextButton(onClick = { confirmCachedLibraryDiscard = false; flow.finishDeletionOnThisDevice(keepCopy = false) }) { Text("Remove library") } },
        dismissButton = { TextButton(onClick = { confirmCachedLibraryDiscard = false }) { Text("Cancel") } }
    )
    if (confirmKeepAccount) AlertDialog(onDismissRequest = { confirmKeepAccount = false },
        title = { Text("Keep account versions?") },
        text = { Text("For the remaining entries shown, keep the account version or leave out the Guest entry. Guest data stays on this device. Further reviews may still be needed.") },
        confirmButton = { TextButton(onClick = { confirmKeepAccount = false; flow.keepAccountForAllGuestReviews() }) { Text("Keep account") } },
        dismissButton = { TextButton(onClick = { confirmKeepAccount = false }) { Text("Cancel") } })
    confirmGuestFilm?.let { candidate ->
        AlertDialog(onDismissRequest = { confirmGuestFilm = null },
            title = { Text("Use this account film?") },
            text = { Text("Add the Guest film’s selected data to ${candidate.title} (${candidate.year ?: "unknown year"}). The account film’s identifiers stay unchanged. Choose this only if both entries are the same film.") },
            confirmButton = { TextButton(onClick = { confirmGuestFilm = null; flow.selectAccountFilmForGuest(candidate.stableId) }) { Text("Use this film") } },
            dismissButton = { TextButton(onClick = { confirmGuestFilm = null }) { Text("Cancel") } })
    }
    if (confirmGuestLogCopy) AlertDialog(onDismissRequest = { confirmGuestLogCopy = false },
        title = { Text("Add a separate log?") },
        text = { Text("This adds a separate copy to the selected film. The log already attached to the other account film stays there, and both entries can sync.") },
        confirmButton = { TextButton(onClick = { confirmGuestLogCopy = false; flow.copyGuestIdentityLog() }) { Text("Add separate copy") } },
        dismissButton = { TextButton(onClick = { confirmGuestLogCopy = false }) { Text("Cancel") } })
    if (confirmSeparateFilm) AlertDialog(onDismissRequest = { confirmSeparateFilm = false },
        title = { Text(if (state.guestSeparateExisting) "Use the existing account film?" else "Create a separate film?") },
        text = { Text(if (state.guestSeparateExisting) "Add the selected Guest data to the existing ${state.guestSeparateFilm?.title.orEmpty()} account film. Its identifiers stay unchanged."
            else "Create a separate account film for ${state.guestSeparateFilm?.title.orEmpty()} using its verified TMDB identity. Guest logs can then be added to it; existing account films and identifiers stay unchanged.") },
        confirmButton = { TextButton(onClick = { confirmSeparateFilm = false; flow.createSeparateGuestFilm() }) { Text(if (state.guestSeparateExisting) "Use existing film" else "Create separate film") } },
        dismissButton = { TextButton(onClick = { confirmSeparateFilm = false }) { Text("Cancel") } })
}

private fun Modifier.onFieldEnter(action: () -> Unit): Modifier = onKeyEvent {
    if (it.type != KeyEventType.KeyDown || (it.key != Key.Enter && it.key != Key.NumPadEnter)) {
        false
    } else {
        action()
        true
    }
}

@Composable
internal fun AccountSignOutDialog(flow: AccountFlow, onDismiss: () -> Unit) {
    val syncWorker = flow.watchlistSync.collectAsState().value
    val watchlistStatus = syncWorker?.state?.collectAsState()?.value
    val viewingStatus = syncWorker?.viewings?.state?.collectAsState()?.value
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Sign out on this device?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val pending = (watchlistStatus?.pending ?: 0L) + (viewingStatus?.pending ?: 0L)
                val conflicts = (watchlistStatus?.conflicts?.size ?: 0) + (viewingStatus?.blocked ?: 0L)
                if (pending > 0 || conflicts > 0) Text("$pending changes pending · $conflicts entries need review")
                Text("Your account library, pending changes and unresolved conflicts stay on this device. Sign in again to resume sync. Your Guest library will open now.")
                if (pending > 0 && syncWorker != null) TextButton(onClick = {
                    syncWorker.retry()
                    syncWorker.viewings?.retry()
                }) { Text("Sync now") }
            }
        },
        confirmButton = { TextButton(onClick = {
            onDismiss()
            flow.signOut()
        }) { Text("Sign out and keep local data") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}
