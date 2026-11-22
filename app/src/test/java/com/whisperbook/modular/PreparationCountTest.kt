package com.whisperbook.modular

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PreparationCountTest {
    @Test
    fun aStepThatNamesNoChapterKeepsTheOneLastNamed() {
        val counting = PreparationCount(2, 4, 0.5, startedAt = 1_000, startedDone = 0)
        assertEquals(counting, PreparationCount.next(counting, null, null, now = 9_000))
        assertNull(PreparationCount.next(null, null, null, now = 9_000))
    }

    @Test
    fun theCountGoingOnKeepsWhenItBegan() {
        val first = PreparationCount.next(null, 1 to 4, null, now = 1_000)!!
        assertEquals(PreparationCount(1, 4, null, 1_000, 0), first)
        val second = PreparationCount.next(first, 2 to 4, 0.25, now = 60_000)!!
        assertEquals(PreparationCount(2, 4, 0.25, 1_000, 0), second)
    }

    @Test
    fun aNewSetOfChaptersBeginsANewCount() {
        // Prepare the next session: two chapters become four, and the count starts again here.
        val session = PreparationCount(2, 2, null, startedAt = 1_000, startedDone = 0)
        assertEquals(
            PreparationCount(3, 4, null, 90_000, 2),
            PreparationCount.next(session, 3 to 4, null, now = 90_000),
        )
    }

    @Test
    fun aPlaceOutsideTheCountIsNotOne() {
        val counting = PreparationCount(2, 4, null, startedAt = 1_000, startedDone = 0)
        assertEquals(counting, PreparationCount.next(counting, 0 to 4, null, now = 9_000))
        assertNull(PreparationCount.next(null, 1 to 0, null, now = 9_000))
    }
}
