package com.martonegyed.data.local.account

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.Security.SecRandomCopyBytes
import platform.Security.errSecSuccess
import platform.Security.kSecRandomDefault

@OptIn(ExperimentalForeignApi::class)
internal actual fun fillDeletionSecret(bytes: ByteArray) {
    bytes.usePinned {
        check(SecRandomCopyBytes(kSecRandomDefault, bytes.size.convert(), it.addressOf(0)) == errSecSuccess)
    }
}
