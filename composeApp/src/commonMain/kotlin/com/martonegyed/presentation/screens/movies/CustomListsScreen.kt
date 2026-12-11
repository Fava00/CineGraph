package com.martonegyed.presentation.screens.movies

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.koin.koinScreenModel
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import coil3.compose.AsyncImage
import com.martonegyed.core.ui.adaptive.AdaptiveLayout
import com.martonegyed.data.database.Entries
import com.martonegyed.data.database.FindFilms
import com.martonegyed.data.database.Lists
import com.martonegyed.data.remote.account.SharedCustomListsRemote
import com.martonegyed.data.repository.library.CUSTOM_LIST_NAME_LIMIT
import com.martonegyed.data.repository.library.CUSTOM_LIST_DESCRIPTION_LIMIT
import com.martonegyed.data.repository.library.CUSTOM_LIST_NOTE_LIMIT
import com.martonegyed.data.repository.library.LocalCustomLists
import com.martonegyed.data.repository.library.customListNameLineBreaks
import com.martonegyed.domain.model.LibraryOwner
import com.martonegyed.domain.model.ListAudience
import com.martonegyed.presentation.account.AccountFlow
import com.martonegyed.presentation.components.common.AppBackButton
import com.martonegyed.presentation.components.common.AppSearchField
import com.martonegyed.presentation.components.common.AppTopBar
import com.martonegyed.presentation.components.common.AppSectionTabs
import com.martonegyed.presentation.components.common.collectionPosterUrl
import io.github.jan.supabase.postgrest.exception.PostgrestRestException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import kotlin.time.Duration.Companion.milliseconds

private val listButtonShape = RoundedCornerShape(8.dp)

internal class CustomListsScreen : Screen {
    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val repository: LocalCustomLists = koinInject()
        val model = koinScreenModel<MovieCollectionScreenModel>()
        val lists by remember(repository) { repository.observe() }.collectAsState(null)
        var selectedId by rememberSaveable { mutableStateOf<Long?>(null) }
        var editing by rememberSaveable { mutableStateOf(false) }
        var editingId by rememberSaveable { mutableStateOf<Long?>(null) }
        Scaffold(topBar = {
            Column {
                AppTopBar(
                    title = { Text("My Movies") },
                    navigationIcon = { AppBackButton(navigator) },
                    showGlobalSearch = true
                )
                AppSectionTabs()
            }
        }) { padding ->
            AdaptiveLayout(Modifier.fillMaxSize().padding(padding)) { adaptive ->
                val desktop = adaptive.window.isExpanded
                val available = lists
                if (available == null) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                } else Row(Modifier.fillMaxSize()) {
                    val selected = available.firstOrNull { it.id == selectedId } ?: available.firstOrNull()
                    ListDirectory(
                        available,
                        selected?.id?.takeIf { desktop && !editing },
                        Modifier.then(if (desktop) Modifier.width(235.dp).fillMaxHeight() else Modifier.fillMaxSize()),
                        enabled = !desktop || !editing,
                        showChevron = !desktop,
                        onNew = {
                            if (desktop) {
                                editingId = null
                                editing = true
                            } else navigator.push(CustomListEditorScreen())
                        },
                        onOpen = {
                            if (desktop) selectedId = it
                            else navigator.push(CustomListDetailScreen(it))
                        }
                    )
                    if (desktop) {
                        VerticalDivider()
                        Box(Modifier.weight(1f).fillMaxHeight()) {
                            if (editing) {
                                val item = available.firstOrNull { it.id == editingId }
                                ListEditor(item, onCancel = { editing = false }, onSaved = {
                                    selectedId = it
                                    editing = false
                                })
                            } else if (selected != null) {
                                val screen = remember(
                                    selected.id,
                                    selected.name,
                                    selected.description,
                                    selected.ranked
                                ) { selected.collection() }
                                screen.CollectionContent(embedded = true, suppliedModel = model, onEditList = {
                                    editingId = selected.id
                                    editing = true
                                })
                            } else Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Text("Create a list to start organizing films.")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ListDirectory(
    lists: List<Lists>, active: Long?, modifier: Modifier, enabled: Boolean,
    showChevron: Boolean,
    onNew: () -> Unit, onOpen: (Long) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    LazyColumn(modifier, contentPadding = PaddingValues(12.dp)) {
        item {
            Row(
                Modifier.fillMaxWidth().padding(bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Lists", Modifier.padding(start = 16.dp), style = MaterialTheme.typography.titleLarge)
                Button(onClick = onNew, enabled = enabled, shape = listButtonShape) { Text("New list") }
            }
        }
        if (lists.isEmpty()) item { Text("No lists yet", Modifier.padding(16.dp)) }
        itemsIndexed(lists, key = { _, list -> list.id }) { index, list ->
            ListItem(
                headlineContent = { Text(list.name) },
                supportingContent = {
                    val audience = ListAudience.fromWire(list.audience)
                    val sharing = if (list.sharingPending == 1L) " · Sharing pending"
                    else if (audience != ListAudience.PRIVATE) " · ${audience.label}" else ""
                    Text("${list.filmCount} films · ${if (list.ranked == 1L) "Ranked" else "Unranked"}$sharing")
                },
                trailingContent = if (showChevron) {
                    {
                        Icon(
                            Icons.Default.ChevronRight,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = colors.onSurfaceVariant
                        )
                    }
                } else null,
                colors = ListItemDefaults.colors(
                    containerColor = when {
                        active == list.id -> colors.secondaryContainer
                        index % 2 == 1 -> colors.surfaceContainer
                        else -> colors.background
                    }
                ),
                modifier = Modifier.clickable(enabled = enabled) { onOpen(list.id) }
            )
        }
    }
}

private data class CustomListDetailScreen(val listId: Long) : Screen {
    @Composable
    override fun Content() {
        val repository: LocalCustomLists = koinInject()
        val model = koinScreenModel<MovieCollectionScreenModel>()
        val lists by remember(repository) { repository.observe() }.collectAsState(null)
        val navigator = LocalNavigator.currentOrThrow
        val list = lists?.firstOrNull { it.id == listId }
        if (list != null) {
            val screen = remember(list.id, list.name, list.description, list.ranked) { list.collection() }
            screen.CollectionContent(
                suppliedModel = model,
                onEditList = { navigator.push(CustomListEditorScreen(listId)) })
        } else if (lists == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        } else Text("This list is no longer available.", Modifier.padding(16.dp))
    }
}

private fun Lists.collection() = MovieCollectionScreen(
    type = CollectionType.CUSTOM_LIST,
    customListId = id,
    customListName = name,
    customListDescription = description,
    customListRanked = ranked == 1L
)

private data class CustomListEditorScreen(val listId: Long? = null) : Screen {
    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val repository: LocalCustomLists = koinInject()
        val lists by remember(repository) { repository.observe() }.collectAsState(null)
        if (listId == null || lists != null) {
            val list = lists?.firstOrNull { it.id == listId }
            if (listId != null && list == null) {
                Text("This list is no longer available.", Modifier.padding(16.dp))
            } else ListEditor(list, onCancel = { navigator.pop() }, onSaved = {
                if (listId == null) navigator.replace(CustomListDetailScreen(it)) else navigator.pop()
            })
        }
    }
}

@Composable
private fun ListEditor(list: Lists?, onCancel: () -> Unit, onSaved: (Long) -> Unit) {
    val repository: LocalCustomLists = koinInject()
    val remote: SharedCustomListsRemote = koinInject()
    val owner: LibraryOwner = koinInject()
    val account by koinInject<AccountFlow>().state.collectAsState()
    val profile = account.profile?.takeIf {
        owner is LibraryOwner.Account && account.owner == owner && it.ownerId == owner.userId && it.username != null
    }
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val editorListState = rememberLazyListState()
    val searchFocus = remember { FocusRequester() }
    val fieldShape = RoundedCornerShape(12.dp)
    var name by rememberSaveable(list?.id) { mutableStateOf(list?.name.orEmpty()) }
    var description by rememberSaveable(list?.id) { mutableStateOf(list?.description.orEmpty()) }
    var ranked by rememberSaveable(list?.id) { mutableStateOf(list == null || list.ranked == 1L) }
    var audienceName by rememberSaveable(list?.id) { mutableStateOf(ListAudience.fromWire(list?.audience).name) }
    val audience = ListAudience.valueOf(audienceName)
    var savedListId by rememberSaveable(list?.id) { mutableStateOf(list?.id) }
    var entries by remember(list?.id) { mutableStateOf<List<Entries>?>(if (list == null) emptyList() else null) }
    var adding by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf(emptyList<FindFilms>()) }
    var searchBounds by remember { mutableStateOf<Rect?>(null) }
    var searchFocused by remember { mutableStateOf(false) }
    var editorCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(list?.id) {
        if (list != null) entries = repository.entries(list.id)
    }
    LaunchedEffect(query, adding) {
        results = emptyList()
        if (adding && query.isNotBlank()) {
            delay(180.milliseconds)
            results = repository.search(query)
        }
    }

    fun closeSearch() {
        adding = false
        query = ""
        results = emptyList()
        searchBounds = null
        if (searchFocused) focusManager.clearFocus()
    }

    fun move(from: Int, to: Int) {
        val rows = entries ?: return
        if (from != to && to in rows.indices) {
            entries = rows.toMutableList().apply { add(to, removeAt(from)) }
            focusManager.clearFocus()
            editorListState.requestScrollToItem(to + 4)
        }
    }

    Column(
        Modifier.fillMaxSize()
            .onGloballyPositioned { editorCoordinates = it }
            .pointerInput(adding) {
                if (!adding) return@pointerInput
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Final)
                        val up = event.changes.firstOrNull { !it.pressed && it.previousPressed } ?: continue
                        val coordinates = editorCoordinates?.takeIf { it.isAttached } ?: continue
                        if (searchBounds?.contains(coordinates.localToRoot(up.position)) != true) {
                            closeSearch()
                        }
                    }
                }
            }
    ) {
        AppTopBar(title = { Text(if (list == null) "Create list" else "Edit list") }, actions = {
            TextButton(
                onClick = onCancel,
                enabled = !saving,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant)
            ) { Text("Cancel") }
            TextButton(
                enabled = !saving && entries != null && name.isNotBlank() &&
                        (audience != ListAudience.PUBLIC || profile?.visibility == "public"), onClick = {
                    val rows = entries ?: return@TextButton
                    saving = true
                    error = null
                    scope.launch {
                        try {
                            val id = repository.save(savedListId, name, description, ranked, rows, audience)
                            savedListId = id
                            val pending = repository.pendingPublication(id)
                            if (pending != null) {
                                try {
                                    val revision = remote.publish(pending)
                                    check(revision == pending.revision)
                                    repository.confirmPublication(pending.id, revision)
                                } catch (failure: CancellationException) {
                                    throw failure
                                } catch (failure: Exception) {
                                    error = if (failure is PostgrestRestException && failure.code == "PGRST202") {
                                        "Saved on this device. Sharing is unavailable on this server."
                                    } else {
                                        "Saved on this device. Sharing is pending. The previous audience still applies until the update reaches the server. Tap Save to retry."
                                    }
                                    return@launch
                                }
                            }
                            onSaved(id)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            error = e.message ?: "Could not save this list."
                        } finally {
                            saving = false
                        }
                    }
                }) { Text("Save") }
        })
        LazyColumn(
            state = editorListState,
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                TextField(
                    name,
                    { input ->
                        val wrappedName = input.replace(customListNameLineBreaks, " ")
                        if (wrappedName.length <= CUSTOM_LIST_NAME_LIMIT || wrappedName.length < name.length) name =
                            wrappedName
                    },
                    Modifier.fillMaxWidth(),
                    label = { Text("List name") },
                    supportingText = if (name.length >= CUSTOM_LIST_NAME_LIMIT - 10) {
                        { Text("${name.length}/$CUSTOM_LIST_NAME_LIMIT") }
                    } else null,
                    shape = fieldShape,
                    colors = listEditorFieldColors(),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(androidx.compose.ui.focus.FocusDirection.Next) })
                )
            }
            item {
                TextField(
                    description,
                    {
                        if (it.length <= CUSTOM_LIST_DESCRIPTION_LIMIT || it.length < description.length) description =
                            it
                    },
                    Modifier.fillMaxWidth(),
                    label = { Text("Description (optional)") }, minLines = 2,
                    supportingText = { Text("${description.length}/$CUSTOM_LIST_DESCRIPTION_LIMIT") },
                    shape = fieldShape, colors = listEditorFieldColors()
                )
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = ranked, onClick = { ranked = true },
                            label = { Text("Ranked") }, shape = listButtonShape
                        )
                        FilterChip(
                            selected = !ranked, onClick = { ranked = false },
                            label = { Text("Unranked") }, shape = listButtonShape
                        )
                    }
                    Text("Who can see this list?", style = MaterialTheme.typography.titleSmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ListAudience.entries.forEach { choice ->
                            val enabled = when (choice) {
                                ListAudience.PRIVATE -> true
                                ListAudience.FRIENDS -> profile != null
                                ListAudience.PUBLIC -> profile?.visibility == "public"
                            }
                            FilterChip(
                                selected = audience == choice,
                                enabled = enabled,
                                onClick = { audienceName = choice.name },
                                label = { Text(choice.label) },
                                shape = listButtonShape
                            )
                        }
                    }
                    when {
                        profile == null -> Text(
                            "Sign in and finish profile setup to share lists.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        profile.visibility != "public" -> Text(
                            "Everybody is available with a public profile.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (list?.sharingPending == 1L) {
                        Text(
                            "Sharing update pending. Tap Save to retry.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            item {
                Column {
                    Row(
                        Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Films", style = MaterialTheme.typography.titleMedium)
                        if (adding) {
                            TextButton(onClick = ::closeSearch) { Text("Done") }
                        } else {
                            Button(
                                onClick = { adding = true }, enabled = entries != null,
                                shape = listButtonShape
                            ) {
                                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Add movies")
                            }
                        }
                    }
                    if (adding) {
                        val selectedIds = entries.orEmpty().map { it.movieId }.toSet()
                        Column(Modifier.onGloballyPositioned { searchBounds = it.boundsInRoot() }) {
                            ListFilmSearch(
                                query, { query = it }, searchFocus, { searchFocused = it }, ::closeSearch,
                                results.filterNot { it.id in selectedIds }.take(8)
                            ) { film ->
                                if (entries.orEmpty().none { it.movieId == film.id }) {
                                    entries = entries.orEmpty() + Entries(
                                        film.id, film.name, film.year, "", null, film.posterPath
                                    )
                                }
                            }
                        }
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
            val rows = entries.orEmpty()
            itemsIndexed(rows, key = { _, entry -> entry.movieId }) { index, entry ->
                ListEditorFilm(
                    entry, index, rows.size, ranked,
                    onMove = { move(index, it) },
                    onRemove = { entries = entries.orEmpty().filterNot { it.movieId == entry.movieId } },
                    onNoteChange = { note ->
                        entries =
                            entries.orEmpty().map { if (it.movieId == entry.movieId) it.copy(note = note) else it }
                    }
                )
            }
        }
    }
}

@Composable
private fun ListFilmSearch(
    query: String,
    onQueryChange: (String) -> Unit,
    focusRequester: FocusRequester,
    onFocusChange: (Boolean) -> Unit,
    onDone: () -> Unit,
    results: List<FindFilms>,
    onAdd: (FindFilms) -> Unit
) {
    LaunchedEffect(Unit) { focusRequester.requestFocus() }
    AppSearchField(
        query, onQueryChange,
        "Search films on this device",
        Modifier.fillMaxWidth().padding(top = 8.dp).focusRequester(focusRequester)
            .onFocusChanged { onFocusChange(it.isFocused) },
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        onSubmit = onDone
    )
    if (results.isNotEmpty()) {
        Surface(
            Modifier.fillMaxWidth().padding(top = 8.dp),
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainer
        ) {
            Column {
                results.forEach { film ->
                    ListItem(
                        headlineContent = { Text(film.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        supportingContent = { FilmYear(film.year) },
                        leadingContent = { ListEditorPoster(film.posterPath, Modifier.width(34.dp)) },
                        trailingContent = { Icon(Icons.Default.Add, "Add movie") },
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                        modifier = Modifier.clickable { onAdd(film) }
                    )
                }
            }
        }
    }
}

@Composable
private fun FilmYear(year: Long) {
    if (year > 0) Text(
        year.toString(),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
private fun ListEditorPoster(posterPath: String?, modifier: Modifier) {
    Box(
        modifier.aspectRatio(2f / 3).clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center
    ) {
        if (posterPath.isNullOrBlank()) {
            Icon(Icons.Default.Movie, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            AsyncImage(
                collectionPosterUrl(posterPath), contentDescription = null,
                modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop
            )
        }
    }
}

@Composable
private fun ListEditorFilm(
    entry: Entries,
    index: Int,
    size: Int,
    ranked: Boolean,
    onMove: (Int) -> Unit,
    onRemove: () -> Unit,
    onNoteChange: (String) -> Unit
) {
    var position by remember(index) { mutableStateOf((index + 1).toString()) }
    val target = position.toIntOrNull()?.minus(1)
    val canMove = target != null && target in 0 until size && target != index
    val focusManager = LocalFocusManager.current
    val fieldShape = RoundedCornerShape(12.dp)
    val headerHeight = 104.dp
    Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                ListEditorPoster(entry.posterPath, Modifier.height(88.dp))
                BoxWithConstraints(Modifier.weight(1f)) {
                    val controls: @Composable () -> Unit = {
                        Column(horizontalAlignment = Alignment.End) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                TextField(
                                    position, { position = it.filter(Char::isDigit).take(6) },
                                    Modifier.width(if (ranked) 72.dp else 88.dp),
                                    singleLine = true, shape = fieldShape,
                                    textStyle = MaterialTheme.typography.bodyMedium,
                                    colors = listEditorFieldColors(MaterialTheme.colorScheme.surfaceContainerHighest),
                                    label = { Text(if (ranked) "Rank" else "Position") },
                                    keyboardOptions = KeyboardOptions(
                                        keyboardType = KeyboardType.Number,
                                        imeAction = ImeAction.Done
                                    ),
                                    keyboardActions = KeyboardActions(onDone = {
                                        if (canMove) onMove(target)
                                        focusManager.clearFocus()
                                    })
                                )
                                TextButton(onClick = { target?.let(onMove) }, enabled = canMove) { Text("Move") }
                            }
                            Row {
                                IconButton(onClick = { onMove(index - 1) }, enabled = index > 0) {
                                    Icon(Icons.Default.ArrowUpward, "Move up")
                                }
                                IconButton(onClick = { onMove(index + 1) }, enabled = index < size - 1) {
                                    Icon(Icons.Default.ArrowDownward, "Move down")
                                }
                            }
                        }
                    }
                    if (maxWidth < 218.dp) {
                        Column(Modifier.fillMaxWidth()) {
                            ListEditorFilmDetails(entry.name, entry.year, onRemove)
                            Box(Modifier.align(Alignment.End)) { controls() }
                        }
                    } else {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            ListEditorFilmDetails(
                                entry.name, entry.year, onRemove,
                                Modifier.weight(1f).heightIn(min = headerHeight)
                            )
                            controls()
                        }
                    }
                }
            }
            TextField(
                entry.note,
                { if (it.length <= CUSTOM_LIST_NOTE_LIMIT || it.length < entry.note.length) onNoteChange(it) },
                Modifier.fillMaxWidth(),
                label = { Text("Film note (optional)") }, shape = fieldShape,
                supportingText = { Text("${entry.note.length}/$CUSTOM_LIST_NOTE_LIMIT") },
                colors = listEditorFieldColors(MaterialTheme.colorScheme.surfaceContainerHighest)
            )
        }
    }
}

@Composable
private fun ListEditorFilmDetails(
    name: String,
    year: Long,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(modifier, verticalArrangement = Arrangement.SpaceBetween) {
        Column {
            Text(
                name, style = MaterialTheme.typography.titleSmall,
                maxLines = 2, overflow = TextOverflow.Ellipsis
            )
            FilmYear(year)
        }
        Box(
            Modifier.clip(listButtonShape)
                .clickable(role = Role.Button, onClick = onRemove)
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            Text("Remove", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
private fun listEditorFieldColors(
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainer
) = TextFieldDefaults.colors(
    focusedContainerColor = containerColor,
    unfocusedContainerColor = containerColor,
    focusedIndicatorColor = Color.Transparent,
    unfocusedIndicatorColor = Color.Transparent
)
