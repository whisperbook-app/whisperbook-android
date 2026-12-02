package com.whisperbook.modular.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Reading settings (UX review, 2026-12-02): day or night, text size, and even word spacing. */
class ReadingLookTest {
    @Test
    fun aSavedLookIsReadBackAndAnythingElseIsTheDefault() {
        assertEquals(ReadingLook(LookTheme.Night, TextSize.Larger), ReadingLook.read("Night", "Larger"))
        assertEquals(ReadingLook(), ReadingLook.read(null, null))
        assertEquals(ReadingLook(), ReadingLook.read("Sepia", "Huge"))
    }

    @Test
    fun automaticFollowsThePhoneAndTheOthersDoNot() {
        assertTrue(ReadingLook(LookTheme.Automatic).night(systemNight = true))
        assertFalse(ReadingLook(LookTheme.Automatic).night(systemNight = false))
        assertFalse(ReadingLook(LookTheme.Day).night(systemNight = true))
        assertTrue(ReadingLook(LookTheme.Night).night(systemNight = false))
    }

    @Test
    fun sizesGrowInSteps() {
        val scales = TextSize.entries.map { it.scale }
        assertEquals(scales.sorted(), scales)
        assertEquals(1f, TextSize.Normal.scale, 0f)
    }

    @Test
    fun runsOfSpacesInABooksTextAreShownAsOne() {
        // Text taken from a PDF keeps the spaces of its justified lines (owner's phone, 2026-12-02).
        assertEquals("I attempted to wriggle my toes,", tidyText("  I  attempted  to   wriggle my  toes,\n"))
        val line = Line(key = "a", id = "a", chapterId = "one", blockId = "b", text = "I  attempted  to\twriggle.")
        val paragraph = Reading.items(listOf(line), emptyMap()).filterIsInstance<Paragraph>().single()
        assertEquals("I attempted to wriggle.", paragraph.sentences.single().text)
    }
}
