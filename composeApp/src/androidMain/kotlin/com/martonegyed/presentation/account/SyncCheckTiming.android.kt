package com.martonegyed.presentation.account

import android.util.Log
import com.martonegyed.BuildConfig

internal actual fun recordSyncCheckTiming(timing: SyncCheckTiming) {
    if (BuildConfig.DEBUG) Log.i("CineGraphSync", timing.logMessage())
}
