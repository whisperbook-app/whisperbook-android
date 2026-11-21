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

    /**
     * Whether a rejected command lost a revision race, from its receipt's error. The Conductor files
     * every `*_conflict` (and `stale_*`, `book_exists`) under code `conflict` and keeps the kind as
     * the message's prefix, so the message decides; only a revision conflict is worth a retry.
     */
    fun isRevisionConflict(code: String?, message: String?): Boolean =
        code == "revision_conflict" || message?.startsWith("revision_conflict:") == true

    /** Waits before the next attempt of [kind] and says so in logcat (tag `WhisperbookCommandRetry`). */
    fun pauseAfter(kind: String, attempt: Int) {
        val pause = pauseAfterConflict(attempt)
        android.util.Log.i("WhisperbookCommandRetry", "$kind lost a revision race; attempt ${attempt + 2} of $ATTEMPTS in $pause ms")
        Thread.sleep(pause)
    }
}
