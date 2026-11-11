package com.martonegyed.presentation.account

import co.touchlab.kermit.Logger
import kotlin.native.Platform

internal actual fun recordSyncCheckTiming(timing: SyncCheckTiming) {
    if (Platform.isDebugBinary) Logger.withTag("CineGraphSync").i { timing.logMessage() }
}
