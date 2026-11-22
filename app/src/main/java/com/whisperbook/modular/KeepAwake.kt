package com.whisperbook.modular

import android.content.Context
import android.os.PowerManager
import android.os.SystemClock

/**
 * Keeps the CPU running while a worker has work. A foreground service keeps its process alive, but with the
 * screen off the phone suspends the CPU between wake-ups, and in Doze runs it a few seconds a minute. On the
 * owner's phone that took preparation from 1.2 to 0.14 s of audio per second (whisperbook-speaker-model,
 * phase 4).
 *
 * [hold] takes a partial wake lock that lapses by itself [lapseMs] later, so a worker that hangs does not
 * keep the phone awake for long. Thirty minutes leaves room for a long step that reports no progress, such as
 * one Cast call on a long chapter. [renew] is called on progress: it takes the lock again for another
 * [lapseMs], at most once per [renewMs], and only while the worker holds it. [release] lets the CPU sleep.
 */
internal class KeepAwake(
    private val lock: Lock,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val lapseMs: Long = 30 * 60_000L,
    private val renewMs: Long = 60_000L,
) {
    interface Lock {
        fun acquire(timeoutMs: Long)
        fun release()
    }

    private var held = false
    private var taken = 0L

    @Synchronized
    fun hold() {
        lock.acquire(lapseMs)
        taken = clock()
        held = true
    }

    @Synchronized
    fun renew() {
        if (held && clock() - taken >= renewMs) hold()
    }

    @Synchronized
    fun release() {
        if (!held) return
        held = false
        lock.release()
    }

    companion object {
        /** A partial wake lock named [tag], which is what `dumpsys power` and battery statistics show. */
        fun of(context: Context, tag: String): KeepAwake {
            val wakeLock =
                context
                    .getSystemService(PowerManager::class.java)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, tag)
                    // One hold, one release: a renewal extends the same hold instead of stacking another.
                    .apply { setReferenceCounted(false) }
            return KeepAwake(
                object : Lock {
                    override fun acquire(timeoutMs: Long) = wakeLock.acquire(timeoutMs)
                    override fun release() = wakeLock.release()
                }
            )
        }
    }
}
