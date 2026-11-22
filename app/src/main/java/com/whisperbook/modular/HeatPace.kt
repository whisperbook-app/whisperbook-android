package com.whisperbook.modular

import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import kotlinx.coroutines.delay

/**
 * Paces preparation by the phone's heat. At full speed a long book's preparation took the owner's phone to
 * thermal status 2 ("moderate") in 9 minutes with the screen off, and 3 later; it makes audio more than twice
 * as fast as it is heard, so it can wait (whisperbook-speaker-model, phase 4, step 3c).
 *
 * Before the next passage is voiced, [hot] reads Android's thermal headroom forecast. The phone is hot when
 * the forecast is within [START_MARGIN] of the headroom at which the status becomes moderate, or when the
 * status already is. [await] then waits, checking every [CHECK_MS], until the headroom is [RESUME_MARGIN]
 * below that point and the status is at most light, or [MAX_PAUSE_MS] have passed. A phone that reports
 * neither headroom nor status is never paced. On the owner's phone a headroom step of 0.033 is one degree of
 * skin temperature: the margins are about one and two degrees.
 */
internal class HeatPace(
    private val sensor: Sensor,
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    interface Sensor {
        /** `PowerManager.getCurrentThermalStatus`, or -1 where there is none. */
        fun status(): Int
        /** `PowerManager.getThermalHeadroom`: NaN where there is none, or when asked too often. */
        fun headroom(forecastSeconds: Int): Float
        /** The headroom at which the status becomes moderate, where the phone publishes it. */
        fun moderateHeadroom(): Float?
    }

    private fun limit() = sensor.moderateHeadroom()?.takeIf { !it.isNaN() } ?: DEFAULT_MODERATE

    private var lastForecast = Float.NaN
    private var lastForecastAt = 0L

    /** Whether the next passage should wait: the phone is at, or about to be at, the moderate status. */
    fun hot(): Boolean {
        if (sensor.status() >= MODERATE) return true
        var forecast = sensor.headroom(FORECAST_S).takeIf { !it.isNaN() } ?: sensor.headroom(0)
        if (!forecast.isNaN()) {
            lastForecast = forecast
            lastForecastAt = clock()
        } else if (!lastForecast.isNaN() && clock() - lastForecastAt < REUSE_MS) {
            // Android gives no headroom to an app that asks again within a second.
            forecast = lastForecast
        }
        return !forecast.isNaN() && forecast >= limit() - START_MARGIN
    }

    private fun cooled(): Boolean {
        val status = sensor.status()
        val headroom = sensor.headroom(0)
        return status <= LIGHT && (headroom.isNaN() || headroom <= limit() - RESUME_MARGIN)
    }

    /** Waits while the phone is hot; returns how long, in milliseconds. */
    suspend fun await(): Long = if (hot()) waitUntilCool() else 0

    /**
     * Waits until the phone has cooled, for a caller that found it [hot] (asking twice within a second gives
     * no headroom); returns how long, in milliseconds.
     */
    suspend fun waitUntilCool(): Long {
        val start = clock()
        do {
            sleep(CHECK_MS)
        } while (clock() - start < MAX_PAUSE_MS && !cooled())
        return clock() - start
    }

    companion object {
        const val LIGHT = 1
        const val MODERATE = 2
        const val FORECAST_S = 10
        const val CHECK_MS = 10_000L
        const val MAX_PAUSE_MS = 300_000L
        const val REUSE_MS = 2_000L
        const val START_MARGIN = 0.03f
        const val RESUME_MARGIN = 0.07f
        /** The owner's phone's headroom at the moderate status, for phones that do not publish theirs. */
        const val DEFAULT_MODERATE = 0.9666667f

        fun of(context: Context): HeatPace {
            val power = context.getSystemService(PowerManager::class.java)
            return HeatPace(
                object : Sensor {
                    override fun status() =
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) power.currentThermalStatus else -1
                    override fun headroom(forecastSeconds: Int) =
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) power.getThermalHeadroom(forecastSeconds)
                        else Float.NaN
                    override fun moderateHeadroom() =
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM)
                            power.thermalHeadroomThresholds[PowerManager.THERMAL_STATUS_MODERATE]
                        else null
                }
            )
        }
    }
}
