package com.martonegyed.presentation.account

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.martonegyed.core.ui.CineGraphTheme
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.milliseconds

@Composable
fun StartupScreen() {
    var showProgress by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(500.milliseconds)
        showProgress = true
    }
    CineGraphTheme {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(
                Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Icon(
                    Icons.Default.BarChart, contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(56.dp)
                )
                Spacer(Modifier.height(16.dp))
                Text("CineGraph", style = MaterialTheme.typography.headlineMedium)
                Box(Modifier.padding(top = 24.dp).size(24.dp), contentAlignment = Alignment.Center) {
                    if (showProgress) CircularProgressIndicator(Modifier.fillMaxSize(), strokeWidth = 2.dp)
                }
            }
        }
    }
}
