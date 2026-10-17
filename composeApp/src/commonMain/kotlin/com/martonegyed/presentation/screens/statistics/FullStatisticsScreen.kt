package com.martonegyed.presentation.screens.statistics

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.koin.koinScreenModel
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import com.martonegyed.presentation.analytics.StatRange
import com.martonegyed.presentation.components.statistics.StatisticsResultCard
import com.martonegyed.presentation.screens.movies.CollectionType
import com.martonegyed.presentation.screens.movies.MovieCollectionScreen

data class FullStatisticsScreen(
    val entityType: StatEntityType,
    val metric: StatMetric,
    val range: StatRange,
    val year: Int?,
    val month: Int?
) : Screen {
    override val key: String = "FullStatistics_${entityType.name}_${metric.name}_${range.name}_${year}_${month}"

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val model = koinScreenModel<FullStatisticsScreenModel>()
        val state by model.state.collectAsState()
        val listState = rememberLazyListState()
        val label = when (entityType) {
            StatEntityType.DIRECTORS -> "Directors"
            StatEntityType.ACTORS -> "Actors"
            StatEntityType.GENRES -> "Genres"
            StatEntityType.STUDIOS -> "Studios"
            StatEntityType.COUNTRIES -> "Countries"
        }
        val ranking = state.ranking
        val matches = state.matches
        val count = if (state.query.isBlank()) ranking?.size ?: 0 else matches?.size ?: 0
        val scaleRows = remember(ranking, matches, state.query) {
            if (count == 0 || ranking == null) emptyList()
            else listOf(ranking.rowAt(matches?.get(0) ?: 0))
        }

        LaunchedEffect(this) { model.init(this@FullStatisticsScreen) }
        LaunchedEffect(state.query, matches, ranking) { listState.scrollToItem(0) }

        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                TopAppBar(
                    title = { Text("All $label") },
                    navigationIcon = {
                        IconButton(onClick = { navigator.pop() }) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        titleContentColor = MaterialTheme.colorScheme.onPrimary,
                        navigationIconContentColor = MaterialTheme.colorScheme.onPrimary
                    )
                )
            }
        ) { padding ->
            Column(Modifier.fillMaxSize().padding(padding), horizontalAlignment = Alignment.CenterHorizontally) {
                Column(Modifier.fillMaxWidth().widthIn(max = 1000.dp).padding(horizontal = 16.dp)) {
                    OutlinedTextField(
                        value = state.query,
                        onValueChange = model::setQuery,
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        label = { Text("Search $label") },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) }
                    )
                    Text(
                        text = when {
                            ranking == null -> "Loading ranking"
                            state.query.isBlank() -> "$count ranked results"
                            state.isSearching -> "Searching"
                            else -> "$count matches of ${ranking.size} ranked results"
                        },
                        modifier = Modifier.padding(vertical = 12.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (metric == StatMetric.AVG_RATING) {
                        Text("Average rating includes only names linked to at least 3 films.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (state.isUpdating || state.isSearching) LinearProgressIndicator(Modifier.fillMaxWidth())
                }

                when {
                    state.isLoading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                    state.error != null -> Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                        Text(state.error.orEmpty())
                    }
                    ranking != null -> {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize().widthIn(max = 1000.dp),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            if (count == 0 && !state.isSearching) {
                                item {
                                    Text(
                                        if (state.query.isBlank()) "No results for this period."
                                        else "No names match your search.",
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            items(count, key = { index ->
                                "${entityType.name}:${ranking.nameAt(matches?.get(index) ?: index)}"
                            }) { index ->
                                val rankIndex = matches?.get(index) ?: index
                                val row = ranking.rowAt(rankIndex)
                                StatisticsResultCard(
                                    row = row,
                                    index = rankIndex,
                                    metric = metric,
                                    rows = scaleRows,
                                    avatarSize = 40.dp,
                                    maxBarWidth = 420.dp,
                                    onClick = {
                                        navigator.push(MovieCollectionScreen(
                                            type = CollectionType.BY_ENTITY,
                                            entityType = entityType.toCollectionEntityType(),
                                            entityName = row.name,
                                            range = range,
                                            year = year,
                                            month = month
                                        ))
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
