package com.martonegyed.presentation.screens.import

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.martonegyed.data.local.transfer.export.BackupListReviewItem

@Composable
internal fun BackupListReviewDialog(
    item: BackupListReviewItem,
    choose: (BackupListReviewItem, String?, String?) -> Unit,
    close: () -> Unit
) {
    var selected by remember(item.key) { mutableStateOf<String?>(null) }
    var newName by remember(item.key) { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("Review ${item.incoming.name}") },
        text = {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 480.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item { Text("Choose an existing list to combine with the backup, or create a separate list.") }
                items(item.candidates, key = { it.stableId }) { candidate ->
                    OutlinedButton(onClick = { selected = candidate.stableId }, modifier = Modifier.fillMaxWidth()) {
                        Text((if (selected == candidate.stableId) "Selected · " else "") + candidate.name)
                    }
                }
                if (selected != null) item {
                    OutlinedButton(onClick = { choose(item, selected, null) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Combine with selected list")
                    }
                }
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(value = newName, onValueChange = { newName = it }, label = { Text("Name for separate list") },
                            singleLine = true, modifier = Modifier.fillMaxWidth())
                        OutlinedButton(onClick = { choose(item, null, newName.trim()) }, modifier = Modifier.fillMaxWidth(),
                            enabled = newName.isNotBlank() && item.candidates.none { it.name == newName.trim() }) {
                            Text("Keep both lists")
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("Decide later") } }
    )
}
