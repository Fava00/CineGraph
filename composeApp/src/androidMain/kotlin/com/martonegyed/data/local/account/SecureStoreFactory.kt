package com.martonegyed.data.local.account

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@Suppress("EXPECT_ACTUAL_CLASSIFIERS_ARE_IN_BETA_WARNING")
actual class SecureStoreFactory(private val context: Context) {
    actual fun create(namespace: String): SecureStore {
        validateStorageName(namespace)
        return AndroidSecureStore(File(context.noBackupFilesDir, "auth-$namespace"), "cinegraph.auth.$namespace")
    }
}

private class AndroidSecureStore(private val directory: File, private val alias: String) : SecureStore {
    private val mutex = Mutex()

    private fun file(key: String): AtomicFile {
        validateStorageName(key)
        return AtomicFile(File(directory, key))
    }

    private fun secretKey(create: Boolean): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        check(create)
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build())
            generateKey()
        }
    }

    override suspend fun read(key: String): String? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val target = file(key)
            if (!target.baseFile.exists() && !File(target.baseFile.path + ".bak").exists()) return@withLock null
            try {
                val bytes = target.readFully()
                check(bytes.size >= 29 && bytes[0] == 1.toByte())
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, secretKey(false), GCMParameterSpec(128, bytes.copyOfRange(1, 13)))
                cipher.updateAAD("$alias.$key".toByteArray(Charsets.UTF_8))
                cipher.doFinal(bytes.copyOfRange(13, bytes.size)).toString(Charsets.UTF_8)
            } catch (_: Exception) { throw SecureStorageException() }
        }
    }

    override suspend fun write(key: String, value: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                check(directory.isDirectory || directory.mkdirs())
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, secretKey(true))
                cipher.updateAAD("$alias.$key".toByteArray(Charsets.UTF_8))
                val bytes = byteArrayOf(1) + cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
                val target = file(key)
                val stream = target.startWrite()
                try {
                    stream.write(bytes)
                    target.finishWrite(stream)
                } catch (error: Exception) {
                    target.failWrite(stream)
                    throw error
                }
            } catch (_: Exception) { throw SecureStorageException() }
        }
    }

    override suspend fun remove(key: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                val target = file(key)
                target.delete()
                check(!target.baseFile.exists())
            } catch (_: Exception) { throw SecureStorageException() }
        }
    }
}
