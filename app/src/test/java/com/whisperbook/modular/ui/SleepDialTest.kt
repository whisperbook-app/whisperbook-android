package com.whisperbook.modular.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The analog sleep dial (owner, 2026-12-02: "an analog timer"): turned like a kitchen timer, in
 * five-minute steps up to an hour, from twelve o'clock clockwise.
 */
class SleepDialTest {
    @Test
    fun anAngleIsReadInFiveMinuteSteps() {
        assertEquals(0, SleepDial.minutesAt(degrees = 0f, previous = 0))
        assertEquals(15, SleepDial.minutesAt(degrees = 90f, previous = 10))
        assertEquals(30, SleepDial.minutesAt(degrees = 180f, previous = 25))
        // 31° is about 5.2 minutes: the nearest step is 5.
        assertEquals(5, SleepDial.minutesAt(degrees = 31f, previous = 0))
        assertEquals(45, SleepDial.minutesAt(degrees = 268f, previous = 40))
    }

    @Test
    fun turningPastTwelveNeverJumpsBetweenFullAndEmpty() {
        // Wound to the hour and a little past the top: it stays an hour, not nothing.
        assertEquals(60, SleepDial.minutesAt(degrees = 8f, previous = 55))
        assertEquals(60, SleepDial.minutesAt(degrees = 359f, previous = 60))
        // Unwound to nothing and a little past the top backwards: it stays nothing, not an hour.
        assertEquals(0, SleepDial.minutesAt(degrees = 350f, previous = 5))
        assertEquals(0, SleepDial.minutesAt(degrees = 340f, previous = 0))
    }

    @Test
    fun theAngleOfATouchIsMeasuredFromTwelveClockwise() {
        assertEquals(0f, SleepDial.degrees(x = 100f, y = 0f, centre = 100f), 0.01f)
        assertEquals(90f, SleepDial.degrees(x = 200f, y = 100f, centre = 100f), 0.01f)
        assertEquals(180f, SleepDial.degrees(x = 100f, y = 200f, centre = 100f), 0.01f)
        assertEquals(270f, SleepDial.degrees(x = 0f, y = 100f, centre = 100f), 0.01f)
    }

    @Test
    fun theWedgeFollowsTheTimeLeft() {
        assertEquals(0.5f, SleepDial.fraction(remainingMs = 30 * 60_000L), 0.0001f)
        assertEquals(1f, SleepDial.fraction(remainingMs = 90 * 60_000L), 0f)
        assertEquals(0f, SleepDial.fraction(remainingMs = null), 0f)
    }
}
