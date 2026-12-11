@file:OptIn(ExperimentalNativeApi::class)

package com.martonegyed.presentation.account

import co.touchlab.kermit.Logger
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.Platform

internal actual fun recordSyncCheckTiming(timing: SyncCheckTiming) {
    if (Platform.isDebugBinary) Logger.withTag("CineGraphSync").i { timing.logMessage() }
}

internal actual fun recordViewingSyncDiagnostic(diagnostic: ViewingSyncDiagnostic) {
    if (Platform.isDebugBinary) Logger.withTag("CineGraphSync").i { diagnostic.logMessage() }
}

internal actual fun viewingSyncDiagnosticsEnabled() = Platform.isDebugBinary

internal actual fun recordViewingUploadTiming(message: String) {
    if (Platform.isDebugBinary) Logger.withTag("CineGraphSync").i { message }
}
