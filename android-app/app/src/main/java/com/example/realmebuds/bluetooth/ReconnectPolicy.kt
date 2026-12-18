package com.example.realmebuds.bluetooth

/**
 * Retry schedule for the bounded auto-reconnect: back off from 5 s, doubling
 * up to a 30 s cap, and give up once the 60 s budget is spent.
 *
 * Mirrors the Windows app's `t200x_reconnect.retry_delays`; the caller owns
 * the elapsed-time budget, this only decides the next delay.
 */
object ReconnectPolicy {

    /** Delay before the first retry. */
    private const val FIRST_DELAY_MS = 5_000L

    /** Longest gap between two attempts. */
    private const val MAX_DELAY_MS = 30_000L

    /** Whole reconnect budget: no new attempt starts after this. */
    private const val GIVE_UP_MS = 60_000L

    /**
     * The delay before the next attempt, given [elapsedMs] since the first
     * attempt and the [lastDelayMs] used (0 before any retry), or null when
     * the budget is spent and the reconnect should stop.
     */
    fun nextRetryDelay(elapsedMs: Long, lastDelayMs: Long): Long? = when {
        elapsedMs >= GIVE_UP_MS -> null
        lastDelayMs == 0L -> FIRST_DELAY_MS
        else -> minOf(lastDelayMs * 2, MAX_DELAY_MS)
    }
}
