package com.martonegyed.data.local.account

import java.security.SecureRandom

internal actual fun fillDeletionSecret(bytes: ByteArray) {
    SecureRandom().nextBytes(bytes)
}
