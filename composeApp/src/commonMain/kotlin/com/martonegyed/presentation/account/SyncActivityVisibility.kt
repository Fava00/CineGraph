package com.martonegyed.presentation.account

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.milliseconds

@Composable
internal fun rememberVisibleSyncActivity(busy: Boolean, immediate: Boolean): Boolean {
    var delayed by remember { mutableStateOf(false) }
    LaunchedEffect(busy) {
        delayed = false
        if (busy) {
            delay(700.milliseconds)
            delayed = true
        }
    }
    return busy && (immediate || delayed)
}
