package com.whisperbook.modular

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/**
 * The warm-ups a waiting worker starts beside a chapter's import: the closure check of the chapter's
 * character files, then Cast's read of what its reconciliation will read. They only fill this process's
 * caches, and they outlive the wait. The worker waits for them only before it accepts the chapter's new
 * characters, the one step that reads what both warm.
 *
 * App 1.5.21 waited for both once the import had ended. On the phone each took about 20 s at background
 * priority against the import's 15 s, so a chapter with no new character waited 7.2 s for work it did not
 * need (whisperbook-speaker-model, phase 4, step 5). A check the worker makes in the meantime still waits
 * for the warm one, through `GrantDiscovery.discover`'s lock, and then finds its caches warm.
 *
 * They run one after the other. Side by side (1.5.26, 1.5.27), the closure check took 22.5–24.4 s instead of
 * 1.5.20's 19 s, where it ran alone. At a chapter with no new character the worker's first check then waited
 * 3.2–5.3 s for it, against 0.2 s. That made the first take 2–3 s later than 1.5.20's (the merge queue's
 * chapter 18 runs and P7).
 *
 * Each runs at background priority, so as not to slow the import, and gives its thread its own priority
 * back when it ends. [hurry] raises the one running once the import has ended, since the worker's next check
 * waits for the closure check. The ones after it still start at background priority: with no new character,
 * the worker never needs Cast's. [await] raises the one running and starts the rest at normal priority,
 * since the worker is then waiting for all of them.
 *
 * A task is a blocking call. It must not suspend: its priority is its thread's.
 */
internal class WarmUps(
    private val scope: CoroutineScope,
    private val threadId: () -> Int = { android.os.Process.myTid() },
    private val priorityOf: (Int) -> Int = { android.os.Process.getThreadPriority(it) },
    private val setPriority: (Int, Int) -> Unit = { thread, priority ->
        android.os.Process.setThreadPriority(thread, priority)
    },
) {
    companion object {
        const val BACKGROUND = android.os.Process.THREAD_PRIORITY_BACKGROUND
        const val NORMAL = android.os.Process.THREAD_PRIORITY_DEFAULT
    }

    @Volatile private var job: Job? = null
    private val lock = Any()
    /** The thread of the task running now, if any. Guarded by [lock]. */
    private var thread: Int? = null
    /** Whether a caller waits for this set, so the tasks left start at normal priority. Guarded by [lock]. */
    private var urgent = false

    /** Whether warm-ups started here are still running. */
    val running: Boolean
        get() = job?.isActive == true

    /**
     * Starts [tasks] in [scope], one after the other, and returns at once. Starts nothing, and returns false,
     * while the last ones still run: they warm the same book's files. A task's failure ends only that task,
     * and is the later real step's to report.
     */
    fun start(vararg tasks: () -> Unit): Boolean {
        if (running) return false
        synchronized(lock) {
            urgent = false
            thread = null
        }
        job =
            scope.launch {
                for (task in tasks) {
                    ensureActive()
                    val id = threadId()
                    val own = runCatching { priorityOf(id) }.getOrDefault(NORMAL)
                    synchronized(lock) {
                        thread = id
                        runCatching { setPriority(id, if (urgent) NORMAL else BACKGROUND) }
                    }
                    try {
                        task()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Throwable) {
                    } finally {
                        synchronized(lock) {
                            thread = null
                            runCatching { setPriority(id, own) }
                        }
                    }
                }
            }
        return true
    }

    /**
     * Gives the warm-up running now its thread's normal priority, for the rest of that task; those after it
     * still start at background priority. Returns whether one was running and was raised.
     */
    fun hurry(): Boolean = synchronized(lock) { raiseRunning() }

    /**
     * Waits for the warm-ups left, if any, the one running raised and the rest started at normal priority.
     * Returns how long it waited, in milliseconds.
     */
    suspend fun await(): Long {
        val running = job?.takeIf { it.isActive } ?: return 0
        synchronized(lock) {
            urgent = true
            raiseRunning()
        }
        val started = System.nanoTime()
        running.join()
        return (System.nanoTime() - started) / 1_000_000
    }

    private fun raiseRunning(): Boolean {
        val id = thread ?: return false
        return runCatching { setPriority(id, NORMAL) }.isSuccess
    }
}
