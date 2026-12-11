package com.martonegyed.core.util

import android.content.Context
import android.content.pm.ApplicationInfo
import android.net.Uri
import io.github.vinceglb.filekit.core.PlatformFile

lateinit var appContext: Context

internal val isAppDebuggable: Boolean
    get() = ::appContext.isInitialized && (appContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0

actual suspend fun writePickedFile(file: PlatformFile, bytes: ByteArray) {
    val uriField = file::class.java.getDeclaredField("uri")
    uriField.isAccessible = true
    val uri = uriField.get(file) as Uri

    appContext.contentResolver.openOutputStream(uri)?.use { output ->
        output.write(bytes)
        output.flush()
    } ?: error("Could not open output stream")
}
