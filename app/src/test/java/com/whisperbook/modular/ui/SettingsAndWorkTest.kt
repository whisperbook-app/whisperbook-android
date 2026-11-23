package com.whisperbook.modular.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsAndWorkTest {
    @Test
    fun switchingTabsKeepsWhereTheListenerCameFrom() {
        // From the shelf: Settings, then This story; back returns to the shelf.
        val fromShelf = Navigation.switchTo(Navigation.stackFor(Screen.Settings), Screen.Book)
        assertEquals(listOf(Screen.Home, Screen.Book), fromShelf)
        assertEquals(listOf(Screen.Home), Navigation.back(fromShelf))
        // From the reading page: This story, then App; back returns to the reading page.
        val fromReading = Navigation.switchTo(Navigation.stackFor(Screen.Book), Screen.Settings)
        assertEquals(listOf(Screen.Home, Screen.Reading, Screen.Settings), fromReading)
        assertEquals(listOf(Screen.Home, Screen.Reading), Navigation.back(fromReading))
    }

    @Test
    fun switchingToTheTabAlreadyOpenChangesNothing() {
        val stack = Navigation.stackFor(Screen.Settings)
        assertEquals(stack, Navigation.switchTo(stack, Screen.Settings))
    }

    @Test
    fun whenTheStoryClosesItsTabReachedFromTheShelfFallsBackToTheShelf() {
        // As the story's page always did: without a story, only the shelf and the app's Settings stay.
        assertEquals(listOf(Screen.Home), Navigation.without(listOf(Screen.Home, Screen.Book), story = false))
    }

    private fun progress(unit: CountUnit, done: Long, total: Long) =
        Progress.of(ProgressFact(unit, done, total, 0, 0, 0))!!

    @Test
    fun theRingCountsChaptersAsTheOneWorkedOnOfAll() {
        val p = progress(CountUnit.Chapter, 3, 8)
        assertFalse(WorkFigures.inPercent(p))
        assertEquals("4/8", WorkFigures.figure(p))
    }

    @Test
    fun theRingGivesPagesAndLongCountsAsAShare() {
        assertEquals("35%", WorkFigures.figure(progress(CountUnit.Page, 120, 340)))
        val long = progress(CountUnit.Chapter, 56, 201)
        assertTrue(WorkFigures.inPercent(long))
        assertEquals("28%", WorkFigures.figure(long))
    }

    @Test
    fun longFiguresTakeTheSmallerSize() {
        assertFalse(WorkFigures.compact(WorkFigures.figure(progress(CountUnit.Chapter, 3, 8))))
        assertTrue(WorkFigures.compact(WorkFigures.figure(progress(CountUnit.Chapter, 10, 36))))
        assertFalse(WorkFigures.compact("100%"))
    }

    @Test
    fun theCoverFitsItsLongestWordOnALine() {
        assertEquals("Chronicles", CoverTitle.longestWord("Chronicles of Amber, The - Roger Zelazny"))
        assertEquals("", CoverTitle.longestWord(""))
    }

    @Test
    fun theCoverTitleTakesTheLargestSizeThatFitsElseTheSmallest() {
        assertEquals(CoverTitle.sizes.first(), CoverTitle.fit(CoverTitle.sizes) { true })
        assertEquals(CoverTitle.sizes[3], CoverTitle.fit(CoverTitle.sizes) { it <= CoverTitle.sizes[3] })
        assertEquals(CoverTitle.sizes.last(), CoverTitle.fit(CoverTitle.sizes) { false })
    }

    @Test
    fun aFinishedCountIsAHundredPerCent() {
        assertEquals("100%", WorkFigures.figure(progress(CountUnit.Page, 340, 340)))
    }
}
