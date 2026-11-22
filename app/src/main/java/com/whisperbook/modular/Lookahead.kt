package com.whisperbook.modular

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext

/**
 * One piece of work prepared ahead on a lane of its own while the caller does something else. In preparation
 * it is the next passage's Voice work, done while the last passage's Conductor commands run
 * (whisperbook-speaker-model, phase 4, step 3).
 *
 * [start] begins the work for a key. [take] returns that work when asked for the same key; otherwise it drops
 * it and runs the asked work on the lane now. All work runs on the lane, so a one-thread lane runs one piece at
 * a time, and a dropped piece that is still in a blocking call finishes before the next one starts. A failure
 * ahead reaches only the caller that takes it.
 *
 * Only the caller that opened it with [scoped] may use it, from one coroutine.
 */
internal class Lookahead<T> private constructor(
    private val scope: CoroutineScope,
    private val lane: CoroutineDispatcher,
) {
    data class Counts(val used: Int, val dropped: Int)

    private var key: String? = null
    private var ahead: Deferred<T>? = null

    /** How often work ahead was used, and how often it was dropped. */
    var counts = Counts(used = 0, dropped = 0)
        private set

    /** Begins [work] for [key] on the lane, dropping any earlier work ahead. */
    fun start(key: String, work: suspend () -> T) {
        drop()
        this.key = key
        ahead = scope.async(lane) { work() }
    }

    /** The work started ahead for [key], or else [work] run on the lane now. */
    suspend fun take(key: String, work: suspend () -> T): T {
        val prepared = ahead?.takeIf { this.key == key }
        if (prepared != null) {
            ahead = null
            this.key = null
            counts = counts.copy(used = counts.used + 1)
            return prepared.await()
        }
        drop()
        return withContext(lane) { work() }
    }

    private fun drop() {
        ahead?.let {
            it.cancel()
            counts = counts.copy(dropped = counts.dropped + 1)
        }
        ahead = null
        key = null
    }

    companion object {
        /**
         * Runs [block] with a lookahead on [lane]. It returns, or throws, only once all work ahead has stopped,
         * dropped work included, even when [block] failed or was cancelled: a native call must not outlive the
         * worker that asked for it.
         */
        suspend fun <T> scoped(lane: CoroutineDispatcher, block: suspend (Lookahead<T>) -> Unit) =
            supervisorScope {
                val lookahead = Lookahead<T>(this, lane)
                try {
                    block(lookahead)
                } finally {
                    lookahead.drop()
                }
            }
    }
}
