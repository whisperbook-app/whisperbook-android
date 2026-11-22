package com.whisperbook.modular

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HeatPaceTest {
    /** A phone whose headroom and status follow a script, one reading per check. */
    private class Phone(
        var headroom: Float = 0.5f,
        var forecast: Float = 0.5f,
        var status: Int = 0,
        val moderate: Float? = 0.9666667f,
    ) : HeatPace.Sensor {
        val readings = mutableListOf<String>()
        override fun status() = status
        override fun headroom(forecastSeconds: Int): Float {
            readings += "headroom $forecastSeconds"
            return if (forecastSeconds == 0) headroom else forecast
        }
        override fun moderateHeadroom() = moderate
    }

    private var now = 0L
    private val waits = mutableListOf<Long>()

    private fun pace(phone: Phone, cooling: (Phone) -> Unit = {}) =
        HeatPace(phone, clock = { now }, sleep = { ms ->
            waits += ms
            now += ms
            cooling(phone)
        })

    @Test
    fun aCoolPhoneIsNeverMadeToWait() = runBlocking {
        val pace = pace(Phone(headroom = 0.6f, forecast = 0.7f, status = 1))
        assertFalse(pace.hot())
        assertEquals(0L, pace.await())
        assertEquals(emptyList<Long>(), waits)
    }

    @Test
    fun aForecastNearModerateWaitsUntilTheHeadroomIsWellBelowIt() = runBlocking {
        // 0.94 is within 0.03 of moderate (0.967): wait; resume only at or below 0.897.
        val phone = Phone(headroom = 0.93f, forecast = 0.94f, status = 1)
        val pace = pace(phone) { it.headroom -= 0.02f; it.forecast = it.headroom }
        assertTrue(pace.hot())
        assertEquals(20_000L, pace.await())
        assertEquals(listOf(10_000L, 10_000L), waits)
        assertTrue(phone.headroom <= 0.8966667f)
    }

    @Test
    fun theModerateStatusWaitsEvenWithoutAHeadroom() = runBlocking {
        val phone = Phone(headroom = Float.NaN, forecast = Float.NaN, status = 2, moderate = null)
        val pace = pace(phone) { if (now >= 30_000L) it.status = 1 }
        assertTrue(pace.hot())
        assertEquals(30_000L, pace.await())
    }

    @Test
    fun aPhoneThatTellsNothingIsNeverPaced() = runBlocking {
        val pace = pace(Phone(headroom = Float.NaN, forecast = Float.NaN, status = -1, moderate = null))
        assertFalse(pace.hot())
        assertEquals(0L, pace.await())
    }

    @Test
    fun withoutPublishedThresholdsTheHeadroomOfModerateIsAssumed() = runBlocking {
        val hot = pace(Phone(headroom = 0.95f, forecast = 0.95f, status = 1, moderate = null))
        assertTrue(hot.hot())
        val cool = pace(Phone(headroom = 0.9f, forecast = 0.9f, status = 1, moderate = null))
        assertFalse(cool.hot())
    }

    @Test
    fun onePauseLastsFiveMinutesAtMost() = runBlocking {
        val pace = pace(Phone(headroom = 0.99f, forecast = 0.99f, status = 2))
        assertEquals(300_000L, pace.await())
        assertEquals(30, waits.size)
    }

    @Test
    fun anUnreadableForecastFallsBackToTheCurrentHeadroom() = runBlocking {
        val phone = Phone(headroom = 0.95f, forecast = Float.NaN, status = 1)
        assertTrue(pace(phone).hot())
    }

    @Test
    fun aReadingRefusedForComingTooSoonReusesTheLastOne() = runBlocking {
        // Android gives no headroom to an app that asks twice within a second.
        val phone = Phone(headroom = 0.95f, forecast = 0.95f, status = 1)
        val pace = pace(phone)
        assertTrue(pace.hot())
        phone.forecast = Float.NaN
        phone.headroom = Float.NaN
        now += 800
        assertTrue(pace.hot())
        now += 2_000
        assertFalse(pace.hot())
    }
}
