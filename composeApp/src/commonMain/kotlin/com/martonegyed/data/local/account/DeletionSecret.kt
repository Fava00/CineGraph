package com.martonegyed.data.local.account

internal expect fun fillDeletionSecret(bytes: ByteArray)

internal fun newDeletionSecret(): String = ByteArray(32).let { bytes ->
    fillDeletionSecret(bytes)
    bytes.toHexString()
}

internal fun isDeletionSecret(value: String): Boolean =
    value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' }
