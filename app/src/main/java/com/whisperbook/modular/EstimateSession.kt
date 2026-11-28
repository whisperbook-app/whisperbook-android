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
 * The quick estimate's run for the whole app process, as [BenchmarkSession] is for the full
 * benchmark: a rotation recreates the activity without stopping it. It never runs beside the full
 * benchmark.
 */
internal object EstimateSession {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null

    /** What is being timed now, or null. */
    var step by mutableStateOf<QuickEstimate.Step?>(null)
        private set

    /** Why the last estimate could not start or did not finish; null when none. */
    var message by mutableStateOf<String?>(null)

    /** Grows when an estimate ends: the screen reads it again. */
    var changes by mutableIntStateOf(0)
        private set

    val running: Boolean
        get() = job?.isActive == true

    fun start(context: Context, playing: Boolean) {
        if (running || BenchmarkSession.running) return
        val app = context.applicationContext
        job =
            scope.launch {
                message = null
                step = QuickEstimate.Step.Probes
                val awake = KeepAwake.of(app, "whisperbook:estimate").apply { hold() }
                try {
                    QuickEstimate(NativeComposition(app)).run(playing) { s ->
                        scope.launch { step = s }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    message = e.message
                } finally {
                    withContext(NonCancellable) {
                        awake.release()
                        step = null
                        changes++
                    }
                }
            }
    }
}
