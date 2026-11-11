package com.martonegyed.presentation.account

internal actual fun recordSyncCheckTiming(timing: SyncCheckTiming) {
    if (java.lang.Boolean.getBoolean("cinegraph.syncTiming")) {
        System.err.println("CineGraphSync ${timing.logMessage()}")
    }
}
