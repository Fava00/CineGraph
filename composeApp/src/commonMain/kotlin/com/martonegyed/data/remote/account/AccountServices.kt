package com.martonegyed.data.remote.account

import com.martonegyed.data.local.account.SecureStoreFactory
import io.ktor.client.engine.HttpClientEngine

class AccountServices(projectUrl: String, publishableKey: String, storeFactory: SecureStoreFactory, engine: HttpClientEngine? = null) {
    val isConfigured = projectUrl.isNotEmpty()
    internal val storage by lazy {
        val namespace = if (isConfigured) projectUrl.removePrefix("https://") else "local-only"
        storeFactory.create(namespace)
    }
    val sessions by lazy { SecureSessionManager(storage) }
    val codeVerifiers by lazy { SecureCodeVerifierCache(storage) }
    private val clientDelegate = lazy {
        check(isConfigured) { "Supabase is not configured" }
        createAccountClient(projectUrl, publishableKey, engine = engine, sessionManager = sessions,
            codeVerifierCache = codeVerifiers, persistSession = true)
    }
    val client by clientDelegate

    suspend fun close() {
        if (clientDelegate.isInitialized()) client.close()
    }
}
