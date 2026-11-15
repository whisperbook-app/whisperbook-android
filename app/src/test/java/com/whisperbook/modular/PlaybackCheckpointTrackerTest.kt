package com.whisperbook.modular

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackCheckpointTrackerTest {
    private data class Heard(val id: String, val start: Long, val end: Long)

    @Test
    fun pruningConsumedQueueKeepsExactTailAndResumedSeekGap() {
        val heard = mutableListOf<Heard>()
        val tracker = PlaybackCheckpointTracker { id, start, end -> heard.add(Heard(id, start, end)) }
        tracker.start("first", 0, true)
        tracker.automaticTransition("first", 200, "second", 40, true)
        tracker.retain(setOf("second"))
        tracker.progress("second", 100, true)
        // Revisiting a removed item begins at the requested clock, with no credit for its gap.
        tracker.start("first", 500, true)
        tracker.progress("first", 550, true)
        assertEquals(listOf(Heard("first", 0, 200), Heard("second", 0, 40),
            Heard("second", 40, 100), Heard("first", 500, 550)), heard)
    }

    @Test
    fun explicitForwardSeekRetainsItsUnheardGap() {
        val heard = mutableListOf<Heard>()
        val tracker = PlaybackCheckpointTracker { id, start, end ->
            heard.add(Heard(id, start, end))
        }
        tracker.start("first", 0, true)
        tracker.progress("first", 1000, true)
        tracker.discontinuity("first", 1250, "first", 5000, true)
        tracker.progress("first", 5500, false)
        tracker.progress("first", 5500, true)
        assertEquals(
            listOf(Heard("first", 0, 1000), Heard("first", 1000, 1250), Heard("first", 5000, 5500)),
            heard,
        )
    }

    @Test
    fun automaticTransitionRetainsOldTailAndAlreadyRenderedPrefixAcrossCallbackOrdering() {
        val heard = mutableListOf<Heard>()
        val tracker = PlaybackCheckpointTracker { id, start, end ->
            heard.add(Heard(id, start, end))
        }
        tracker.start("first", 0, true)
        tracker.progress("first", 100, true)
        // Media item callbacks may expose the new clock before discontinuity arrives.
        tracker.progress("second", 40, true)
        tracker.automaticTransition("first", 200, "second", 40, true)
        tracker.progress("second", 60, true)
        assertEquals(
            listOf(
                Heard("first", 0, 100),
                Heard("first", 100, 200),
                Heard("second", 0, 40),
                Heard("second", 40, 60),
            ),
            heard,
        )
    }

    @Test
    fun coldResumeDoesNotCreditTheSkippedPrefix() {
        val heard = mutableListOf<Heard>()
        val tracker = PlaybackCheckpointTracker { id, start, end ->
            heard.add(Heard(id, start, end))
        }
        tracker.start("resumed", 1000, false)
        tracker.progress("resumed", 1000, true)
        tracker.progress("resumed", 1100, true)
        tracker.finish("resumed", 1200)
        assertEquals(listOf(Heard("resumed", 1000, 1100), Heard("resumed", 1100, 1200)), heard)
    }

    @Test
    fun pausedSeekToEndCannotFabricateCompletion() {
        val heard = mutableListOf<Heard>()
        val tracker = PlaybackCheckpointTracker { id, start, end ->
            heard.add(Heard(id, start, end))
        }
        tracker.start("paused", 1000, false)
        tracker.discontinuity("paused", 1000, "paused", 1990, false)
        tracker.finish("paused", 2000)
        assertTrue(heard.isEmpty())
    }

    @Test
    fun resumeClockAdvanceDoesNotLeaveAnUnseekedGap() {
        val heard = mutableListOf<Heard>()
        val tracker = PlaybackCheckpointTracker { id, start, end ->
            heard.add(Heard(id, start, end))
        }
        tracker.start("continuous", 0, true)
        tracker.progress("continuous", 100, false)
        tracker.progress("continuous", 122, true)
        tracker.progress("continuous", 200, true)
        assertEquals(
            listOf(
                Heard("continuous", 0, 100),
                Heard("continuous", 100, 122),
                Heard("continuous", 122, 200),
            ),
            heard,
        )
    }
}
