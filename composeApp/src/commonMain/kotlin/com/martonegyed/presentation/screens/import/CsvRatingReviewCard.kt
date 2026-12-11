package com.martonegyed.presentation.screens.import

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.martonegyed.data.local.transfer.CsvRatingReviewStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@Composable
internal fun CsvRatingReviewCard(canResolve: Boolean) {
    val store: CsvRatingReviewStore = koinInject()
    val reviewsFlow = remember(store) { store.reviews }
    val reviews by reviewsFlow.collectAsState(emptyList())
    val scope = rememberCoroutineScope()
    var reviewing by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val current = reviews.firstOrNull()
    LaunchedEffect(current?.id) {
        error = null
        if (current == null) reviewing = false
    }
    if (current == null) return

    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("CSV ratings to review", style = MaterialTheme.typography.titleMedium)
                Text("Conflicting ratings held: ${reviews.size}", style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = { reviewing = true }, enabled = canResolve) { Text("Review") }
        }
    }
    if (!reviewing) return

    fun resolve(useImported: Boolean) {
        if (saving || !canResolve) return
        saving = true
        error = null
        scope.launch {
            try {
                store.resolve(current, useImported)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "Could not save your rating choice."
            } finally {
                saving = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!saving) reviewing = false },
        title = { Text(if (current.year > 0) "${current.title} (${current.year})" else current.title) },
        text = {
            Column(Modifier.heightIn(max = 350.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val date = current.imported.watchedDate ?: current.imported.ratedDate ?: current.watchedDate ?: current.ratedDate
                Text(date ?: "Date unknown", color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (current.comparesStandaloneRating) {
                    RatingVersion("Existing standalone rating", current.otherRating, current.otherRatedDate)
                    RatingVersion("Viewing rating", current.imported.rating, current.imported.ratedDate)
                    if (current.canApply) Text("Your choice will go on the viewing, with its date and review.")
                } else {
                    RatingVersion("In your library", current.currentRating, current.ratedDate)
                    if (current.comparesStoredLogs) RatingVersion("Other library log", current.otherRating, current.otherRatedDate)
                    else RatingVersion("In the CSV", current.imported.rating, current.imported.ratedDate)
                }
                if (!current.canApply) Text("The original log changed or is no longer available. You can dismiss this review.")
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            if (current.canApply) {
                TextButton(onClick = { resolve(true) }, enabled = canResolve && !saving) {
                    Text(when {
                        current.comparesStandaloneRating -> "Use viewing rating"
                        current.comparesStoredLogs -> "Use other rating"
                        else -> "Use CSV rating"
                    })
                }
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { reviewing = false }, enabled = !saving) { Text("Decide later") }
                TextButton(onClick = { resolve(false) }, enabled = canResolve && !saving) {
                    Text(when {
                        !current.canApply -> "Dismiss review"
                        current.comparesStandaloneRating -> "Keep existing rating"
                        else -> "Keep current rating"
                    })
                }
            }
        }
    )
}

@Composable
private fun RatingVersion(label: String, rating: Double?, ratedDate: String?) {
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(label, style = MaterialTheme.typography.labelLarge)
            Text(rating?.let { "$it stars" } ?: "No rating")
            ratedDate?.let { Text("Rated $it", style = MaterialTheme.typography.bodySmall) }
        }
    }
}
