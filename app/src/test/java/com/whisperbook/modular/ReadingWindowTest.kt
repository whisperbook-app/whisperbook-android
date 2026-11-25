package com.whisperbook.modular

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The reading page's window of a long book (1.5.42): it starts a few lines before the listener's
 * place and stays put while the voice moves through it, so the text scrolls instead of jumping.
 */
class ReadingWindowTest {
    @Test
    fun withoutALeadOrAKeptWindowItStartsAtThePlaceAsBefore() {
        assertEquals(300L, WindowReader.readingStart(300, null, 0, lead = 0))
    }

    @Test
    fun itStartsLinesBeforeThePlaceAndNeverBeforeTheBook() {
        assertEquals(288L, WindowReader.readingStart(300, null, 0, lead = 12))
        assertEquals(0L, WindowReader.readingStart(5, null, 0, lead = 12))
    }

    @Test
    fun itStaysWhileTheVoiceMovesThroughItAndMovesOnNearItsEnd() {
        // 64 lines from 288: kept until the last sixteen.
        assertEquals(288L, WindowReader.readingStart(300, 288, 64, lead = 12))
        assertEquals(288L, WindowReader.readingStart(335, 288, 64, lead = 12))
        assertEquals(324L, WindowReader.readingStart(336, 288, 64, lead = 12))
    }

    @Test
    fun itMovesWhenTheVoiceLeavesItBackwards() {
        assertEquals(188L, WindowReader.readingStart(200, 288, 64, lead = 12))
    }

    @Test
    fun aShortWindowStillLeavesTheVoiceRoom() {
        // A page cut short by its byte limit: ten lines, moved on in the last four.
        assertEquals(100L, WindowReader.readingStart(105, 100, 10, lead = 12))
        assertEquals(94L, WindowReader.readingStart(106, 100, 10, lead = 12))
    }
}
