package com.martonegyed.presentation.account

import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.auth.status.SessionStatus
import io.github.jan.supabase.realtime.RealtimeChannel
import io.github.jan.supabase.realtime.broadcastFlow
import io.github.jan.supabase.realtime.channel
import io.github.jan.supabase.realtime.realtime
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.serialization.json.JsonObject
import kotlin.time.Duration.Companion.milliseconds

internal class AccountRealtimeSubscription(
    private val client: SupabaseClient,
    private val ownerId: String,
    lifetime: LibraryLifetime,
    private val wake: () -> Unit,
    private val connected: () -> Unit,
    private val syncPause: SyncPause
) {
    private val scope = CoroutineScope(lifetime.job + Dispatchers.Default)

    @OptIn(ExperimentalCoroutinesApi::class)
    fun start() {
        scope.launch {
            combine(client.auth.sessionStatus, syncPause.state) { status, pause -> status to pause }
                .collectLatest { (status, pause) ->
                    if (pause.blocked || !syncPause.allowed() || status !is SessionStatus.Authenticated || status.session.user?.id != ownerId) return@collectLatest
                    while (currentCoroutineContext().isActive) {
                        if (!syncPause.allowed()) break
                        val channel = client.channel("cinegraph:library:$ownerId") { isPrivate = true }
                        try {
                            coroutineScope {
                                launch(start = CoroutineStart.UNDISPATCHED) {
                                    channel.broadcastFlow<JsonObject>("changed").collect {
                                        if (client.auth.currentUserOrNull()?.id == ownerId) wake()
                                    }
                                }
                                launch(start = CoroutineStart.UNDISPATCHED) {
                                    channel.status.collect {
                                        if (it == RealtimeChannel.Status.SUBSCRIBED && client.auth.currentUserOrNull()?.id == ownerId) connected()
                                    }
                                }
                                withTimeout(15_000.milliseconds) { channel.subscribe(blockUntilSubscribed = true) }
                                awaitCancellation()
                            }
                        } catch (error: CancellationException) {
                            if (!currentCoroutineContext().isActive) throw error
                        } catch (_: Exception) {
                        } finally {
                            withContext(NonCancellable) {
                                if (!syncPause.allowed()) client.realtime.disconnect()
                                runCatching {
                                    withTimeoutOrNull(3_000.milliseconds) {
                                        client.realtime.removeChannel(
                                            channel
                                        )
                                    }
                                }
                            }
                        }
                        delay(30_000.milliseconds)
                    }
                }
        }
    }
}
