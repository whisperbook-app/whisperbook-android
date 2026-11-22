package com.whisperbook.modular

import org.junit.Assert.assertEquals
import org.junit.Test

class ChapterHandoverTest {
    private fun next(
        planned: Boolean = false,
        state: String? = "preparing",
        message: String? = null,
        terminal: Boolean = false,
        importRunning: Boolean = true,
        goneForMs: Long = 0,
    ) = ChapterHandover.next(planned, state, message, terminal, importRunning, goneForMs)

    @Test
    fun theWorkerWaitsWhileTheImportAttributesTheChapter() {
        assertEquals(ChapterHandover.Wait, next())
        assertEquals(ChapterHandover.Wait, next(state = "queued"))
        assertEquals(ChapterHandover.Wait, next(state = null))
    }

    @Test
    fun aPlannedChapterIsPreparedAtOnceWhateverTheImportStillDoes() {
        assertEquals(ChapterHandover.Continue, next(planned = true))
        assertEquals(ChapterHandover.Continue, next(planned = true, terminal = true, importRunning = false, goneForMs = 60_000))
    }

    @Test
    fun aFailedOrCancelledImportStopsPreparationWithItsMessage() {
        assertEquals(ChapterHandover.Fail("No pack."), next(state = "error", message = "No pack."))
        assertEquals(ChapterHandover.Fail("Stopped."), next(state = "cancelled", message = "Stopped."))
        assertEquals(ChapterHandover.Fail(ChapterHandover.INTERRUPTED), next(state = "error", message = ""))
    }

    @Test
    fun anAttemptThatEndedWithoutAPlanStopsPreparation() {
        assertEquals(ChapterHandover.Fail(ChapterHandover.ENDED), next(terminal = true))
    }

    @Test
    fun theWorkerChecksTheCandidatesAndTheAcceptedCastWhileItWaits() {
        assertEquals(listOf("candidates", "cast"), ChapterHandover.warmRoots("candidates", 3, "cast"))
    }

    @Test
    fun aBookWithNoAcceptedCastHasOnlyItsCandidatesChecked() {
        assertEquals(listOf("candidates"), ChapterHandover.warmRoots("candidates", 0, "cast"))
        assertEquals(listOf("candidates"), ChapterHandover.warmRoots("candidates", 3, null))
        assertEquals(emptyList<String>(), ChapterHandover.warmRoots<String>(null, 0, null))
    }

    @Test
    fun anImportWorkerGoneForTenSecondsWithoutAPlanStopsPreparation() {
        assertEquals(ChapterHandover.Wait, next(importRunning = false, goneForMs = 9_999))
        assertEquals(ChapterHandover.Fail(ChapterHandover.INTERRUPTED), next(importRunning = false, goneForMs = 10_000))
    }
}
