package com.martonegyed.data.local.account

import kotlin.time.ExperimentalTime
import kotlin.time.Instant

@OptIn(ExperimentalTime::class)
internal fun sameViewingTimestamp(a: String?, b: String?): Boolean = a == b || (a != null && b != null &&
    runCatching { Instant.parse(a) == Instant.parse(b) }.getOrDefault(false))

@OptIn(ExperimentalTime::class)
internal fun distinctViewingTimestamps(a: String?, b: String?): Boolean = a != null && b != null &&
    runCatching { Instant.parse(a) != Instant.parse(b) }.getOrDefault(false)
