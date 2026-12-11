package com.martonegyed.presentation.account

import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.realtime.RealtimeChannel
import io.github.jan.supabase.realtime.broadcastFlow
import io.github.jan.supabase.realtime.channel
import io.github.jan.supabase.realtime.realtime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlin.time.Duration.Companion.milliseconds

internal suspend fun watchProfileSetupNotifications(client: SupabaseClient, ownerId: String, wake: () -> Unit) {
    while (currentCoroutineContext().isActive && client.auth.currentUserOrNull()?.id == ownerId) {
        val channel = client.channel("cinegraph:profile:$ownerId") { isPrivate = true }
        try {
            coroutineScope {
                launch(start = CoroutineStart.UNDISPATCHED) {
                    channel.broadcastFlow<JsonObject>("profile_completed").collect {
                        if (client.auth.currentUserOrNull()?.id == ownerId) wake()
                    }
                }
                launch(start = CoroutineStart.UNDISPATCHED) {
                    var subscribed = false
                    channel.status.collect { status ->
                        if (status == RealtimeChannel.Status.SUBSCRIBED) {
                            subscribed = true
                            if (client.auth.currentUserOrNull()?.id == ownerId) wake()
                        } else if (subscribed) {
                            error("Profile notification channel disconnected")
                        }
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
                runCatching { withTimeoutOrNull(3_000.milliseconds) { client.realtime.removeChannel(channel) } }
            }
        }
        delay(10_000.milliseconds)
    }
}
