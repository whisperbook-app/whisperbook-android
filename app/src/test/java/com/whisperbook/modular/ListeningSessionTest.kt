package com.whisperbook.modular

import com.whisperbook.modular.ListeningSession.Boundary
import com.whisperbook.modular.ListeningSession.ChapterLength
import com.whisperbook.modular.ListeningSession.Offer
import com.whisperbook.modular.ListeningSession.Policy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ListeningSessionTest {
    private val policy = Policy()

    /** Chapters of [minutes] each at the policy's 150 words a minute, named c0, c1, … */
    private fun book(vararg minutes: Int) =
        minutes.mapIndexed { index, m -> ChapterLength("c$index", m * 150L) }

    @Test
    fun wordsCountsTokensWithALetterOrDigitOnly() {
        assertEquals(0, ListeningSession.words(""))
        assertEquals(0, ListeningSession.words("  — … ! "))
        assertEquals(7, ListeningSession.words("‘Shall we walk,’ she asked, 2 times?"))
        assertEquals(3, ListeningSession.words("one\ntwo\t three"))
    }

    @Test
    fun aBookIsLongAboveThreeHoursAtOneHundredFiftyWordsAMinute() {
        assertFalse(ListeningSession.isLong(book(60, 60, 60), policy))
        assertTrue(ListeningSession.isLong(book(60, 60, 61), policy))
        assertFalse(ListeningSession.isLong(emptyList(), policy))
    }

    @Test
    fun aShortBookGetsNoDefaultSelection() {
        assertNull(ListeningSession.defaultSelection(book(30, 30, 30), null, policy))
    }

    @Test
    fun defaultSelectionIsAboutAnHourFromTheStart() {
        // 20 + 20 + 20 = 60 exactly; a fourth chapter would overshoot.
        assertEquals(listOf("c0", "c1", "c2"), ListeningSession.defaultSelection(book(20, 20, 20, 20, 20, 20, 20, 20, 20, 20), null, policy))
    }

    @Test
    fun defaultSelectionStartsAtTheReadingPosition() {
        val chapters = book(20, 20, 20, 20, 20, 20, 20, 20, 20, 20)
        assertEquals(listOf("c4", "c5", "c6"), ListeningSession.defaultSelection(chapters, "c4", policy))
        // An unknown place counts as the start.
        assertEquals(listOf("c0", "c1", "c2"), ListeningSession.defaultSelection(chapters, "missing", policy))
    }

    @Test
    fun theChapterThatCrossesTheHourIsKeptOnlyWhenItLandsCloser() {
        // 45 then 25: 70 is 10 over, 45 is 15 under, so the second chapter is kept.
        assertEquals(listOf("c0", "c1"), ListeningSession.defaultSelection(book(45, 25, 25, 25, 25, 25, 25, 25), null, policy))
        // 45 then 40: 85 is 25 over, 45 is 15 under, so it stops at one chapter.
        assertEquals(listOf("c0"), ListeningSession.defaultSelection(book(45, 40, 40, 40, 40, 40), null, policy))
    }

    @Test
    fun atLeastOneChapterEvenWhenItIsLongerThanASession() {
        assertEquals(listOf("c0"), ListeningSession.defaultSelection(book(300, 10, 10), null, policy))
        assertEquals(listOf("c2"), ListeningSession.defaultSelection(book(10, 10, 300), "c2", policy))
    }

    @Test
    fun emptyChaptersAreCarriedAlong() {
        // Front matter of no words costs nothing and is kept with the first real chapter.
        assertEquals(listOf("c0", "c1", "c2"), ListeningSession.defaultSelection(book(0, 30, 30, 30, 30, 30, 30, 30), null, policy))
    }

    @Test
    fun nextOfferFollowsTheSelectedRunFromThePlace() {
        val chapters = book(20, 20, 20, 20, 20, 20, 20, 20, 20, 20)
        val offer = ListeningSession.nextOffer(chapters, setOf("c0", "c1", "c2"), "c1", policy)
        assertEquals(Offer(listOf("c3", "c4", "c5"), 60, "c2"), offer)
    }

    @Test
    fun nextOfferStopsAtAChapterAlreadySelected() {
        val chapters = book(20, 20, 20, 20, 20, 20, 20, 20)
        val offer = ListeningSession.nextOffer(chapters, setOf("c0", "c1", "c4"), "c0", policy)
        assertEquals(Offer(listOf("c2", "c3"), 40, "c1"), offer)
    }

    @Test
    fun nextOfferIsNullAtTheEndOfTheBook() {
        val chapters = book(70, 70, 70)
        assertNull(ListeningSession.nextOffer(chapters, setOf("c1", "c2"), "c1", policy))
        assertEquals(Offer(listOf("c2"), 70, "c1"), ListeningSession.nextOffer(chapters, setOf("c0", "c1"), "c0", policy))
    }

    @Test
    fun aPlaceOutsideTheSelectionIsOfferedFirst() {
        val chapters = book(20, 20, 20, 20, 20, 20)
        // The listener moved to c4, which is not selected: nothing selected runs from there.
        assertEquals(Offer(listOf("c4", "c5"), 40, null), ListeningSession.nextOffer(chapters, setOf("c0", "c1"), "c4", policy))
    }

    @Test
    fun offerMinutesAreRoundedAndAtLeastOne() {
        val chapters = listOf(ChapterLength("a", 9000), ChapterLength("b", 10), ChapterLength("c", 9000), ChapterLength("d", 9000))
        // 9,010 words are 60.07 minutes.
        assertEquals(Offer(listOf("b", "c"), 60, "a"), ListeningSession.nextOffer(chapters, setOf("a"), "a", policy))
        // A last chapter of ten words is still "about a minute", not zero.
        assertEquals(Offer(listOf("b"), 1, "a"), ListeningSession.nextOffer(chapters.take(2), setOf("a"), "a", policy))
    }

    private val offer = Offer(listOf("c3", "c4"), 40, "c2")

    @Test
    fun noPromptWithoutAnOfferOrWhilePreparing() {
        assertNull(ListeningSession.boundary(null, ready = true, preparing = false, currentChapterId = "c2", minutesAhead = 1.0, policy = policy))
        assertNull(ListeningSession.boundary(offer, ready = false, preparing = true, currentChapterId = "c2", minutesAhead = 1.0, policy = policy))
        assertNull(ListeningSession.boundary(offer, ready = false, preparing = false, currentChapterId = "c1", minutesAhead = 1.0, policy = policy))
    }

    @Test
    fun promptWhenTheSelectionIsReady() {
        assertEquals(Boundary.Ready, ListeningSession.boundary(offer, ready = true, preparing = false, currentChapterId = "c0", minutesAhead = 50.0, policy = policy))
    }

    @Test
    fun promptNearTheEndOfTheLastSelectedChapter() {
        assertEquals(Boundary.NearEnd, ListeningSession.boundary(offer, ready = false, preparing = false, currentChapterId = "c2", minutesAhead = 10.0, policy = policy))
        assertEquals(Boundary.NearEnd, ListeningSession.boundary(offer, ready = true, preparing = false, currentChapterId = "c2", minutesAhead = 0.0, policy = policy))
        // More than ten minutes left, or an unmeasured amount: not near the end yet.
        assertEquals(Boundary.Ready, ListeningSession.boundary(offer, ready = true, preparing = false, currentChapterId = "c2", minutesAhead = 11.0, policy = policy))
        assertNull(ListeningSession.boundary(offer, ready = false, preparing = false, currentChapterId = "c2", minutesAhead = null, policy = policy))
    }

    @Test
    fun notNowHidesThePromptUntilTheNextBoundary() {
        val book = "b1"
        val dismissed = mutableSetOf<String>()
        assertEquals(Boundary.Ready, ListeningSession.visible(book, offer, Boundary.Ready, dismissed))
        dismissed += ListeningSession.key(book, offer, Boundary.Ready)
        assertNull(ListeningSession.visible(book, offer, Boundary.Ready, dismissed))
        // Nearing the end of the selection is the next boundary: the prompt comes back once.
        assertEquals(Boundary.NearEnd, ListeningSession.visible(book, offer, Boundary.NearEnd, dismissed))
        dismissed += ListeningSession.key(book, offer, Boundary.NearEnd)
        assertNull(ListeningSession.visible(book, offer, Boundary.NearEnd, dismissed))
        // Dismissed near the end, it does not come back as "ready" either.
        assertNull(ListeningSession.visible(book, offer, Boundary.Ready, dismissed))
        // A new set of chapters is a new boundary.
        val following = Offer(listOf("c5"), 20, "c4")
        assertEquals(Boundary.Ready, ListeningSession.visible(book, following, Boundary.Ready, dismissed))
        // So is another book.
        assertEquals(Boundary.Ready, ListeningSession.visible("b2", offer, Boundary.Ready, dismissed))
    }

    @Test
    fun dismissedNearTheEndFirstHidesTheReadyPromptOfTheSameOffer() {
        val dismissed = setOf(ListeningSession.key("b1", offer, Boundary.NearEnd))
        assertNull(ListeningSession.visible("b1", offer, Boundary.Ready, dismissed))
    }

    @Test
    fun selectionToKeepAddsTheOfferedChaptersInReadingOrder() {
        val order = listOf("c0", "c1", "c2", "c3", "c4", "c5")
        assertEquals(listOf("c0", "c1", "c2", "c3", "c4"), ListeningSession.withChapters(order, setOf("c2", "c0", "c1"), listOf("c4", "c3")))
        assertEquals(listOf("c1", "c5"), ListeningSession.withChapters(order, setOf("c5"), listOf("c1", "missing")))
    }
}
