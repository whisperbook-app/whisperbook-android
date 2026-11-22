package com.whisperbook.modular

import android.os.Build
import android.os.PowerManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HeatPaceAcceptanceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext

    /** What this device tells the pace, read through the same calls preparation makes. */
    @Test
    fun theDevicesThermalReadingsAreUsable() {
        val power = context.getSystemService(PowerManager::class.java)
        val status = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) power.currentThermalStatus else -1
        assertTrue("status $status", status in -1..PowerManager.THERMAL_STATUS_SHUTDOWN)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val headroom = power.getThermalHeadroom(HeatPace.FORECAST_S)
            assertTrue("headroom $headroom", headroom.isNaN() || headroom in 0f..3f)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            val moderate = power.thermalHeadroomThresholds[PowerManager.THERMAL_STATUS_MODERATE]
            assertTrue("moderate $moderate", moderate == null || moderate.isNaN() || moderate in 0.1f..2f)
        }
    }

    /** A device that is cool now does not make the first passage wait. */
    @Test
    fun aCoolDeviceDoesNotWait() {
        val power = context.getSystemService(PowerManager::class.java)
        val status = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) power.currentThermalStatus else -1
        if (status <= PowerManager.THERMAL_STATUS_LIGHT) {
            val headroom = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) power.getThermalHeadroom(0) else Float.NaN
            if (headroom.isNaN() || headroom < 0.8f) {
                Thread.sleep(1_100) // Android refuses a second headroom within a second.
                assertEquals(false, HeatPace.of(context).hot())
            }
        }
    }
}
