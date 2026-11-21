package com.whisperbook.modular

/**
 * How a Conductor command retries a revision conflict. While a story plays, the player writes a
 * few commands at each passage change (about seven of ~20 ms on an emulator, measured), so a
 * worker that retries at once can lose every attempt to the same burst. It waits longer each time.
 */
internal object CommandRetry {
    const val ATTEMPTS = 6

    /** The pause after the conflicting [attempt], from zero: 50 ms, doubling, at most 800 ms. */
    fun pauseAfterConflict(attempt: Int): Long = (50L shl attempt.coerceIn(0, 4)).coerceAtMost(800L)
}
