package com.whisperbook.modular

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkProgressTest {
    @Test
    fun paceAllowsOnePostASecondAndSaysHowLongToWait() {
        val pace = NotificationPace(1000)
        assertEquals(0, pace.delayFor(5_000))
        pace.posted(5_000)
        assertEquals(1000, pace.delayFor(5_000))
        assertEquals(400, pace.delayFor(5_600))
        assertEquals(0, pace.delayFor(6_000))
        assertEquals(0, pace.delayFor(9_000))
    }

    @Test
    fun aCountedStepFillsTheBarAndAnUncountedOneDoesNot() {
        val counted = WorkProgress.chapter(3, 8, "Preparing the next passage")
        assertEquals("Chapter 3 of 8 · Preparing the next passage", counted.text)
        assertEquals(2, counted.done)
        assertEquals(8, counted.total)
        assertTrue(counted.determinate)
        val pages = WorkProgress.pages(120, 2390, "Extracting text from your book")
        assertEquals("Page 120 of 2390 · Extracting text from your book", pages.text)
        assertEquals(120, pages.done)
        assertTrue(pages.determinate)
        val step = WorkProgress.step("Loading neural voices…")
        assertEquals("Loading neural voices…", step.text)
        assertFalse(step.determinate)
    }

    @Test
    fun aStepThatNamesItsBookChapterDoesNotContradictTheCount() {
        // The count is the chapter's place among the chosen ones; the step's own words count in the book.
        assertEquals("Chapter 1 of 2 · Preparing this chapter", WorkProgress.chapter(1, 2, "Preparing chapter 1 of 12").text)
        assertEquals(
            "Chapter 2 of 2 · Preparing the next part of this chapter",
            WorkProgress.chapter(2, 2, "Preparing the next part of chapter 57").text,
        )
        assertEquals("Chapter 1 of 2 · Finding chapters and character proposals", WorkProgress.chapter(1, 2, "Finding chapters and character proposals").text)
        assertEquals("Preparing chapter 1 of 12", WorkProgress.step("Preparing chapter 1 of 12").text)
    }

    @Test
    fun aLongChapterFillsItsShareOfTheBarAsItIsPlanned() {
        val half = WorkProgress.chapter(1, 2, "Creating the next recording", within = 0.5)
        assertEquals("Chapter 1 of 2 · Creating the next recording", half.text)
        assertEquals(50, half.done)
        assertEquals(200, half.total)
        assertEquals(150, WorkProgress.chapter(2, 2, "x", within = 0.5).done)
        assertEquals(100, WorkProgress.chapter(2, 2, "x", within = -1.0).done)
        assertEquals(200, WorkProgress.chapter(2, 2, "x", within = 3.0).done)
    }

    @Test
    fun passagesAreCountedInWords() {
        assertEquals("1 passage ready", WorkProgress.passagesReady(1))
        assertEquals("38 passages ready", WorkProgress.passagesReady(38))
    }

    @Test
    fun countsStayInsideTheBar() {
        val over = WorkProgress.pages(3000, 2390, "x")
        assertEquals(2390, over.done)
        val zero = WorkProgress.chapter(1, 0, "x")
        assertFalse(zero.determinate)
    }

    @Test
    fun theChapterPlaceIsCountedInTheSelectionWhenThereIsOne() {
        val book = listOf("a", "b", "c", "d", "e")
        assertEquals(2 to 3, ListeningSession.place(book, setOf("b", "c", "e"), "c"))
        assertEquals(3 to 5, ListeningSession.place(book, null, "c"))
        // A chapter outside the selection is placed in the whole book.
        assertEquals(1 to 5, ListeningSession.place(book, setOf("b"), "a"))
        assertNull(ListeningSession.place(book, null, "missing"))
    }
}
