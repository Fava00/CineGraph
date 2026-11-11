package com.martonegyed.data.local.account

import com.sun.jna.Platform
import com.sun.jna.platform.win32.Crypt32Util
import com.sun.jna.platform.win32.WinCrypt
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

actual class SecureStoreFactory(private val directory: File = File(System.getProperty("user.home"), ".cinegraph/secure")) {
    actual fun create(namespace: String): SecureStore {
        validateStorageName(namespace)
        return WindowsSecureStore(File(directory, "auth-$namespace"), namespace)
    }
}

private class WindowsSecureStore(private val directory: File, private val namespace: String) : SecureStore {
    private val mutex = Mutex()

    private fun file(key: String): File {
        check(Platform.isWindows()) { "Secure desktop storage currently requires Windows" }
        validateStorageName(key)
        return File(directory, key)
    }

    override suspend fun read(key: String): String? = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                val target = file(key)
                if (!target.exists()) return@withLock null
                Crypt32Util.cryptUnprotectData(target.readBytes(), "$namespace.$key".toByteArray(), WinCrypt.CRYPTPROTECT_UI_FORBIDDEN, null)
                    .toString(Charsets.UTF_8)
            } catch (_: Exception) { throw SecureStorageException() }
        }
    }

    override suspend fun write(key: String, value: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            try {
                val target = file(key)
                check(directory.isDirectory || directory.mkdirs())
                val encrypted = Crypt32Util.cryptProtectData(value.toByteArray(Charsets.UTF_8), "$namespace.$key".toByteArray(),
                    WinCrypt.CRYPTPROTECT_UI_FORBIDDEN, "CineGraph", null)
                val temporary = Files.createTempFile(directory.toPath(), "auth-", ".tmp")
                try {
                    java.io.FileOutputStream(temporary.toFile()).use { it.write(encrypted); it.fd.sync() }
                    Files.move(temporary, target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } finally { Files.deleteIfExists(temporary) }
                Unit
            } catch (_: Exception) { throw SecureStorageException() }
        }
    }

    override suspend fun remove(key: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            try { Files.deleteIfExists(file(key).toPath()); Unit } catch (_: Exception) { throw SecureStorageException() }
        }
    }
}
