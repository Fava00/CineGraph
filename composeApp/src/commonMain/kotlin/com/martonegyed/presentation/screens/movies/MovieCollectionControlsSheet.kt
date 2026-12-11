package com.martonegyed.presentation.screens.movies

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Autorenew
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.martonegyed.domain.model.MovieCollectionRow

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MovieCollectionControlsSheet(
    rows: List<MovieCollectionRow>,
    searchQuery: String,
    appliedSort: CollectionSort,
    appliedFilters: CollectionFilters,
    showWatched: Boolean,
    showWatchlist: Boolean,
    showDateAdded: Boolean,
    listSort: SortOption? = null,
    sheetHeight: Dp?,
    fullScreen: Boolean,
    onDismiss: () -> Unit,
    onApply: (CollectionSort, CollectionFilters) -> Unit
) {
    var sort by remember { mutableStateOf(appliedSort) }
    var filters by remember { mutableStateOf(appliedFilters) }
    var openGroup by remember { mutableStateOf<String?>(null) }
    val count = remember(rows, searchQuery, filters) {
        rows.count { it.name.contains(searchQuery, ignoreCase = true) && filters.matches(it) }
    }

    fun toggleGroup(group: String) {
        openGroup = if (openGroup == group) null else group
    }

    val controls: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth()) {
            if (fullScreen) {
                Row(
                    Modifier.fillMaxWidth().padding(end = 24.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, "Close filters") }
                    Text("Sort & filter", style = MaterialTheme.typography.headlineSmall)
                }
            } else {
                Text(
                    "Sort & filter",
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 16.dp)
                )
            }
            HorizontalDivider()
            Column(
                Modifier.weight(1f, fill = sheetHeight != null || fullScreen)
                    .fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(bottom = 12.dp)
            ) {
                ControlGroup(
                    label = "Sort",
                    summary = "${sort.option.label} · ${sort.option.direction(sort.ascending)}",
                    expanded = openGroup == "Sort",
                    onClick = { toggleGroup("Sort") }
                )
                if (openGroup == "Sort") {
                    Column(Modifier.selectableGroup()) {
                        (listOfNotNull(listSort) + SortOption.entries.filter {
                            it != SortOption.LIST_RANK && it != SortOption.LIST_ORDER &&
                                (it != SortOption.DATE_ADDED || showDateAdded)
                        })
                            .forEach { option ->
                                val active = option == sort.option
                                ValueRow(
                                    label = option.label,
                                    value = if (active) option.direction(sort.ascending) else null,
                                    selected = active,
                                    trailingIcon = if (!active) null else if (sort.ascending) {
                                        Icons.Default.ArrowUpward
                                    } else {
                                        Icons.Default.ArrowDownward
                                    }
                                ) {
                                    sort = sort.select(option)
                                }
                            }
                    }
                }
                HorizontalDivider()
                if (showWatched || showWatchlist) {
                    SectionLabel("Your library")
                    if (showWatched) {
                        CycleRow("Watched", WatchedChoice.label(filters.watched)) {
                            filters = filters.copy(watched = filters.watched.next())
                        }
                    }
                    if (showWatchlist) {
                        CycleRow("Watchlist", WatchlistChoice.label(filters.watchlist)) {
                            filters = filters.copy(watchlist = filters.watchlist.next())
                        }
                    }
                    HorizontalDivider(Modifier.padding(top = 8.dp))
                }
                SectionLabel("Film details")
                val colors = MaterialTheme.colorScheme
                for (facet in FilmFacet.entries) {
                    val selected = filters.facets[facet].orEmpty()
                    val expanded = openGroup == facet.label
                    ControlGroup(
                        label = facet.label,
                        summary = selectedSummary(selected.map { (value, choice) -> facetLabel(facet, value, choice) }),
                        expanded = expanded,
                        onClick = { toggleGroup(facet.label) }
                    )
                    if (expanded) {
                        val choices = remember(rows, facet, selected) {
                            rows.asSequence().flatMap { facet.values(it).asSequence() }
                                .plus(selected.keys.asSequence()).distinct()
                                .sortedBy { value ->
                                    if (facet == FilmFacet.DECADE) value.padStart(4, '0')
                                    else facet.display(value).lowercase()
                                }.toList()
                        }
                        Column(Modifier.fillMaxWidth().padding(bottom = 10.dp)) {
                            val hint = when {
                                choices.isEmpty() -> "No ${facet.label.lowercase()} information in this collection."
                                facet.supportsExclusion -> "Tap to cycle through Include, Exclude, and Any."
                                else -> null
                            }
                            if (hint != null) {
                                Text(
                                    hint,
                                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                                    color = colors.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            choices.forEachIndexed { index, value ->
                                val choice = selected[value] ?: FilterChoice.ANY
                                val stripe = if (index % 2 == 0) Modifier
                                else Modifier.background(colors.onSurface.copy(alpha = 0.08f))
                                CycleRow(
                                    facet.display(value), choice.label,
                                    modifier = stripe,
                                    contentPadding = PaddingValues(start = 48.dp, end = 24.dp)
                                ) {
                                    filters = filters.withChoice(facet, value, facet.nextChoice(choice))
                                }
                            }
                        }
                    }
                    HorizontalDivider(Modifier.padding(horizontal = 24.dp), color = colors.outlineVariant)
                }
                CycleRow("Length", filters.length.label) {
                    filters = filters.copy(length = filters.length.next())
                }
            }
            HorizontalDivider()
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Button(onClick = { onApply(sort, filters) }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (count == 1) "Show 1 film" else "Show $count films")
                }
                TextButton(
                    onClick = { filters = CollectionFilters() },
                    enabled = filters != CollectionFilters(),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Clear filters")
                }
            }
        }
    }
    if (fullScreen) {
        Dialog(
            onDismissRequest = onDismiss,
            properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)
        ) {
            Surface(Modifier.fillMaxSize()) { controls() }
        }
    } else {
        ModalBottomSheet(
            onDismissRequest = onDismiss,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            dragHandle = if (sheetHeight == null) ({ BottomSheetDefaults.DragHandle() }) else null,
            contentWindowInsets = {
                if (sheetHeight == null) BottomSheetDefaults.windowInsets else WindowInsets(0, 0, 0, 0)
            }
        ) {
            if (sheetHeight == null) {
                Box(Modifier.fillMaxWidth().heightIn(max = 680.dp)) { controls() }
            } else {
                Column(
                    Modifier.fillMaxWidth().height(sheetHeight).navigationBarsPadding()
                        .testTag("collection-filter-sheet"),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    BottomSheetDefaults.DragHandle()
                    Box(Modifier.weight(1f)) { controls() }
                }
            }
        }
    }
}

@Composable
private fun SectionLabel(label: String) {
    Text(
        label,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 14.dp, bottom = 4.dp)
    )
}

@Composable
private fun ControlGroup(label: String, summary: String, expanded: Boolean, onClick: () -> Unit) {
    ListItem(
        headlineContent = { Text(label) },
        supportingContent = { Text(summary, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        trailingContent = {
            Icon(if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null)
        },
        colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent),
        modifier = Modifier.clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp)
    )
}

@Composable
private fun ValueRow(
    label: String,
    value: String?,
    trailingIcon: ImageVector?,
    modifier: Modifier = Modifier,
    selected: Boolean? = null,
    contentPadding: PaddingValues = PaddingValues(horizontal = 24.dp),
    onClick: () -> Unit
) {
    val interaction = if (selected == null) {
        Modifier.clickable(role = Role.Button, onClick = onClick)
    } else {
        Modifier.selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
    }
    val colors = MaterialTheme.colorScheme
    val stateSemantics = if (value == null) Modifier else Modifier.semantics { stateDescription = value }
    Row(
        modifier = modifier.fillMaxWidth().then(interaction).then(stateSemantics).heightIn(min = 48.dp)
            .padding(contentPadding).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        if (value != null) {
            Text(
                value,
                style = MaterialTheme.typography.labelLarge,
                color = if (selected == true) colors.primary else colors.onSurfaceVariant
            )
        }
        if (trailingIcon != null) {
            Icon(trailingIcon, null, Modifier.size(18.dp), tint = colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun CycleRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(horizontal = 24.dp),
    onClick: () -> Unit
) {
    ValueRow(label, value, Icons.Default.Autorenew, modifier, contentPadding = contentPadding, onClick = onClick)
}

private val FilterChoice.label: String
    get() = when (this) {
        FilterChoice.ANY -> "Any"
        FilterChoice.INCLUDED -> "Include"
        FilterChoice.EXCLUDED -> "Exclude"
    }

private fun facetLabel(facet: FilmFacet, value: String, choice: FilterChoice): String {
    val label = facet.display(value)
    return if (choice == FilterChoice.EXCLUDED) "Exclude $label" else label
}

private fun selectedSummary(labels: List<String>): String = when (labels.size) {
    0 -> "Any"
    1 -> labels.first()
    else -> "${labels.first()} + ${labels.size - 1} more"
}

private object WatchedChoice {
    fun label(value: FilterChoice): String = when (value) {
        FilterChoice.ANY -> "Any"
        FilterChoice.INCLUDED -> "Watched"
        FilterChoice.EXCLUDED -> "Not watched"
    }
}

private object WatchlistChoice {
    fun label(value: FilterChoice): String = when (value) {
        FilterChoice.ANY -> "Any"
        FilterChoice.INCLUDED -> "In watchlist"
        FilterChoice.EXCLUDED -> "Not in watchlist"
    }
}

@Composable
internal fun ActiveCollectionFilters(filters: CollectionFilters, onChange: (CollectionFilters) -> Unit) {
    val chips = buildList {
        if (filters.watched != FilterChoice.ANY) {
            add(WatchedChoice.label(filters.watched) to filters.copy(watched = FilterChoice.ANY))
        }
        if (filters.watchlist != FilterChoice.ANY) {
            add(WatchlistChoice.label(filters.watchlist) to filters.copy(watchlist = FilterChoice.ANY))
        }
        filters.facets.forEach { (facet, values) ->
            values.forEach { (value, choice) ->
                add(facetLabel(facet, value, choice) to filters.withChoice(facet, value, FilterChoice.ANY))
            }
        }
        if (filters.length != FilmLength.ANY) {
            add(filters.length.label to filters.copy(length = FilmLength.ANY))
        }
    }
    if (chips.isEmpty()) return
    LazyRow(
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(chips) { (label, updatedFilters) ->
            InputChip(
                selected = true,
                onClick = { onChange(updatedFilters) },
                label = { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                trailingIcon = { Icon(Icons.Default.Close, "Remove $label", Modifier.size(16.dp)) },
                modifier = Modifier.widthIn(max = 240.dp)
            )
        }
    }
}
