package com.cyber6.client

/**
 * v1.3.4 — the hero's session-duration formatting, extracted
 * pure so it is JVM-tested (XrayTestMain).
 *
 * The duration itself is not new (the status sub-line has
 * carried "Session mm:ss" since v0.8); v1.3.4 moves it next
 * to the «Connected» headline as its own view, driven by the
 * same 1 s tick and the same [CoreState.startedAtMillis]
 * the sub-line used. Format: under an hour "mm:ss" (both
 * fields zero-padded), at/over an hour "h:mm:ss" (hours not
 * padded, minutes/seconds padded) — the exact shape the
 * sub-line has always shown.
 */
object SessionTimer {

    /** Format a duration in whole seconds; negatives clamp to zero. */
    fun format(totalSec: Int): String {
        val s = totalSec.coerceAtLeast(0)
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return if (h > 0) String.format("%d:%02d:%02d", h, m, sec)
        else String.format("%02d:%02d", m, sec)
    }

    /** Elapsed session duration between two epoch-millis stamps. */
    fun formatElapsed(startedAtMillis: Long, nowMillis: Long): String {
        val elapsedSec = ((nowMillis - startedAtMillis) / 1000)
            .coerceAtLeast(0L)
        return format(elapsedSec.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
    }
}
