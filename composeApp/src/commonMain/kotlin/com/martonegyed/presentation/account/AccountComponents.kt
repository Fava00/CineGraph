package com.martonegyed.presentation.account

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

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
        val scrollState = remember(page) { ScrollState(0) }
        Column(
            Modifier.widthIn(max = 520.dp).fillMaxWidth()
                .verticalScroll(scrollState)
                .padding(horizontal = if (wide) 24.dp else 16.dp, vertical = if (wide) 48.dp else 24.dp),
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
                        Modifier.padding(if (wide) 28.dp else 20.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                when (page) {
                                    AccountPage.SIGN_IN -> "Welcome back"
                                    AccountPage.SIGN_UP -> "Create your account"
                                    AccountPage.VERIFY -> "Check your inbox"
                                    AccountPage.RESET -> "Forgot your password?"
                                    AccountPage.RESET_CONFIRM -> "Choose a new password"
                                    AccountPage.CHOICE -> "Bring your films with you"
                                    AccountPage.RESTORE_ERROR -> "Let’s try again"
                                    else -> "Your account"
                                },
                                style = MaterialTheme.typography.headlineSmall,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                when (page) {
                                    AccountPage.SIGN_IN -> "Sign in to open your CineGraph library."
                                    AccountPage.SIGN_UP -> "A home for your ratings, reviews and movie memories."
                                    AccountPage.VERIFY -> "Enter the confirmation code from your CineGraph email."
                                    AccountPage.RESET -> "Enter your account email and we’ll send you a reset code."
                                    AccountPage.RESET_CONFIRM -> "Use the code from your email to reset your password."
                                    AccountPage.CHOICE -> "Choose how to use the guest library saved on this device."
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
