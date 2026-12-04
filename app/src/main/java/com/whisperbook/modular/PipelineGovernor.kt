package com.whisperbook.modular

import android.app.ActivityManager
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PersistableBundle
import android.os.PowerManager
import androidx.core.content.ContextCompat
import org.json.JSONObject

/**
 * Runtime resource governor for the 4-process Android pipeline (ADR 0027).
 *
 * Enforces:
 * - RAM gate: parallel local `:import` + `:preparation` requires >= 2.5 GB available RAM
 *   and `!lowMemory`. Below that threshold, the processes stay strictly sequential and idle
 *   native models are released.
 * - Thermal thread scaling: supplies advisory `runtime_hints.num_threads` (4 when cool, 2 at
 *   `THERMAL_STATUS_LIGHT`, pause at `THERMAL_STATUS_MODERATE+`).
 * - Battery & charging policy: 15-minute lookahead on battery, full-chapter (60-minute) lookahead
 *   while charging, optional pause when battery < 20% unplugged, and WorkManager overnight
 *   charging preparation scheduling.
 */
internal class PipelineGovernor(private val telemetry: Telemetry) {
    interface Telemetry {
        fun availableRamBytes(): Long
        fun isLowMemory(): Boolean
        fun thermalStatus(): Int
        fun isCharging(): Boolean
        fun batteryPercent(): Int
    }

    data class PolicyDecision(
        val allowParallelImportAndPrep: Boolean,
        val recommendedThreads: Int,
        val lookaheadSeconds: Double,
        val pauseForLowBattery: Boolean,
        val shouldReleaseWarmModels: Boolean,
    )

    fun evaluate(
        pauseOnLowBatteryPref: Boolean = true,
        baseThreads: Int = DEFAULT_COOL_THREADS,
    ): PolicyDecision {
        val availRam = telemetry.availableRamBytes()
        val lowMem = telemetry.isLowMemory()
        val thermal = telemetry.thermalStatus()
        val charging = telemetry.isCharging()
        val batteryPct = telemetry.batteryPercent()

        val allowParallel = !lowMem && availRam >= PARALLEL_RAM_THRESHOLD_BYTES && thermal < THERMAL_MODERATE
        val threads =
            when {
                thermal >= THERMAL_MODERATE -> 1
                thermal >= THERMAL_LIGHT -> minOf(baseThreads, WARM_THREADS)
                lowMem || availRam < LOW_RAM_THREADS_THRESHOLD_BYTES -> minOf(baseThreads, WARM_THREADS)
                else -> baseThreads.coerceIn(1, MAX_THREADS)
            }
        val lookaheadSeconds =
            if (charging) CHARGING_LOOKAHEAD_SECONDS else BATTERY_LOOKAHEAD_SECONDS
        val pauseBattery =
            pauseOnLowBatteryPref && !charging && batteryPct in 1 until LOW_BATTERY_PERCENT
        val releaseWarm = lowMem || availRam < RELEASE_MODELS_RAM_THRESHOLD_BYTES

        return PolicyDecision(
            allowParallelImportAndPrep = allowParallel,
            recommendedThreads = threads,
            lookaheadSeconds = lookaheadSeconds,
            pauseForLowBattery = pauseBattery,
            shouldReleaseWarmModels = releaseWarm,
        )
    }

    fun allowParallelLocal(): Boolean = evaluate().allowParallelImportAndPrep

    fun runtimeHints(
        accelerator: String = "cpu",
        baseThreads: Int = DEFAULT_COOL_THREADS,
    ): JSONObject {
        val decision = evaluate(baseThreads = baseThreads)
        return JSONObject()
            .put("num_threads", decision.recommendedThreads)
            .put("accelerator", accelerator)
    }

    companion object {
        const val PARALLEL_RAM_THRESHOLD_BYTES = 2_500_000_000L
        const val LOW_RAM_THREADS_THRESHOLD_BYTES = 1_500_000_000L
        const val RELEASE_MODELS_RAM_THRESHOLD_BYTES = 1_200_000_000L
        const val DEFAULT_COOL_THREADS = 4
        const val WARM_THREADS = 2
        const val MAX_THREADS = 8
        const val THERMAL_LIGHT = 1
        const val THERMAL_MODERATE = 2
        const val BATTERY_LOOKAHEAD_SECONDS = 900.0 // 15 minutes
        const val CHARGING_LOOKAHEAD_SECONDS = 3600.0 // 60 minutes (full chapter ahead)
        const val LOW_BATTERY_PERCENT = 20
        const val OVERNIGHT_JOB_ID = 4207

        fun of(context: Context): PipelineGovernor {
            val app = context.applicationContext
            return PipelineGovernor(
                object : Telemetry {
                    override fun availableRamBytes(): Long {
                        val am = app.getSystemService(ActivityManager::class.java) ?: return 0L
                        val info = ActivityManager.MemoryInfo()
                        am.getMemoryInfo(info)
                        return info.availMem
                    }

                    override fun isLowMemory(): Boolean {
                        val am = app.getSystemService(ActivityManager::class.java) ?: return false
                        val info = ActivityManager.MemoryInfo()
                        am.getMemoryInfo(info)
                        return info.lowMemory
                    }

                    override fun thermalStatus(): Int {
                        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return 0
                        val pm = app.getSystemService(PowerManager::class.java) ?: return 0
                        return pm.currentThermalStatus
                    }

                    override fun isCharging(): Boolean {
                        val intent =
                            runCatching {
                                    app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                                }
                                .getOrNull() ?: return false
                        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
                        return status == BatteryManager.BATTERY_STATUS_CHARGING ||
                            status == BatteryManager.BATTERY_STATUS_FULL
                    }

                    override fun batteryPercent(): Int {
                        val intent =
                            runCatching {
                                    app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                                }
                                .getOrNull() ?: return 100
                        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
                        return if (level >= 0 && scale > 0) ((level * 100) / scale).coerceIn(0, 100) else 100
                    }
                }
            )
        }

        /**
         * Enqueues a system [JobScheduler] job that runs audio preparation for [bookId] only when
         * the phone is plugged in and battery is not low (ADR 0027 overnight charging preparation).
         */
        fun scheduleOvernightPreparation(context: Context, bookId: String) {
            val app = context.applicationContext
            val scheduler = app.getSystemService(JobScheduler::class.java) ?: return
            val extras = PersistableBundle().apply { putString("book_id", bookId) }
            val job =
                JobInfo.Builder(
                        OVERNIGHT_JOB_ID,
                        ComponentName(app, OvernightPreparationJobService::class.java),
                    )
                    .setRequiresCharging(true)
                    .setRequiresBatteryNotLow(true)
                    .setExtras(extras)
                    .build()
            scheduler.schedule(job)
        }

        fun cancelOvernightPreparation(context: Context) {
            context.applicationContext
                .getSystemService(JobScheduler::class.java)
                ?.cancel(OVERNIGHT_JOB_ID)
        }
    }
}

/**
 * System [JobService] that kicks off charging-time preparation once OS constraints are met.
 */
class OvernightPreparationJobService : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        val bookId = params.extras.getString("book_id") ?: return false
        val host = NativeComposition(applicationContext)
        if (host.currentBookId() != bookId) return false
        if (GenerationPause.paused(host.home, bookId)) return false
        val intent =
            Intent(applicationContext, PreparationService::class.java)
                .putExtra("book_id", bookId)
                .putExtra("overnight", true)
        runCatching { ContextCompat.startForegroundService(applicationContext, intent) }
        return false
    }

    override fun onStopJob(params: JobParameters): Boolean = true
}
