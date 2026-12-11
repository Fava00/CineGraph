@file:Suppress("EXPECT_ACTUAL_CLASSIFIERS_ARE_IN_BETA_WARNING")

package com.martonegyed.data.local.account

interface SecureStore {
    suspend fun read(key: String): String?
    suspend fun write(key: String, value: String)
    suspend fun remove(key: String)
}

expect class SecureStoreFactory {
    fun create(namespace: String): SecureStore
}

class SecureStorageException : Exception("Secure account storage is unavailable. Your local library has not been removed.")

internal fun validateStorageName(value: String) {
    require(Regex("[A-Za-z0-9][A-Za-z0-9.-]*").matches(value)) { "Invalid secure storage name" }
}
