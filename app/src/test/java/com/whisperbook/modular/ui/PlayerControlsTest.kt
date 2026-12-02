package com.whisperbook.modular.ui

import com.whisperbook.modular.SleepTimer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The player's position, line skip and sleep timer (UX review, 2026-12-02: no time position, no
 * way back, no sleep timer for a listener who is tired at night).
 */
class PlayerControlsTest {
    @After fun stopTimer() = SleepTimer.stop()

    // Lines of 2 s, 3 s and 4 s at 24 kHz in chapter "one", then chapter "two".
    private val book =
        listOf(
            LineLength("a", "one", 0, 48_000, 24_000),
            LineLength("b", "one", 1, 72_000, 24_000),
            LineLength("c", "one", 2, 96_000, 24_000),
            LineLength("d", "two", 0, 48_000, 24_000),
            LineLength("e", "two", 1, 48_000, 24_000),
        )

    @Test
    fun heardTimeAddsTheChaptersEarlierLinesAndThePlayedPart() {
        assertEquals(500L, ChapterTime.heardMs(book, "a", 500))
        assertEquals(5_000L + 1_000, ChapterTime.heardMs(book, "c", 1_000))
        // A new chapter starts again from nothing.
        assertEquals(2_000L + 250, ChapterTime.heardMs(book, "e", 250))
    }

    @Test
    fun aLineLeftOutIsNotCountedAndAnUnknownLineGivesNothing() {
        val leftOut = book.map { if (it.id == "b") it.copy(included = false, frames = null) else it }
        assertEquals(2_000L, ChapterTime.heardMs(leftOut, "c", 0))
        assertNull(ChapterTime.heardMs(book, "zz", 0))
        // An earlier line read aloud but not recorded yet: the time cannot be known.
        val gap = book.map { if (it.id == "b") it.copy(frames = null) else it }
        assertNull(ChapterTime.heardMs(gap, "c", 0))
    }

    @Test
    fun aWindowThatStartsMidChapterCannotSayHowMuchWasHeard() {
        val window = book.drop(1)
        assertNull(ChapterTime.heardMs(window, "c", 0))
        // It can, when the window starts at the chapter's first line.
        assertEquals(2_000L, ChapterTime.heardMs(book.drop(3), "e", 0))
    }

    private fun line(id: String?, recorded: Boolean = true, included: Boolean = true, aside: Boolean = false) =
        Line(key = id ?: "text", id = id, chapterId = "one", blockId = null, text = "…", included = included, recorded = recorded, aside = aside)

    @Test
    fun skippingGoesToTheNearestLineThatCanBeHeard() {
        val lines =
            listOf(line("a"), line(null), line("b", included = false), line("c"), line("d", recorded = false), line("e"))
        assertEquals("c", LineSkip.next(lines, "a"))
        assertEquals("e", LineSkip.next(lines, "c"))
        assertNull(LineSkip.next(lines, "e"))
        assertEquals("a", LineSkip.previous(lines, "c"))
        assertNull(LineSkip.previous(lines, "a"))
        assertNull(LineSkip.next(lines, "missing"))
    }

    @Test
    fun backStartsTheLineAgainOnceSomeOfItWasHeard() {
        assertFalse(LineSkip.restartsLine(2_999))
        assertTrue(LineSkip.restartsLine(3_001))
    }

    @Test
    fun theSleepTimerCountsDownFadesAndEnds() {
        SleepTimer.start(10, now = 1_000)
        assertEquals(10, SleepTimer.minutesLeft(now = 1_000))
        assertEquals(1, SleepTimer.minutesLeft(now = 1_000 + 9 * 60_000 + 1))
        assertEquals(1f, SleepTimer.volume(now = 1_000 + 9 * 60_000), 0f)
        // The last seconds fade out.
        val end = 1_000 + 10 * 60_000L
        assertEquals(0.5f, SleepTimer.volume(now = end - SleepTimer.FADE_MS / 2), 0.001f)
        assertFalse(SleepTimer.due(now = end - 1))
        assertTrue(SleepTimer.due(now = end))
        SleepTimer.stop()
        assertNull(SleepTimer.minutesLeft(now = end))
        assertEquals(1f, SleepTimer.volume(now = end), 0f)
        assertFalse(SleepTimer.due(now = end))
    }

    @Test
    fun startingTheTimerAgainReplacesTheOldOne() {
        SleepTimer.start(10, now = 0)
        SleepTimer.start(30, now = 60_000)
        assertEquals(30, SleepTimer.minutesLeft(now = 60_000))
    }
}
