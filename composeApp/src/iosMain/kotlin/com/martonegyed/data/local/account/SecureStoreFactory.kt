package com.martonegyed.data.local.account

import com.russhwolf.settings.ExperimentalSettingsApi
import com.russhwolf.settings.ExperimentalSettingsImplementation
import com.russhwolf.settings.KeychainSettings
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import platform.Foundation.CFBridgingRetain
import platform.Foundation.CFBridgingRelease
import platform.Security.kSecAttrAccessible
import platform.Security.kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
import platform.Security.kSecAttrService

actual class SecureStoreFactory {
    actual fun create(namespace: String): SecureStore {
        validateStorageName(namespace)
        return KeychainSecureStore("com.martonegyed.cinegraph.auth.$namespace")
    }
}

@OptIn(ExperimentalSettingsImplementation::class, ExperimentalSettingsApi::class, ExperimentalForeignApi::class)
private class KeychainSecureStore(private val service: String) : SecureStore {
    private suspend fun <T> access(key: String, block: (KeychainSettings) -> T): T = withContext(Dispatchers.Default) {
        validateStorageName(key)
        val retained = CFBridgingRetain(service)
        try {
            block(KeychainSettings(kSecAttrService to retained,
                kSecAttrAccessible to kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly))
        } catch (_: Exception) { throw SecureStorageException() }
        finally { CFBridgingRelease(retained) }
    }

    override suspend fun read(key: String): String? = access(key) { it.getStringOrNull(key) }
    override suspend fun write(key: String, value: String) = access(key) { it.putString(key, value) }
    override suspend fun remove(key: String) = access(key) { it.remove(key) }
}
