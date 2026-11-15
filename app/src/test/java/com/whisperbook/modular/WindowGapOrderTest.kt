package com.whisperbook.modular

import org.junit.Assert.*
import org.junit.Test

class WindowGapOrderTest {
    private fun ranges(vararg values: Pair<Long, Long>) = values.asSequence().map { WindowGapOrder.Range(it.first, it.second) }

    @Test fun gapBeforeAcceptedTailCannotOverlapThatTail() {
        assertEquals(WindowGapOrder.Gap(64, 32), WindowGapOrder.nextGap(64, 180, 0,
            ranges(0L to 64L, 96L to 180L)))
    }

    @Test fun distantCurrentWindowPlansForwardBeforeEarlierUnheardPrefix() {
        assertEquals(WindowGapOrder.Gap(192, 64), WindowGapOrder.nextGap(0, 400, 150,
            ranges(128L to 192L)))
    }

    @Test fun consumedFinalTailDefersEarlierGapUntilFutureChapters() {
        assertNull(WindowGapOrder.nextGap(0, 180, 179, ranges(128L to 180L)))
        assertEquals(WindowGapOrder.Gap(0, 64), WindowGapOrder.nextGap(0, 180, null,
            ranges(128L to 180L)))
        assertEquals(listOf("fourth", "first", "second", "third"),
            WindowGapOrder.chapterOrder(listOf("first", "second", "third", "fourth"), "third", true))
    }

    @Test fun authoritativePendingGapRestoresExactFrontierWithoutAPlaybackCursor() {
        assertEquals(WindowGapOrder.Gap(192, 64), WindowGapOrder.nextGap(0, 400, 192,
            ranges(128L to 192L, 256L to 300L)))
        assertEquals(listOf("third", "fourth", "first", "second"),
            WindowGapOrder.chapterOrder(listOf("first", "second", "third", "fourth"), "third", false))
    }

    @Test fun explicitChapterRequestStillStartsAtEarliestPrefixGap() {
        assertEquals(WindowGapOrder.Gap(0, 64), WindowGapOrder.nextGap(0, 400, null,
            ranges(128L to 192L)))
    }

    @Test fun newlyPlannedChapterNeedsNoTotalOrFullScript() {
        assertEquals(WindowGapOrder.Gap(0, 64), WindowGapOrder.nextGap(0, null, null, emptySequence()))
        assertNull(WindowGapOrder.nextGap(180, 180, 0, ranges(0L to 180L)))
    }

    @Test fun emptyFinalFragmentDoesNotCreateCoverageOrBlockPrefixPlanning() {
        assertEquals(WindowGapOrder.Gap(0, 64), WindowGapOrder.nextGap(0, 180, null, ranges(180L to 180L)))
    }

    @Test fun requestedStartsExistingVoiceWorkBeforePlanningItsFollowingWindow() {
        assertFalse(WindowGapOrder.planBeforeWork(hasWork = true, requestedPrefixMissing = false, waitingGap = false))
        assertTrue(WindowGapOrder.planBeforeWork(hasWork = true, requestedPrefixMissing = true, waitingGap = true))
    }

    @Test fun exactPendingGapPreemptsExistingRearPrefixWork() {
        assertTrue(WindowGapOrder.planBeforeWork(hasWork = true, requestedPrefixMissing = false, waitingGap = true))
        assertEquals(WindowGapOrder.Gap(320, 64), WindowGapOrder.nextGap(64, 600, 320,
            ranges(0L to 64L, 256L to 320L)))
    }
}
