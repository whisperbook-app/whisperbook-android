package com.whisperbook.modular

import android.os.SystemClock

/**
 * Stops the reading after a chosen time, for a listener falling asleep (UX review, 2026-12-02).
 * The reading page sets it; [PlaybackService] reads it every second, fades the voice out over the
 * last [FADE_MS] and pauses. Both run in the app's main process, so one deadline serves both. Time
 * is the device's uptime clock, which a change of the wall clock does not move.
 */
internal object SleepTimer {
    /** The voice fades out over these last milliseconds rather than stopping mid-word. */
    const val FADE_MS = 8_000L

    /** What the listener can choose, in minutes. */
    val CHOICES = listOf(10, 20, 30, 45, 60)

    @Volatile private var deadline: Long? = null

    fun start(minutes: Int, now: Long = SystemClock.elapsedRealtime()) {
        deadline = now + minutes * 60_000L
    }

    fun stop() {
        deadline = null
    }

    /** Milliseconds until the reading stops; null when the timer is off. */
    fun remainingMs(now: Long = SystemClock.elapsedRealtime()): Long? =
        deadline?.let { (it - now).coerceAtLeast(0) }

    /** Minutes left as the player shows them: rounded up, so it says 1 until it stops. */
    fun minutesLeft(now: Long = SystemClock.elapsedRealtime()): Int? =
        remainingMs(now)?.let { ((it + 59_999) / 60_000).toInt() }

    /** The player's volume: full, then down to nothing over the last [FADE_MS]. */
    fun volume(now: Long = SystemClock.elapsedRealtime()): Float =
        remainingMs(now)?.let { (it.toFloat() / FADE_MS).coerceIn(0f, 1f) } ?: 1f

    /** True once the chosen time is over. */
    fun due(now: Long = SystemClock.elapsedRealtime()): Boolean = remainingMs(now) == 0L
}
