package com.martonegyed.presentation.account

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.martonegyed.domain.model.LibraryOwner

@Composable
internal fun AccountScaffold(
    page: AccountPage,
    busy: Boolean,
    message: String?,
    content: @Composable ColumnScope.() -> Unit
) {
    BoxWithConstraints(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).imePadding(),
        contentAlignment = Alignment.TopCenter
    ) {
        val wide = maxWidth >= 600.dp
        val credentialsPage = page == AccountPage.SIGN_IN || page == AccountPage.SIGN_UP
        val compactPage = credentialsPage || page in setOf(
            AccountPage.VERIFY, AccountPage.RESET, AccountPage.RESET_CONFIRM, AccountPage.SAVED_LIBRARIES
        )
        val scrollState = remember(page) { ScrollState(0) }
        Column(
            Modifier.widthIn(max = if (compactPage) 480.dp else 520.dp).fillMaxWidth()
                .verticalScroll(scrollState)
                .padding(horizontal = if (wide) 24.dp else 16.dp, vertical = if (wide) 48.dp else if (compactPage) 16.dp else 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(24.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                ) {
                    Icon(
                        Icons.Default.BarChart, contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(12.dp).size(28.dp)
                    )
                }
                Column {
                    Text("CineGraph", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text("Your life in films", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(24.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
            ) {
                Column {
                    Box(Modifier.fillMaxWidth().height(4.dp)) {
                        if (busy) LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = MaterialTheme.colorScheme.surface
                        )
                    }
                    Column(
                        Modifier.padding(if (wide) 28.dp else if (compactPage) 16.dp else 20.dp),
                        verticalArrangement = Arrangement.spacedBy(if (compactPage) 12.dp else 16.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                when (page) {
                                    AccountPage.SIGN_IN -> "Sign in"
                                    AccountPage.SIGN_UP -> "Create your account"
                                    AccountPage.VERIFY -> "Check your inbox"
                                    AccountPage.RESET -> "Forgot your password?"
                                    AccountPage.RESET_CONFIRM -> "Choose a new password"
                                    AccountPage.CHOICE -> "Bring your films with you"
                                    AccountPage.PROFILE_SETUP -> "Create your profile"
                                    AccountPage.PROFILE_SETTINGS -> "Your profile"
                                    AccountPage.PROFILE_ERROR -> "Couldn't check your profile"
                                    AccountPage.DELETION_RECOVERY -> "Account deletion"
                                    AccountPage.DELETED_ON_ANOTHER_DEVICE -> "Account deleted"
                                    AccountPage.SAVED_LIBRARIES -> "Switch library"
                                    AccountPage.RESTORE_ERROR -> "Let’s try again"
                                    else -> "Your account"
                                },
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Bold
                            )
                            if (!credentialsPage && page != AccountPage.SAVED_LIBRARIES) Text(
                                when (page) {
                                    AccountPage.VERIFY -> "Enter the confirmation code from your CineGraph email."
                                    AccountPage.RESET -> "Enter your account email and we’ll send you a reset code."
                                    AccountPage.RESET_CONFIRM -> "Use the code from your email to reset your password."
                                    AccountPage.CHOICE -> "Choose how to use the guest library saved on this device."
                                    AccountPage.PROFILE_SETUP -> "Choose your username and avatar."
                                    AccountPage.PROFILE_SETTINGS -> "Change your avatar and privacy settings."
                                    AccountPage.PROFILE_ERROR -> "Try again or continue with a library saved on this device."
                                    AccountPage.DELETION_RECOVERY -> "Check the result of your deletion request."
                                    AccountPage.DELETED_ON_ANOTHER_DEVICE -> "This account was deleted. Sync has stopped. Choose what to do with the library saved on this device."
                                    AccountPage.RESTORE_ERROR -> "We couldn’t open your account. Your saved libraries are still on this device."
                                    else -> "Manage your session on this device."
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        message?.let { AccountNotice(it) }
                        content()
                    }
                }
            }
        }
    }
}

@Composable
internal fun SignInLink(label: String, enabled: Boolean, onClick: () -> Unit, emphasized: Boolean = false,
    modifier: Modifier = Modifier) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        contentPadding = PaddingValues(horizontal = 4.dp),
        colors = ButtonDefaults.textButtonColors(
            contentColor = if (emphasized) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
        )
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge, textDecoration = TextDecoration.Underline)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LibraryChoiceCard(name: String, current: Boolean, enabled: Boolean, onOpen: () -> Unit,
    onPreview: (() -> Unit)? = null, onRemove: (() -> Unit)? = null) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = if (current) colors.primary.copy(alpha = 0.08f).compositeOver(colors.surfaceContainer) else colors.surfaceContainer,
        border = if (current) BorderStroke(1.dp, colors.primary) else null
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                Text(name, style = MaterialTheme.typography.titleSmall)
                if (current) Text("Current library", style = MaterialTheme.typography.labelSmall,
                    color = colors.primary)
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                FilledTonalButton(onClick = onOpen, enabled = enabled, shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = colors.primary.copy(alpha = 0.18f), contentColor = colors.primary
                    )) {
                    Text(if (current) "Continue" else "Open")
                }
                if (onPreview != null) OutlinedButton(onClick = onPreview, enabled = enabled, shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, if (enabled) colors.secondary else colors.outlineVariant),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.secondary)) {
                    Text("Preview merge into Guest")
                }
                if (onRemove != null) TextButton(
                    onClick = onRemove,
                    enabled = enabled,
                    colors = ButtonDefaults.textButtonColors(contentColor = colors.error)
                ) { Text("Remove") }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LocalLibrarySection(activeLibrary: LibraryOwner, enabled: Boolean, onSwitch: () -> Unit, onContinue: () -> Unit) {
    val saved = activeLibrary is LibraryOwner.LocalCopy
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(12.dp)) {
            Text("On this device", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                itemVerticalAlignment = Alignment.CenterVertically
            ) {
                Text(if (saved) "Saved library" else "Guest library", style = MaterialTheme.typography.titleSmall)
                SwitchLibraryButton(enabled, onSwitch)
            }
            OutlinedButton(
                onClick = onContinue,
                enabled = enabled,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
            ) {
                Text(if (saved) "Continue in saved library" else "Continue as Guest", modifier = Modifier.weight(1f))
                Icon(Icons.Default.ChevronRight, contentDescription = null, modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
internal fun SwitchLibraryButton(enabled: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    OutlinedButton(
        enabled = enabled,
        onClick = onClick,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, colors.onSurfaceVariant.copy(alpha = if (enabled) 0.72f else 0.3f)),
        colors = ButtonDefaults.outlinedButtonColors(containerColor = colors.surface, contentColor = colors.onSurface),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
    ) {
        Text("Switch library", style = MaterialTheme.typography.labelLarge)
        Spacer(Modifier.width(4.dp))
        Icon(Icons.Default.ChevronRight, contentDescription = null, modifier = Modifier.size(16.dp))
    }
}

@Composable
internal fun AccountNotice(message: String) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(Modifier.padding(14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Default.Info, contentDescription = null, modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.secondary)
            Text(message, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
internal fun EmailDeliveryHint() {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Default.Email, contentDescription = null, modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.primary)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Email not arriving?", style = MaterialTheme.typography.labelLarge)
                Text(
                    "Check your spam or junk folder for an email from CineGraph. Mark it as “Not spam” to help future emails reach your inbox.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    lineHeight = 18.sp
                )
            }
        }
    }
}

@Composable
internal fun AccountPrimaryButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
        shape = RoundedCornerShape(14.dp),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 14.dp)
    ) {
        Text(label, style = MaterialTheme.typography.titleSmall)
    }
}
