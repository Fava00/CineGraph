package com.martonegyed.presentation.screens.import

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.martonegyed.data.local.transfer.CsvFilmChoice
import com.martonegyed.data.local.transfer.CsvFilmMatch
import com.martonegyed.data.local.transfer.DataSyncManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@Composable
internal fun CsvFilmReviewCard(canResolve: Boolean) {
    val manager: DataSyncManager = koinInject()
    val store = manager.filmReviews
    val reviewsFlow = remember(store) { store.reviews }
    val reviews by reviewsFlow.collectAsState(emptyList())
    var reviewId by remember(store) { mutableStateOf<Long?>(null) }
    val currentIndex = reviews.indexOfFirst { it.id == reviewId }.coerceAtLeast(0)
    val current = reviews.getOrNull(currentIndex) ?: return
    val scope = rememberCoroutineScope()
    var reviewing by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var match by remember(current.id) { mutableStateOf<CsvFilmMatch?>(null) }
    var error by remember(current.id) { mutableStateOf<String?>(null) }

    Card(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("CSV film matches to review", style = MaterialTheme.typography.titleMedium)
                Text("${reviews.size} to review", style = MaterialTheme.typography.bodySmall)
            }
            TextButton(onClick = { reviewing = true }, enabled = canResolve) { Text("Review") }
        }
    }
    if (!reviewing) return

    LaunchedEffect(current.id, canResolve) { if (canResolve) match = store.matches(current) }
    val shown = match
    var selected by remember(current.id, shown) { mutableStateOf<CsvFilmChoice?>(null) }
    fun apply(choice: CsvFilmChoice) {
        if (shown == null || !canResolve || saving) return
        saving = true
        error = null
        scope.launch {
            try {
                manager.resolveFilmReview(current, shown, choice)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "Could not save your film choice."
                match = store.matches(current)
                selected = null
            } finally {
                saving = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!saving) reviewing = false },
        title = { Text(csvFilmTitle(current.movie.name, current.movie.year.toLong())) },
        text = {
            Column(Modifier.heightIn(max = 330.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (reviews.size > 1) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("${currentIndex + 1} of ${reviews.size}", style = MaterialTheme.typography.labelLarge)
                        TextButton(onClick = { reviewId = reviews[(currentIndex + 1) % reviews.size].id }, enabled = !saving) {
                            Text("Next entry")
                        }
                    }
                }
                Text("Choose where to import this film's entries.")
                CsvFilmIdentifiers(current.movie.imdbId, current.movie.letterboxdUri, null)
                shown?.candidates?.forEach { candidate ->
                    val choice = CsvFilmChoice.UseFilm(candidate.stableId)
                    OutlinedCard(onClick = { selected = choice }, enabled = canResolve && !saving, modifier = Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            candidate.posterPath?.let {
                                AsyncImage("https://image.tmdb.org/t/p/w185$it", contentDescription = null,
                                    modifier = Modifier.size(36.dp, 54.dp), contentScale = ContentScale.Crop)
                            }
                            Column(Modifier.weight(1f)) {
                                Text(csvFilmTitle(candidate.name, candidate.year), style = MaterialTheme.typography.titleSmall)
                                CsvFilmIdentifiers(candidate.imdbId, candidate.letterboxdUri, candidate.tmdbId)
                            }
                            RadioButton(selected == choice, onClick = null)
                        }
                    }
                }
                if (shown?.canAddSeparate == true) {
                    OutlinedCard(onClick = { selected = CsvFilmChoice.AddSeparate }, enabled = canResolve && !saving,
                        modifier = Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            RadioButton(selected == CsvFilmChoice.AddSeparate, onClick = null)
                            Text("Add as a separate film")
                        }
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(onClick = { selected?.let(::apply) }, enabled = selected != null && canResolve && !saving) {
                Text("Import entry")
            }
        },
        dismissButton = {
            Row {
                TextButton(onClick = { reviewing = false }, enabled = !saving) { Text("Decide later") }
                TextButton(onClick = { apply(CsvFilmChoice.Skip) }, enabled = shown != null && canResolve && !saving) {
                    Text("Skip entry")
                }
            }
        }
    )
}

private fun csvFilmTitle(name: String, year: Long) = if (year > 0) "$name ($year)" else name

@Composable
private fun CsvFilmIdentifiers(imdbId: String?, letterboxdUri: String?, tmdbId: String?) {
    val identifiers = listOfNotNull(
        imdbId?.takeIf { it.isNotBlank() }?.let { "IMDb $it" },
        letterboxdUri?.trimEnd('/')?.substringAfterLast('/')?.takeIf { it.isNotBlank() }?.let { "Letterboxd $it" },
        tmdbId?.takeIf { it.toLongOrNull()?.let { id -> id > 0 } == true }?.let { "TMDB $it" }
    )
    if (identifiers.isNotEmpty()) Text(identifiers.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
}
