package com.martonegyed.data.remote.account

import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.annotations.SupabaseInternal
import io.github.jan.supabase.postgrest.Postgrest
import io.github.jan.supabase.realtime.Realtime
import io.github.jan.supabase.auth.Auth
import io.github.jan.supabase.auth.FlowType
import io.github.jan.supabase.auth.MemoryCodeVerifierCache
import io.github.jan.supabase.auth.MemorySessionManager
import io.github.jan.supabase.auth.SessionManager
import io.github.jan.supabase.auth.CodeVerifierCache
import io.github.jan.supabase.createSupabaseClient
import io.github.jan.supabase.logging.LogLevel
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.header
import kotlin.time.Duration.Companion.seconds

@OptIn(SupabaseInternal::class)
internal fun createAccountClient(
    projectUrl: String,
    publishableKey: String,
    engine: HttpClientEngine? = null,
    sessionManager: SessionManager = MemorySessionManager(),
    codeVerifierCache: CodeVerifierCache = MemoryCodeVerifierCache(),
    persistSession: Boolean = false
): SupabaseClient = createSupabaseClient(projectUrl, publishableKey) {
    httpEngine = engine
    defaultLogLevel = LogLevel.NONE
    requestTimeout = 35.seconds
    httpConfig {
        defaultRequest { header("X-CineGraph-Film-Recovery", "1") }
        install(HttpTimeout) {
            connectTimeoutMillis = 10_000
            socketTimeoutMillis = 25_000
        }
    }
    install(Postgrest)
    install(Realtime)
    install(Auth) {
        flowType = FlowType.PKCE
        this.sessionManager = sessionManager
        this.codeVerifierCache = codeVerifierCache
        autoLoadFromStorage = false
        autoSaveToStorage = persistSession
        alwaysAutoRefresh = persistSession
        enableLifecycleCallbacks = false
    }
}
