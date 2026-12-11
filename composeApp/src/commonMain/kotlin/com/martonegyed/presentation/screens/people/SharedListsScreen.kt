package com.martonegyed.presentation.screens.people

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import coil3.compose.AsyncImage
import com.martonegyed.data.remote.account.SharedCustomListsRemote
import com.martonegyed.domain.model.SharedListSnapshot
import com.martonegyed.domain.model.SharedListSummary
import com.martonegyed.presentation.components.common.collectionPosterUrl
import com.martonegyed.presentation.screens.movies.ExpandableListText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.koin.compose.koinInject
import kotlin.time.Duration.Companion.milliseconds

internal data class SharedListsScreen(val ownerId: String) : Screen {
    @Composable
    override fun Content() = PeopleLayout("Shared lists") {
        val navigator = LocalNavigator.currentOrThrow
        val remote = koinInject<SharedCustomListsRemote>()
        var rows by remember(remote, ownerId) { mutableStateOf<List<SharedListSummary>?>(null) }
        var error by remember(remote, ownerId) { mutableStateOf<String?>(null) }
        var pages by remember(remote, ownerId) { mutableIntStateOf(1) }
        var hasMore by remember(remote, ownerId) { mutableStateOf(false) }
        LaunchedEffect(remote, ownerId, pages) {
            while (true) {
                try {
                    val loaded = mutableListOf<SharedListSummary>()
                    var hasNext = true
                    repeat(pages) {
                        if (hasNext) {
                            val page = remote.lists(ownerId, loaded.lastOrNull()?.id)
                            loaded.addAll(page)
                            hasNext = page.size == 30
                        }
                    }
                    rows = loaded
                    hasMore = hasNext
                    error = null
                } catch (failure: CancellationException) {
                    throw failure
                } catch (failure: Exception) {
                    rows = emptyList()
                    hasMore = false
                    error = peopleErrorMessage(failure)
                }
                delay(peopleRefreshInterval.milliseconds)
            }
        }
        when {
            rows == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
            error != null -> Text(error.orEmpty(), color = MaterialTheme.colorScheme.error)
            rows.orEmpty().isEmpty() -> Text("No shared lists available.")
            else -> LazyColumn {
                itemsIndexed(rows.orEmpty(), key = { _, list -> list.id }) { _, list ->
                    Surface(
                        onClick = { navigator.push(SharedListScreen(ownerId, list.id)) },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        ListItem(
                            headlineContent = { Text(list.name) },
                            supportingContent = { Text(if (list.ranked) "Ranked" else "Unranked") }
                        )
                    }
                }
                if (hasMore) item { TextButton(onClick = { pages++ }) { Text("Load more") } }
            }
        }
    }
}

private data class SharedListScreen(val ownerId: String, val listId: String) : Screen {
    @Composable
    override fun Content() = PeopleLayout("Shared list") {
        val remote = koinInject<SharedCustomListsRemote>()
        var list by remember(remote, ownerId, listId) { mutableStateOf<SharedListSnapshot?>(null) }
        var loading by remember(remote, ownerId, listId) { mutableStateOf(true) }
        var error by remember(remote, ownerId, listId) { mutableStateOf<String?>(null) }
        LaunchedEffect(remote, ownerId, listId) {
            while (true) {
                try {
                    list = remote.list(ownerId, listId)
                    error = null
                } catch (failure: CancellationException) {
                    throw failure
                } catch (failure: Exception) {
                    list = null
                    error = peopleErrorMessage(failure)
                }
                loading = false
                delay(peopleRefreshInterval.milliseconds)
            }
        }
        val current = list
        when {
            loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
            error != null -> Text(error.orEmpty(), color = MaterialTheme.colorScheme.error)
            current == null -> Text("This list is no longer available.")
            else -> LazyColumn {
                item {
                    Text(current.name, style = MaterialTheme.typography.headlineSmall)
                    Text("${current.films.size} movies", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (current.description.isNotBlank()) {
                        ExpandableListText(current.description, Modifier.padding(vertical = 8.dp), 2, "description")
                    }
                }
                itemsIndexed(current.films) { index, film ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            if (current.ranked) Text("#${index + 1}")
                            film.posterPath?.let {
                                AsyncImage(
                                    collectionPosterUrl(it), contentDescription = null,
                                    modifier = Modifier.width(48.dp).aspectRatio(2f / 3).clip(RoundedCornerShape(6.dp)),
                                    contentScale = ContentScale.Crop
                                )
                            }
                            Column {
                                Text(film.title, style = MaterialTheme.typography.titleSmall)
                                if (film.year > 0) Text(
                                    film.year.toString(),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        if (film.note.isNotBlank()) {
                            ExpandableListText(film.note, Modifier.padding(top = 6.dp), 1, "note")
                        }
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}
