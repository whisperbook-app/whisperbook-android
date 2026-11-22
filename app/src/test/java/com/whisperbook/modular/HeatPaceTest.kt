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
        override fun status() = status
        override fun headroom(forecastSeconds: Int) = if (forecastSeconds == 0) headroom else forecast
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
    fun aCoolPhoneNeitherRestsNorWaits() = runBlocking {
        val pace = pace(Phone(headroom = 0.8f, forecast = 0.86f, status = 1))
        assertEquals(0L, pace.rest())
        assertFalse(pace.hot())
        assertEquals(0L, pace.await())
        assertEquals(emptyList<Long>(), waits)
    }

    @Test
    fun theRestGrowsWithTheForecastFromAboutThreeDegreesBelowModerate() {
        // Moderate at 0.967: rests begin at 0.867 and are full, 6 s, from 0.947.
        assertEquals(0L, pace(Phone(forecast = 0.866f)).rest())
        assertEquals(3_000L, pace(Phone(forecast = 0.9066667f)).rest(), 15L)
        assertEquals(6_000L, pace(Phone(forecast = 0.947f)).rest(), 15L)
        assertEquals(6_000L, pace(Phone(forecast = 0.96f)).rest())
    }

    private fun assertEquals(expected: Long, actual: Long, tolerance: Long) =
        assertTrue("$actual is not $expected ± $tolerance", kotlin.math.abs(actual - expected) <= tolerance)

    @Test
    fun onlyTheModerateStatusOrItsHeadroomStopsPreparation() = runBlocking {
        assertFalse(pace(Phone(headroom = 0.95f, forecast = 0.96f, status = 1)).hot())
        assertTrue(pace(Phone(headroom = 0.95f, forecast = 0.967f, status = 1)).hot())
        assertTrue(pace(Phone(headroom = 0.9f, forecast = 0.9f, status = 2)).hot())
    }

    @Test
    fun aStopWaitsUntilTheHeadroomIsWellBelowModerate() = runBlocking {
        // Resume only at or below 0.897.
        val phone = Phone(headroom = 0.97f, forecast = 0.97f, status = 2)
        val pace = pace(phone) { it.headroom -= 0.04f; it.forecast = it.headroom; it.status = 1 }
        assertTrue(pace.hot())
        assertEquals(20_000L, pace.await())
        assertEquals(listOf(10_000L, 10_000L), waits)
        assertTrue(phone.headroom <= 0.8966667f)
    }

    @Test
    fun theModerateStatusStopsEvenWithoutAHeadroom() = runBlocking {
        val phone = Phone(headroom = Float.NaN, forecast = Float.NaN, status = 2, moderate = null)
        val pace = pace(phone) { if (now >= 30_000L) it.status = 1 }
        assertTrue(pace.hot())
        assertEquals(0L, pace.rest())
        assertEquals(30_000L, pace.await())
    }

    @Test
    fun aPhoneThatTellsNothingIsNeverPaced() = runBlocking {
        val pace = pace(Phone(headroom = Float.NaN, forecast = Float.NaN, status = -1, moderate = null))
        assertFalse(pace.hot())
        assertEquals(0L, pace.rest())
        assertEquals(0L, pace.await())
    }

    @Test
    fun withoutPublishedThresholdsTheHeadroomOfModerateIsAssumed() {
        assertEquals(6_000L, pace(Phone(forecast = 0.95f, moderate = null)).rest())
        assertEquals(0L, pace(Phone(forecast = 0.86f, moderate = null)).rest())
    }

    @Test
    fun oneStopLastsFiveMinutesAtMost() = runBlocking {
        val pace = pace(Phone(headroom = 0.99f, forecast = 0.99f, status = 2))
        assertEquals(300_000L, pace.await())
        assertEquals(30, waits.size)
    }

    @Test
    fun anUnreadableForecastFallsBackToTheCurrentHeadroom() {
        assertEquals(6_000L, pace(Phone(headroom = 0.95f, forecast = Float.NaN)).rest())
    }

    @Test
    fun aReadingRefusedForComingTooSoonReusesTheLastOne() {
        // Android gives no headroom to an app that asks twice within a second.
        val phone = Phone(headroom = 0.95f, forecast = 0.95f, status = 1)
        val pace = pace(phone)
        assertEquals(6_000L, pace.rest())
        phone.forecast = Float.NaN
        phone.headroom = Float.NaN
        now += 800
        assertEquals(6_000L, pace.rest())
        now += 2_000
        assertEquals(0L, pace.rest())
    }
}
