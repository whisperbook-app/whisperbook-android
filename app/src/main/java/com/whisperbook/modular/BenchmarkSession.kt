package com.whisperbook.modular

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The benchmark's run for the whole app process, not one activity: a rotation, a dark-mode switch
 * or a fold recreates the activity without cancelling the run. The screen reads its state; the
 * rest of the app asks [running] before it imports, opens a book, plays or switches packs.
 */
internal object BenchmarkSession {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null

    /** The pack being timed now, or null. */
    var module by mutableStateOf<String?>(null)
        private set

    /** Why the last run could not start or did not finish; null when none. */
    var message by mutableStateOf<String?>(null)

    /** Grows when a run ends: the screen and the open story are read again. */
    var changes by mutableIntStateOf(0)
        private set

    /** A run is going, or about to: other actions wait for it. */
    val running: Boolean
        get() = job?.isActive == true

    /** Starts a run unless [playing] or a worker is busy; [beforeRun] empties the player. */
    fun start(context: Context, playing: Boolean, beforeRun: () -> Unit) {
        if (running || EstimateSession.running) return
        val app = context.applicationContext
        job =
            scope.launch {
                val runner = BenchmarkRunner(NativeComposition(app), ModelPacks(app))
                val busy = withContext(Dispatchers.IO) { runner.busyReason(playing) }
                if (busy != null) {
                    message = busy
                    return@launch
                }
                message = null
                beforeRun()
                val awake = KeepAwake.of(app, "whisperbook:benchmark").apply { hold() }
                try {
                    withContext(Dispatchers.IO) { runner.run { m -> scope.launch { module = m } } }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    message = e.message
                } finally {
                    withContext(NonCancellable) {
                        awake.release()
                        module = null
                        changes++
                    }
                }
            }
    }

    fun cancel() {
        job?.cancel()
    }
}
