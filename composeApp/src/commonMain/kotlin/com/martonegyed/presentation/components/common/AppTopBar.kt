package com.martonegyed.presentation.components.common

import androidx.compose.foundation.layout.RowScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppTopBar(
    title: @Composable () -> Unit,
    navigationIcon: @Composable () -> Unit = {},
    showGlobalSearch: Boolean = false,
    actions: @Composable RowScope.() -> Unit = {}
) {
    val openSearch = LocalOpenGlobalSearch.current
    TopAppBar(
        title = title,
        navigationIcon = navigationIcon,
        actions = {
            if (showGlobalSearch && openSearch != null) {
                IconButton(onClick = { openSearch(null) }) {
                    Icon(Icons.Default.Search, contentDescription = "Search CineGraph")
                }
            }
            actions()
        },
        colors = appTopBarColors()
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun appTopBarColors() = TopAppBarDefaults.topAppBarColors(
    containerColor = MaterialTheme.colorScheme.background,
    scrolledContainerColor = MaterialTheme.colorScheme.background
)
