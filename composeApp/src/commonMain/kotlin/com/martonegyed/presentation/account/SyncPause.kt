package com.martonegyed.presentation.account

import com.martonegyed.data.database.CineGraphDatabase
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds

data class SyncPauseStatus(
    val until: Long = 0,
    val paused: Boolean = false,
    val wifiOnly: Boolean = false,
    val network: SyncNetworkType = SyncNetworkType.UNKNOWN,
    val networkSupported: Boolean = false,
    val profileSetupRequired: Boolean = false
) {
    val waitingForWifi get() = wifiOnly && network != SyncNetworkType.WIFI
    val blocked get() = paused || waitingForWifi || profileSetupRequired
}

class SyncPause(
    private val database: CineGraphDatabase,
    job: Job,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val network: SyncNetwork = UnsupportedSyncNetwork(),
    private val profileSetupRequired: Boolean = false,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() }
) {
    private val scope = CoroutineScope(job + dispatcher)
    private val saved = database.syncPreferencesQueries.preferences().executeAsOne()
    private val mutable = MutableStateFlow(status(saved.pauseUntil, saved.wifiOnly == 1L))
    val state = mutable.asStateFlow()

    init {
        scope.launch {
            state.collectLatest { value ->
                while (currentCoroutineContext().isActive && value.until > 0 && mutable.value.until == value.until) {
                    val remaining = value.until - now()
                    if (remaining <= 0) {
                        mutable.update { current ->
                            if (current.until == value.until) status(
                                value.until,
                                current.wifiOnly
                            ) else current
                        }
                        break
                    }
                    delay(remaining.coerceAtMost(60_000).milliseconds)
                }
            }
        }
        scope.launch {
            network.state.collect { current ->
                mutable.update { it.copy(network = current) }
            }
        }
    }

    private fun status(until: Long, wifiOnly: Boolean) = SyncPauseStatus(
        until,
        until < 0 || until > now(),
        wifiOnly,
        network.state.value,
        network.supported,
        profileSetupRequired
    )

    fun pause(durationMillis: Long?) {
        require(durationMillis == null || durationMillis > 0)
        val until = durationMillis?.let { now() + it } ?: -1L
        database.syncPreferencesQueries.setPauseUntil(until)
        mutable.update { status(until, it.wifiOnly) }
    }

    fun resume() {
        database.syncPreferencesQueries.setPauseUntil(0)
        mutable.update { status(0, it.wifiOnly) }
    }

    fun setWifiOnly(value: Boolean) {
        require(!value || network.supported)
        database.syncPreferencesQueries.setWifiOnly(if (value) 1 else 0)
        mutable.update { status(it.until, value) }
    }

    fun allowed(): Boolean {
        val current = mutable.value
        return !profileSetupRequired && !(current.until < 0 || current.until > now()) && (!current.wifiOnly || network.current() == SyncNetworkType.WIFI)
    }

    fun requireAllowed() {
        if (!allowed()) throw SyncPausedException()
    }
}

class SyncPausedException : Exception()
