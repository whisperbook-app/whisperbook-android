package com.whisperbook.modular.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Reading settings: day, sepia parchment, night, text size, typeface, line spacing, and clean spacing. */
class ReadingLookTest {
    @Test
    fun aSavedLookIsReadBackAndAnythingElseIsTheDefault() {
        assertEquals(
            ReadingLook(LookTheme.Night, TextSize.Larger, ReadingFont.Sans, LineSpacing.Relaxed),
            ReadingLook.read("Night", "Larger", "Sans", "Relaxed"),
        )
        assertEquals(
            ReadingLook(LookTheme.Sepia, TextSize.Normal, ReadingFont.Readable, LineSpacing.Compact),
            ReadingLook.read("Sepia", "Huge", "Readable", "Compact"),
        )
        assertEquals(ReadingLook(), ReadingLook.read(null, null))
        assertEquals(ReadingLook(), ReadingLook.read("UnknownTheme", "Huge", "UnknownFont", "Huge"))
    }

    @Test
    fun automaticFollowsThePhoneAndTheOthersDoNot() {
        assertTrue(ReadingLook(LookTheme.Automatic).night(systemNight = true))
        assertFalse(ReadingLook(LookTheme.Automatic).night(systemNight = false))
        assertFalse(ReadingLook(LookTheme.Day).night(systemNight = true))
        assertFalse(ReadingLook(LookTheme.Sepia).night(systemNight = true))
        assertTrue(ReadingLook(LookTheme.Night).night(systemNight = false))
        assertEquals(Palette.Sepia, ReadingLook(LookTheme.Sepia).resolvedPalette(systemNight = true))
    }

    @Test
    fun sizesGrowInSteps() {
        val scales = TextSize.entries.map { it.scale }
        assertEquals(scales.sorted(), scales)
        assertEquals(1f, TextSize.Normal.scale, 0f)
    }

    @Test
    fun runsOfSpacesInABooksTextAreShownAsOne() {
        assertEquals("I attempted to wriggle my toes,", tidyText("  I  attempted  to   wriggle my\u00a0 toes,\n"))
        val line = Line(key = "a", id = "a", chapterId = "one", blockId = "b", text = "I  attempted  to\twriggle.")
        val paragraph = Reading.items(listOf(line), emptyMap()).filterIsInstance<Paragraph>().single()
        assertEquals("I attempted to wriggle.", paragraph.sentences.single().text)
    }
}
