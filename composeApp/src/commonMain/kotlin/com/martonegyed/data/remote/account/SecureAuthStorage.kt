package com.martonegyed.data.remote.account

import com.martonegyed.data.local.account.SecureStore
import com.martonegyed.data.local.account.SecureStorageException
import com.martonegyed.domain.model.LibraryOwner
import io.github.jan.supabase.auth.CodeVerifierCache
import io.github.jan.supabase.auth.SessionManager
import io.github.jan.supabase.auth.user.UserSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json

class SecureSessionManager(private val store: SecureStore) : SessionManager {
    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    override suspend fun saveSession(session: UserSession) = mutex.withLock {
        protectedStorage {
            LibraryOwner.Account(requireNotNull(session.user?.id))
            require(session.accessToken.isNotBlank() && session.refreshToken.isNotBlank())
            store.write("session", json.encodeToString(session))
        }
    }

    override suspend fun loadSession(): UserSession? = mutex.withLock {
        protectedStorage {
            store.read("session")?.let { value ->
                json.decodeFromString<UserSession>(value).also {
                    LibraryOwner.Account(requireNotNull(it.user?.id))
                    require(it.accessToken.isNotBlank() && it.refreshToken.isNotBlank())
                }
            }
        }
    }

    override suspend fun deleteSession() = mutex.withLock {
        protectedStorage {
            store.remove("session")
            store.remove("pkce")
        }
    }
}

class SecureCodeVerifierCache(private val store: SecureStore) : CodeVerifierCache {
    override suspend fun saveCodeVerifier(codeVerifier: String) = protectedStorage { store.write("pkce", codeVerifier) }
    override suspend fun loadCodeVerifier(): String? = protectedStorage { store.read("pkce") }
    override suspend fun deleteCodeVerifier() = protectedStorage { store.remove("pkce") }
}

private suspend fun <T> protectedStorage(block: suspend () -> T): T = try {
    block()
} catch (error: CancellationException) {
    throw error
} catch (_: Exception) {
    throw SecureStorageException()
}
