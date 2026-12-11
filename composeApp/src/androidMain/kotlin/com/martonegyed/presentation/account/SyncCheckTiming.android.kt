package com.martonegyed.presentation.account

import android.util.Log
import com.martonegyed.core.util.isAppDebuggable

internal actual fun recordSyncCheckTiming(timing: SyncCheckTiming) {
    if (isAppDebuggable) Log.i("CineGraphSync", timing.logMessage())
}

internal actual fun recordViewingSyncDiagnostic(diagnostic: ViewingSyncDiagnostic) {
    if (isAppDebuggable) Log.i("CineGraphSync", diagnostic.logMessage())
}

internal actual fun viewingSyncDiagnosticsEnabled() = isAppDebuggable

internal actual fun recordViewingUploadTiming(message: String) {
    if (isAppDebuggable) Log.i("CineGraphSync", message)
}
