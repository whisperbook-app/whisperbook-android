package com.whisperbook.modular.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Text must stand at least 4.5:1 against what it is set on, by day and by night. */
class ThemeContrastTest {
    private fun pairs(p: Palette) =
        listOf(
            "ink on page" to (p.ink to p.bg),
            "reading text on page" to (p.text to p.bg),
            "secondary text on page" to (p.soft to p.bg),
            "ink on surface" to (p.ink to p.surface),
            "reading text on surface" to (p.text to p.surface),
            "secondary text on surface" to (p.soft to p.surface),
            "words on the primary button" to (p.buttonInk to p.buttonBg),
            "work figures on page" to (p.work to p.bg),
            "work figures on surface" to (p.work to p.surface),
            "work figures on their card" to (p.work to p.workTint),
            "ink on the work card" to (p.ink to p.workTint),
            "secondary text on the work card" to (p.soft to p.workTint),
        )

    private fun check(name: String, palette: Palette) {
        pairs(palette).forEach { (what, colours) ->
            val ratio = Palette.contrast(colours.first, colours.second)
            assertTrue("$name: $what is $ratio:1", ratio >= 4.5)
        }
    }

    @Test
    fun dayTextMeetsFourAndAHalfToOne() = check("day", Palette.Day)

    @Test
    fun nightTextMeetsFourAndAHalfToOne() = check("night", Palette.Night)

    @Test
    fun theSpokenSentenceIsStrongerThanTheRestInBothThemes() {
        listOf(Palette.Day, Palette.Night).forEach { p ->
            assertTrue(Palette.contrast(p.ink, p.bg) > Palette.contrast(p.text, p.bg))
        }
    }

    @Test
    fun theWorkRingStandsOutFromItsTrackInBothThemes() {
        // A graphical object: 3:1 (WCAG 1.4.11).
        listOf(Palette.Day, Palette.Night).forEach { p ->
            assertTrue(Palette.contrast(p.work, p.workTrack) >= 3.0)
        }
    }

    @Test
    fun workIsNotTheAccentOfThePlaceInTheBook() {
        listOf(Palette.Day, Palette.Night).forEach { p -> assertTrue(p.work != p.accent) }
    }

    @Test
    fun theNightPageIsTrueBlack() {
        assertEquals(0xFF000000, Palette.Night.bg)
    }

    @Test
    fun coverTitlesAreReadableOnEveryCloth() {
        // Cover titles are 17 dp at weight 500 and repeat a title that is also set as text nearby.
        Palette.Cloth.forEach { cloth ->
            val ratio = Palette.contrast(Palette.COVER_INK, cloth)
            assertTrue("cover title on ${cloth.toString(16)} is $ratio:1", ratio >= 3.0)
        }
    }

    @Test
    fun contrastOfBlackOnWhiteIsTwentyOne() {
        assertEquals(21.0, Palette.contrast(0xFF000000, 0xFFFFFFFF), 0.001)
    }
}
