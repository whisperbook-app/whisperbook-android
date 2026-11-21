package com.whisperbook.modular

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CommandRetryTest {
    @Test
    fun aRevisionConflictWaitsLongerEachTimeAndOutlastsAPlaybackBurst() {
        val pauses = (0 until CommandRetry.ATTEMPTS - 1).map { CommandRetry.pauseAfterConflict(it) }
        assertEquals(listOf(50L, 100L, 200L, 400L, 800L), pauses)
        // Playback writes about seven commands of ~20 ms at a passage change: ~140 ms.
        assertTrue(pauses.sum() > 1000)
        assertEquals(800L, CommandRetry.pauseAfterConflict(20))
    }

    @Test
    fun theConductorsRejectionShapeIsARevisionConflict() {
        // Conductor 1.4.x files every *_conflict under code "conflict"; the message keeps the kind.
        assertTrue(CommandRetry.isRevisionConflict("conflict", "revision_conflict: current revision 255"))
        assertTrue(CommandRetry.isRevisionConflict("revision_conflict", "current revision 99"))
        assertFalse(CommandRetry.isRevisionConflict("conflict", "book_exists: this book is already open"))
        assertFalse(CommandRetry.isRevisionConflict("conflict", "stale_plan: the plan changed"))
        assertFalse(CommandRetry.isRevisionConflict("invalid_command", "revision is required"))
        assertFalse(CommandRetry.isRevisionConflict(null, null))
    }
}
