package com.martonegyed.presentation.account

import android.util.Log
import com.martonegyed.BuildConfig

internal actual fun recordSyncCheckTiming(timing: SyncCheckTiming) {
    if (BuildConfig.DEBUG) Log.i("CineGraphSync", timing.logMessage())
}

internal actual fun recordViewingSyncDiagnostic(diagnostic: ViewingSyncDiagnostic) {
    if (BuildConfig.DEBUG) Log.i("CineGraphSync", diagnostic.logMessage())
}

internal actual fun viewingSyncDiagnosticsEnabled() = BuildConfig.DEBUG
