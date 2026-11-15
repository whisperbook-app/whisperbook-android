package com.whisperbook.modular

import org.junit.Assert.*
import org.junit.Test

class ChapterOrderTest {
    private val chapters = listOf("first", "second", "third")

    @Test
    fun unscriptedPlanningHonorsSelectionExplicitPriorityAndExistingScripts() {
        assertEquals("first", ChapterOrder.nextUnscripted(chapters, chapters.toSet(), emptySet(), null, null, null))
        assertEquals("third", ChapterOrder.nextUnscripted(chapters, chapters.toSet(), setOf("first"), null, "third", "first"))
        assertEquals("third", ChapterOrder.nextUnscripted(chapters, chapters.toSet(), setOf("first"), setOf("first", "third"), null, "first"))
        assertNull(ChapterOrder.nextUnscripted(chapters, chapters.toSet(), chapters.toSet(), null, null, "third"))
    }

    @Test
    fun unscriptedPlanningPrefersFutureCursorChaptersBeforeEarlierGaps() {
        val order = chapters + "fourth"
        assertEquals("fourth", ChapterOrder.nextUnscripted(order, order.toSet(), setOf("third"), null, null, "third"))
        assertEquals("first", ChapterOrder.nextUnscripted(order, order.toSet(), setOf("third", "fourth"), null, null, "third"))
        val extended = order + "fifth"
        assertFalse(ChapterOrder.workPrecedesPlan(extended, "third", "fourth", setOf("fifth", "first")))
        assertTrue(ChapterOrder.workPrecedesPlan(extended, "third", "fourth", setOf("third")))
    }

    @Test
    fun explicitPendingChapterWinsWithoutLosingEarlierWork() {
        val pending = setOf("second", "third")
        assertEquals("third", ChapterOrder.nextPending(chapters, pending, null, "third"))
        assertEquals("second", ChapterOrder.nextPending(chapters, pending - "third", null, "third"))
    }

    @Test
    fun ExcludedPendingChaptersDoNotBlockReadiness() {
        assertNull(
            ChapterOrder.nextPending(chapters, setOf("second", "third"), setOf("first"), "third")
        )
        assertNull(ChapterOrder.nextPending(chapters, setOf("second"), emptySet(), null))
        assertEquals("second", ChapterOrder.nextPending(chapters, setOf("second"), null, null))
    }

    @Test
    fun OutOfOrderAcceptanceCannotCrossASelectedMissingChapter() {
        assertTrue(ChapterOrder.crossesUnprepared(chapters, setOf("first", "third"), null, 0, 2))
        assertFalse(ChapterOrder.crossesUnprepared(chapters, chapters.toSet(), null, 0, 2))
    }

    @Test
    fun ExplicitlyExcludedChapterCanBeSkippedAndAdjacentPassagesRemainContinuous() {
        assertFalse(
            ChapterOrder.crossesUnprepared(
                chapters,
                setOf("first", "third"),
                setOf("first", "third"),
                0,
                2,
            )
        )
        assertFalse(ChapterOrder.crossesUnprepared(chapters, setOf("first"), null, 0, 1))
    }
}
