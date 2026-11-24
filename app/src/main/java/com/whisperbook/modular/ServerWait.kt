package com.whisperbook.modular

import java.net.URI
import java.util.concurrent.CancellationException

/** How a paired server is named to the listener: by its host. */
internal object ServerName {
    fun of(server: String): String =
        runCatching { URI(server).host }.getOrNull()?.takeIf { it.isNotEmpty() } ?: server
}

/** An interrupted call, as HttpURLConnection reports one; a timeout is not an interruption. */
internal fun isInterruption(e: Exception): Boolean =
    e is InterruptedException ||
        e is java.nio.channels.FileLockInterruptionException ||
        (e is java.io.InterruptedIOException && e !is java.net.SocketTimeoutException)

/**
 * Waits for a server a step needs, and tries the same step again: [StageRouting.backoffMillis] between
 * tries, with no limit, until [active] says the service has stopped. Capabilities are asked for again
 * before each try, so that a server that gains the book's model files, or a feature, is noticed.
 */
internal class ServerWait(
    private val active: () -> Boolean,
    private val waiting: (String) -> Unit,
    private val refresh: () -> Unit,
    private val resumed: () -> Unit,
    private val sleep: (Long) -> Unit = { sleepWhile(active, it) },
) {
    fun <T> run(step: () -> T): T {
        var attempt = 0
        var waited = false
        while (true) {
            try {
                val result = step()
                if (waited) resumed()
                return result
            } catch (e: WaitingForServer) {
                waited = true
                waiting(e.server)
                sleep(StageRouting.backoffMillis(attempt++))
                if (!active()) throw CancellationException("The service stopped while waiting for ${e.server}")
                refresh()
            }
        }
    }

    private companion object {
        /** Sleeps in short slices so that a stop is seen within a quarter of a second. */
        fun sleepWhile(active: () -> Boolean, millis: Long) {
            var left = millis
            while (left > 0 && active()) {
                val slice = minOf(left, 250L)
                try {
                    Thread.sleep(slice)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw CancellationException("Interrupted while waiting for the server")
                }
                left -= slice
            }
        }
    }
}
