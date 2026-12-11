package com.martonegyed.presentation.account

internal actual fun recordSyncCheckTiming(timing: SyncCheckTiming) {
    if (java.lang.Boolean.getBoolean("cinegraph.syncTiming")) {
        System.err.println("CineGraphSync ${timing.logMessage()}")
    }
}

internal actual fun recordViewingSyncDiagnostic(diagnostic: ViewingSyncDiagnostic) {
    if (java.lang.Boolean.getBoolean("cinegraph.syncTiming")) System.err.println("CineGraphSync ${diagnostic.logMessage()}")
}

internal actual fun viewingSyncDiagnosticsEnabled() = java.lang.Boolean.getBoolean("cinegraph.syncTiming")

internal actual fun recordViewingUploadTiming(message: String) {
    if (java.lang.Boolean.getBoolean("cinegraph.syncTiming")) System.err.println("CineGraphSync $message")
}
