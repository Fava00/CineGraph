package com.martonegyed.presentation.account

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Person
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.martonegyed.core.ui.CineGraphTheme

@Composable
fun AccountPanel(flow: AccountFlow) {
    val state by flow.state.collectAsState()
    val syncWorker by flow.watchlistSync.collectAsState()
    val watchlistStatus = syncWorker?.state?.collectAsState()?.value
    val viewingStatus = syncWorker?.viewings?.state?.collectAsState()?.value
    if (state.page == AccountPage.CLOSED) return
    if (state.page == AccountPage.RESTORING) {
        StartupScreen()
        return
    }
    var email by remember(state.email) { mutableStateOf(state.email) }
    var password by remember(state.page) { mutableStateOf("") }
    var confirmation by remember(state.page) { mutableStateOf("") }
    var code by remember(state.page) { mutableStateOf("") }
    var attemptedSubmit by remember(state.page) { mutableStateOf(false) }
    var showPassword by remember(state.page) { mutableStateOf(false) }
    var confirmSignOut by remember { mutableStateOf(false) }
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
                            val conflict = state.conflict
                            if (conflict != null) {
                                Card {
                                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                        Text(conflict.film, style = MaterialTheme.typography.titleMedium)
                                        Text("Two versions of a log disagree. Choose one to continue. Nothing has been merged yet.")
                                        for ((label, log) in listOf("Account" to conflict.account, "Guest" to conflict.guest)) {
                                            Text("$label: ${log.watchedDate ?: "Viewing date unknown"}\nRating: ${log.rating ?: "Unrated"} · Rated: ${log.ratedDate ?: "Unknown"}\n${log.review.orEmpty()}")
                                        }
                                        OutlinedButton(onClick = { flow.resolveConflict(false) }, enabled = !state.busy) { Text("Keep account version") }
                                        Button(onClick = { flow.resolveConflict(true) }, enabled = !state.busy) { Text("Use guest version") }
                                    }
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
                        AccountPage.RESTORE_ERROR -> {
                            AccountPrimaryButton("Try again", !state.busy, flow::restore)
                            TextButton(onClick = { confirmSignOut = true }, enabled = !state.busy) { Text("Sign out") }
                        }
                        AccountPage.ACCOUNT -> {
                            Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(16.dp)) {
                                Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Icon(Icons.Default.Person, contentDescription = null, tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(28.dp))
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text("Signed-in account", style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Text(state.email.ifBlank { "Saved account on this device" }, style = MaterialTheme.typography.bodyLarge)
                                    }
                                }
                            }
                            syncWorker?.syncPause?.let { SyncPreferencesCard(it) }
                            syncWorker?.let { WatchlistSyncCard(it) }
                            if (state.localOnly) Text("Opened from secure local storage. Offline access does not confirm that your server session is still valid.", style = MaterialTheme.typography.bodySmall)
                            AccountPrimaryButton("Back to library", !state.busy) { flow.page(AccountPage.CLOSED) }
                            OutlinedButton(onClick = { confirmSignOut = true }, enabled = !state.busy,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = RoundedCornerShape(14.dp)) { Text("Sign out on this device") }
                        }
                        else -> {
                            if (!flow.configured) Text("Supabase is not configured for this build. You can continue using Guest.")
                            OutlinedTextField(email, { email = it }, label = { Text("Email") }, singleLine = true,
                                shape = RoundedCornerShape(12.dp),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email), enabled = !state.busy && state.page != AccountPage.RESET_CONFIRM, modifier = Modifier.fillMaxWidth(),
                                isError = attemptedSubmit && !emailValid,
                                supportingText = { if (attemptedSubmit && !emailValid) Text("Enter a valid email address, such as name@example.com.") })
                            if (state.page in setOf(AccountPage.VERIFY, AccountPage.RESET_CONFIRM)) {
                                OutlinedTextField(code, { code = it }, label = { Text("Email code") }, singleLine = true,
                                    shape = RoundedCornerShape(12.dp),
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), enabled = !state.busy, modifier = Modifier.fillMaxWidth(),
                                    isError = attemptedSubmit && code.isBlank(),
                                    supportingText = { if (attemptedSubmit && code.isBlank()) Text("Enter the code from your email.") })
                            }
                            if (state.page in setOf(AccountPage.SIGN_IN, AccountPage.SIGN_UP, AccountPage.RESET_CONFIRM)) {
                                OutlinedTextField(password, { password = it }, label = { Text(if (state.page == AccountPage.RESET_CONFIRM) "New password" else "Password") },
                                    singleLine = true, visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                                    shape = RoundedCornerShape(12.dp),
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                                    trailingIcon = {
                                        IconButton(onClick = { showPassword = !showPassword }, enabled = !state.busy) {
                                            Icon(if (showPassword) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                                                contentDescription = if (showPassword) "Hide passwords" else "Show passwords")
                                        }
                                    },
                                    isError = attemptedSubmit && if (state.page == AccountPage.SIGN_IN) password.isEmpty() else password.length < 8,
                                    supportingText = {
                                        if (state.page != AccountPage.SIGN_IN) Text("Use at least 8 characters.")
                                        else if (attemptedSubmit && password.isEmpty()) Text("Enter your password.")
                                    },
                                    enabled = !state.busy, modifier = Modifier.fillMaxWidth())
                            }
                            if (state.page in setOf(AccountPage.SIGN_UP, AccountPage.RESET_CONFIRM)) {
                                OutlinedTextField(confirmation, { confirmation = it }, label = { Text("Confirm password") }, singleLine = true,
                                    shape = RoundedCornerShape(12.dp),
                                    visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), enabled = !state.busy, modifier = Modifier.fillMaxWidth(),
                                    isError = (attemptedSubmit || confirmation.isNotEmpty()) && password != confirmation,
                                    supportingText = {
                                        if ((attemptedSubmit || confirmation.isNotEmpty()) && password != confirmation) Text("Passwords must match exactly, including spaces and capitalization.")
                                    })
                            }
                            val ready = !state.busy && flow.configured && emailValid
                            when (state.page) {
                                AccountPage.SIGN_IN -> {
                                    TextButton(onClick = { flow.page(AccountPage.RESET) }, enabled = !state.busy,
                                        modifier = Modifier.align(Alignment.End)) { Text("Forgot password?") }
                                    AccountPrimaryButton("Sign in", !state.busy && flow.configured) {
                                        attemptedSubmit = true
                                        if (emailValid && password.isNotEmpty()) {
                                            flow.signIn(email, password); password = ""; attemptedSubmit = false
                                        }
                                    }
                                    OutlinedButton(onClick = { flow.page(AccountPage.SIGN_UP) }, enabled = !state.busy,
                                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shape = RoundedCornerShape(14.dp)) { Text("Create an account") }
                                    TextButton(onClick = { flow.page(AccountPage.VERIFY) }, enabled = !state.busy,
                                        modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("Already signed up? Confirm email") }
                                }
                                AccountPage.SIGN_UP -> AccountPrimaryButton("Create account", !state.busy && flow.configured) {
                                    attemptedSubmit = true
                                    if (emailValid && passwordValid) {
                                        flow.signUp(email, password); password = ""; confirmation = ""; attemptedSubmit = false
                                    }
                                }
                                AccountPage.VERIFY -> {
                                    AccountPrimaryButton("Confirm email", ready && code.isNotBlank()) { flow.verify(email, code); code = "" }
                                    EmailDeliveryHint()
                                    TextButton(onClick = { flow.resend(email) }, enabled = ready,
                                        modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("Resend confirmation code") }
                                }
                                AccountPage.RESET -> AccountPrimaryButton("Send reset code", !state.busy && flow.configured) {
                                    attemptedSubmit = true
                                    if (emailValid) {
                                        flow.requestReset(email)
                                        attemptedSubmit = false
                                    }
                                }
                                AccountPage.RESET_CONFIRM -> {
                                    AccountPrimaryButton("Update password", !state.busy && flow.configured) {
                                        attemptedSubmit = true
                                        if (emailValid && passwordValid && code.isNotBlank()) {
                                            flow.resetPassword(email, code, password); password = ""; confirmation = ""; code = ""; attemptedSubmit = false
                                        }
                                    }
                                    EmailDeliveryHint()
                                    TextButton(onClick = { flow.requestReset(email) }, enabled = ready,
                                        modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("Resend reset code") }
                                    TextButton(onClick = { flow.page(AccountPage.RESET) }, enabled = !state.busy,
                                        modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("Use another email") }
                                }
                                else -> Unit
                            }
                            if (state.page != AccountPage.SIGN_IN) TextButton(onClick = { flow.page(AccountPage.SIGN_IN) }, enabled = !state.busy,
                                modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("Back to sign in") }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                            TextButton(onClick = { flow.page(AccountPage.CLOSED) }, enabled = !state.busy,
                                modifier = Modifier.align(Alignment.CenterHorizontally),
                                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant)) { Text("Continue as Guest") }
                        }
                    }
                }
        }
        if (confirmSignOut) AlertDialog(onDismissRequest = { confirmSignOut = false }, title = { Text("Sign out on this device?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val pending = (watchlistStatus?.pending ?: 0L) + (viewingStatus?.pending ?: 0L)
                    val conflicts = (watchlistStatus?.conflicts?.size ?: 0) + (viewingStatus?.blocked ?: 0L)
                    if (pending > 0 || conflicts > 0) Text("$pending changes pending · $conflicts entries need review")
                    Text("Your account library, pending changes and unresolved conflicts stay on this device. They will not sync while you are signed out. Sign in again to resume; your separate Guest library will open now.")
                    if (pending > 0 && syncWorker != null) TextButton(onClick = {
                        syncWorker?.retry()
                        syncWorker?.viewings?.retry()
                    }) { Text("Sync now") }
                }
            },
            confirmButton = { TextButton(onClick = { confirmSignOut = false; flow.signOut() }) { Text("Sign out and keep local data") } },
            dismissButton = { TextButton(onClick = { confirmSignOut = false }) { Text("Cancel") } })
    }
}
