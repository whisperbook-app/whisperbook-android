package com.whisperbook.modular

import org.junit.Assert.assertEquals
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
}
