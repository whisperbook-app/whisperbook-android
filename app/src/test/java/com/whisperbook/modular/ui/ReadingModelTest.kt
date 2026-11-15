package com.whisperbook.modular.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingModelTest {
    private val twelve = ReadyAudio.Minutes(12, atLeast = false)

    private fun model(lineId: String? = "u3", facts: PlaybackFacts = SampleStory.playing) =
        Reading.build(SampleStory.lines, SampleStory.names, SampleStory.peopleNames, facts, twelve, lineId)

    @Test
    fun aChapterOpensWithItsNumberAndTitleAndTheHeadingIsNotRepeatedAsText() {
        val items = model().items
        val opener = items.first() as ChapterOpener
        assertEquals(3, opener.number)
        assertEquals("The Crossing", opener.title)
        assertEquals("u0", opener.lineId)
        assertEquals(3, items.filterIsInstance<Paragraph>().size)
        assertTrue(items.filterIsInstance<Paragraph>().none { it.text == "The Crossing" })
    }

    @Test
    fun sentencesOfOneBlockMakeOneParagraphInOrder() {
        val second = model().items.filterIsInstance<Paragraph>()[1]
        assertEquals(listOf("u3", "u4", "u5"), second.sentences.map { it.id })
        assertEquals(
            "“You kept the ticket all this time?” she asked. “I thought you had thrown it away.”",
            second.text,
        )
    }

    @Test
    fun theSpokenSentenceIsTheOneBeingPlayed() {
        val model = model("u3")
        assertEquals("u3", model.spokenLineId)
        assertEquals(2, model.indexOf("u3"))
        assertEquals("“You kept the ticket all this time?”", model.sentence("u3")?.text)
    }

    @Test
    fun aLineThatIsNotOnThePageIsNotMarked() {
        val model = model("elsewhere")
        assertNull(model.spokenLineId)
        assertEquals(-1, model.indexOf("elsewhere"))
        assertNull(model.player.lineId)
    }

    @Test
    fun thePlayerNamesWhoIsSpeakingFromTheLinesSpeaker() {
        assertEquals(PlayerVoice.Speaking(Speaker.Named("Elsa")), model("u3").player.voice)
        assertEquals(PlayerVoice.Speaking(Speaker.Storyteller), model("u4").player.voice)
        assertEquals(PlayerButton.Pause, model("u3").player.button)
        assertEquals(twelve, model("u3").player.ready)
    }

    @Test
    fun aSpeakerWithoutAKnownNameIsSomeone() {
        val unnamed =
            Reading.build(SampleStory.lines, SampleStory.names, emptyMap(), SampleStory.playing, twelve, "u3")
        assertEquals(PlayerVoice.Speaking(Speaker.SomeoneElse), unnamed.player.voice)
    }

    @Test
    fun pausedOnALineSaysWhoSpeaksNextAndOffersPlay() {
        val paused = SampleStory.playing.copy(playing = false, wantsToPlay = false)
        val player = model("u8", paused).player
        assertEquals(PlayerVoice.Next(Speaker.Named("Tom")), player.voice)
        assertEquals(PlayerButton.Play, player.button)
        assertTrue(player.enabled)
    }

    @Test
    fun withNothingReadyThePlayerOffersToPrepareAndIsQuiet() {
        val nothing =
            SampleStory.playing.copy(
                playing = false,
                wantsToPlay = false,
                holdsLine = false,
                queueReady = false,
            )
        val player = Reading.player(nothing, ReadyAudio.None, null, emptyMap())
        assertEquals(PlayerButton.Prepare, player.button)
        assertEquals(PlayerVoice.Quiet, player.voice)
        assertTrue(player.enabled)
        assertNull(player.lineId)
    }

    @Test
    fun whilePreparingWithNothingToPlayTheButtonWaits() {
        val busy =
            SampleStory.playing.copy(
                playing = false,
                holdsLine = false,
                queueReady = false,
                preparing = true,
            )
        val player = Reading.player(busy, ReadyAudio.Preparing, null, emptyMap())
        assertFalse(player.enabled)
        assertEquals(PlayerVoice.Waiting, player.voice)
    }

    @Test
    fun aReloadingPageDisablesThePlayerUnlessSoundIsComing() {
        val reloading = SampleStory.playing.copy(playing = false, refreshing = true)
        assertFalse(Reading.player(reloading, twelve, null, emptyMap()).enabled)
        assertTrue(Reading.player(reloading.copy(playing = true), twelve, null, emptyMap()).enabled)
    }

    @Test
    fun textNotPlannedYetCanBeReadButLeadsToItsChapter() {
        val pending =
            listOf(
                SampleStory.line(1, "Snow fell.", chapter = "c4", pending = true, id = null, starts = true)
            )
        val items = Reading.items(pending, SampleStory.names)
        assertEquals("The Inn", (items[0] as ChapterOpener).title)
        val sentence = (items[1] as Paragraph).sentences.single()
        assertNull(sentence.id)
        assertEquals("c4", sentence.pendingChapterId)
    }

    @Test
    fun aLineLeftOutIsMarkedSo() {
        val lines = listOf(SampleStory.line(1, "A footnote.", included = false))
        assertTrue((Reading.items(lines, SampleStory.names).single() as Paragraph).sentences.single().leftOut)
    }

    @Test
    fun noOpenerIsShownInTheMiddleOfAChapterOrForAnUnknownChapter() {
        val middle = listOf(SampleStory.line(5, "Later."))
        assertTrue(Reading.items(middle, SampleStory.names).none { it is ChapterOpener })
        val unknown = listOf(SampleStory.line(5, "Later.", chapter = "nowhere", starts = true))
        assertTrue(Reading.items(unknown, SampleStory.names).none { it is ChapterOpener })
    }

    @Test
    fun aTitleThatAlreadyGivesTheNumberIsNotNumberedTwice() {
        assertTrue(Reading.titleGivesNumber("Chapter 3"))
        assertTrue(Reading.titleGivesNumber("chapitre iv"))
        assertTrue(Reading.titleGivesNumber("12."))
        assertFalse(Reading.titleGivesNumber("The Crossing"))
        val names = mapOf("c3" to ChapterName("c3", "Chapter 3", 2))
        val lines = listOf(SampleStory.line(1, "It rained.", starts = true))
        assertNull((Reading.items(lines, names).first() as ChapterOpener).number)
    }

    @Test
    fun aChapterWhoseTitleIsUnknownTakesItFromItsHeadingOrShowsNoOpener() {
        val names = mapOf("c3" to ChapterName("c3", "", 2))
        val headed = listOf(SampleStory.line(0, "The Crossing", starts = true, heading = true))
        assertEquals("The Crossing", (Reading.items(headed, names).single() as ChapterOpener).title)
        val plain = listOf(SampleStory.line(1, "It rained.", starts = true))
        assertTrue(Reading.items(plain, names).single() is Paragraph)
    }
}
