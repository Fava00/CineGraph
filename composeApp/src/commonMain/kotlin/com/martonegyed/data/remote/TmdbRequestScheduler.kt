package com.martonegyed.data.remote

import io.ktor.client.statement.HttpResponse
import io.ktor.http.fromHttpToGmtDate
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds

object TmdbBulkRequest : AbstractCoroutineContextElement(Key) {
    object Key : CoroutineContext.Key<TmdbBulkRequest>
}

data class TmdbRequestStatus(val cooldownUntil: Long = 0, val error: String? = null)

class TmdbRequestScheduler(
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val jitter: () -> Long = { Random.nextLong(100, 351) }
) {
    private class Ticket(val key: String, var interactive: Boolean)

    private val lock = Mutex()
    private val queue = mutableListOf<Ticket>()
    private var active = 0
    private var nextStart = 0L
    private var cooldownUntil = 0L
    private var interactiveStreak = 0
    private val changed = MutableStateFlow(0L)
    private val failures = mutableSetOf<String>()
    private val promotions = mutableMapOf<String, Int>()
    private val mutable = MutableStateFlow(TmdbRequestStatus())
    val state = mutable.asStateFlow()

    suspend fun promote(key: String) = lock.withLock {
        promotions[key] = (promotions[key] ?: 0) + 1
        queue.filter { it.key == key }.forEach { it.interactive = true }
        changed.value++
    }

    suspend fun releasePromotion(key: String) = lock.withLock {
        val remaining = (promotions[key] ?: 1) - 1
        if (remaining == 0) promotions.remove(key) else promotions[key] = remaining
    }

    private suspend fun acquire(key: String) {
        val ticket = Ticket(key, currentCoroutineContext()[TmdbBulkRequest.Key] == null)
        lock.withLock {
            if (key in promotions) ticket.interactive = true
            queue.add(ticket)
            changed.value++
        }
        try {
            while (true) {
                var wait = Long.MAX_VALUE
                val (acquired, revision) = lock.withLock {
                    val time = now()
                    mutable.value = mutable.value.copy(cooldownUntil = cooldownUntil)
                    val eligible = queue.filter { active < if (it.interactive) 40 else 36 }
                    val preferred = if (interactiveStreak >= 8) eligible.firstOrNull { !it.interactive } else null
                    val first = preferred ?: eligible.firstOrNull { it.interactive } ?: eligible.firstOrNull()
                    if (first === ticket) wait = (maxOf(nextStart, cooldownUntil) - time).coerceAtLeast(0)
                    val ready = wait == 0L
                    if (ready) {
                        queue.remove(ticket)
                        active++
                        nextStart = time + 25
                        interactiveStreak = if (ticket.interactive) interactiveStreak + 1 else 0
                        changed.value++
                    }
                    ready to changed.value
                }
                if (acquired) return
                withTimeoutOrNull(wait.milliseconds) { changed.first { it != revision } }
            }
        } finally {
            withContext(NonCancellable) { lock.withLock { queue.remove(ticket); changed.value++ } }
        }
    }

    suspend fun execute(key: String, request: suspend () -> HttpResponse): HttpResponse {
        repeat(3) { attempt ->
            acquire(key)
            try {
                val response = request()
                if (response.status.value != 429) {
                    if (response.status.value in 200..299) lock.withLock {
                        failures.remove(key)
                        if (failures.isEmpty()) mutable.value = mutable.value.copy(error = null)
                    }
                    return response
                }
                val supplied = response.headers["Retry-After"]
                val wait = supplied?.trim()?.toLongOrNull()?.takeIf { it >= 0 }
                    ?.let { it.coerceAtMost(Long.MAX_VALUE / 1000) * 1000 }
                    ?: supplied?.let {
                        runCatching { it.fromHttpToGmtDate().timestamp - now() }.getOrNull()?.coerceAtLeast(0)
                    }
                    ?: ((1_000L shl attempt) + jitter())
                lock.withLock {
                    cooldownUntil = maxOf(cooldownUntil, now() + wait.coerceAtMost(Long.MAX_VALUE - now()))
                    if (attempt == 2) failures.add(key)
                    mutable.value = TmdbRequestStatus(
                        cooldownUntil,
                        if (failures.isNotEmpty()) "TMDB is busy. Unfinished movie details remain available for retry." else null
                    )
                    changed.value++
                }
            } finally {
                withContext(NonCancellable) { lock.withLock { active--; changed.value++ } }
            }
        }
        throw IllegalStateException("TMDB request retry limit reached")
    }
}
