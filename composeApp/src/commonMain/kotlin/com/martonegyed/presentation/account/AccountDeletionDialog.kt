package com.martonegyed.presentation.account

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation

@Composable
internal fun AccountDeletionDialog(busy: Boolean, error: String?, pending: Long, onDismiss: () -> Unit,
    onConfirm: (password: String, keepLocalCopy: Boolean) -> Unit) {
    var password by remember { mutableStateOf("") }
    var keepCopy by remember { mutableStateOf(true) }
    var acknowledged by remember { mutableStateOf(false) }
    var discardPending by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Delete your account?") },
        text = {
            Column {
                Text("Your account and its server data will be permanently deleted. Unsynchronized changes cannot be uploaded afterward.")
                if (pending > 0) Text("This device has pending changes or reviews. Go back to sync them first, or keep the library on this device.", color = MaterialTheme.colorScheme.error)
                Row {
                    RadioButton(selected = keepCopy, onClick = { keepCopy = true; discardPending = false }, enabled = !busy)
                    Text("Keep a local library copy")
                }
                Row {
                    RadioButton(selected = !keepCopy, onClick = { keepCopy = false }, enabled = !busy)
                    Text("Remove the account library from this device")
                }
                OutlinedTextField(password, { password = it }, modifier = Modifier.fillMaxWidth(),
                    label = { Text("Password") }, singleLine = true, enabled = !busy,
                    visualTransformation = PasswordVisualTransformation())
                Row {
                    Checkbox(checked = acknowledged, onCheckedChange = { acknowledged = it }, enabled = !busy)
                    Text("I understand this cannot be undone.")
                }
                if (pending > 0 && !keepCopy) Row {
                    Checkbox(checked = discardPending, onCheckedChange = { discardPending = it }, enabled = !busy)
                    Text("Discard the pending changes and reviews on this device.")
                }
                if (error != null) Text(error, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = { Button(onClick = { val value = password; password = ""; onConfirm(value, keepCopy) },
            enabled = !busy && acknowledged && password.isNotEmpty() && (pending == 0L || keepCopy || discardPending)) { Text("Delete account") } },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text(if (pending > 0) "Back to sync" else "Cancel") } }
    )
}
