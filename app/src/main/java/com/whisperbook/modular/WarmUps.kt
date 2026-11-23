package com.whisperbook.modular

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * The warm-ups a waiting worker starts beside a chapter's import: the closure check of the chapter's
 * character files, and Cast's read of what its reconciliation will read. They only fill this process's
 * caches, and they outlive the wait. The worker waits for them only before it accepts the chapter's new
 * characters, the one step that reads what both warm.
 *
 * App 1.5.21 waited for both once the import had ended. On the phone each took about 20 s at background
 * priority against the import's 15 s, so a chapter with no new character waited 7.2 s for work it did not
 * need (whisperbook-speaker-model, phase 4, step 5). A check the worker makes in the meantime still waits
 * for the warm one, through `GrantDiscovery.discover`'s lock, and then finds its caches warm.
 *
 * They run at background priority so as not to slow the import. Once it has ended, they are in the
 * worker's way instead: [hurry] gives those still running their thread's normal priority back. With 1.5.26
 * the closure check ended 9 s after the import at a chapter with no new character, and the worker's first
 * check waited 6 s for it (the merge queue's P5).
 */
internal class WarmUps(
    private val scope: CoroutineScope,
    private val threadId: () -> Int = { android.os.Process.myTid() },
    private val raise: (Int) -> Unit = {
        android.os.Process.setThreadPriority(it, android.os.Process.THREAD_PRIORITY_DEFAULT)
    },
) {
    @Volatile private var job: Job? = null
    /** The threads of the tasks still running, by task. */
    private val threads = ConcurrentHashMap<Int, Int>()

    /** Whether warm-ups started here are still running. */
    val running: Boolean
        get() = job?.isActive == true

    /**
     * Starts [tasks] side by side in [scope] and returns at once. Starts nothing, and returns false, while
     * the last ones still run: they warm the same book's files. A task's failure ends only that task, and
     * is the later real step's to report.
     */
    fun start(vararg tasks: suspend () -> Unit): Boolean {
        if (running) return false
        threads.clear()
        job =
            scope.launch {
                tasks.forEachIndexed { index, task ->
                    launch {
                        threads[index] = threadId()
                        try {
                            task()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Throwable) {
                        } finally {
                            threads.remove(index)
                        }
                    }
                }
            }
        return true
    }

    /**
     * Gives the threads of the warm-ups still running their normal priority back, for the rest of each
     * task. Returns how many it raised. A task that sets its own priority sets it back when it ends.
     */
    fun hurry(): Int {
        var raised = 0
        for (thread in threads.values.toSet()) {
            runCatching { raise(thread) }.onSuccess { raised++ }
        }
        return raised
    }

    /** Waits for the warm-ups still running, if any. Returns how long it waited, in milliseconds. */
    suspend fun await(): Long {
        val running = job?.takeIf { it.isActive } ?: return 0
        val started = System.nanoTime()
        running.join()
        return (System.nanoTime() - started) / 1_000_000
    }
}
