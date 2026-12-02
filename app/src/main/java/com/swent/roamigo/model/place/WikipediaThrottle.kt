package com.swent.roamigo.model.place

import java.io.IOException

/** How long to leave Wikipedia alone when it gives no `Retry-After`. */
internal const val DEFAULT_PAUSE_MILLIS = 60_000L

/**
 * The longest pause that a `Retry-After` can ask for, so that one answer cannot silence a lookup.
 */
internal const val MAX_PAUSE_MILLIS = 5 * 60_000L

/** Wikipedia refused a request, asking not to be bothered for [pauseMillis]. */
internal class WikipediaThrottled(val pauseMillis: Long) : IOException()

/**
 * The wait Wikipedia asked for in a `Retry-After` of seconds, within one second and
 * [MAX_PAUSE_MILLIS]; [DEFAULT_PAUSE_MILLIS] when it is missing or not a number of seconds.
 */
internal fun pauseMillisOf(retryAfter: String?): Long =
    // Bounded before the multiplication, so that a huge value cannot wrap around.
    retryAfter?.trim()?.toLongOrNull()?.coerceIn(1L, MAX_PAUSE_MILLIS / 1000)?.times(1000)
        ?: DEFAULT_PAUSE_MILLIS
