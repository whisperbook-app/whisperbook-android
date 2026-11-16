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

    // A book whose first chapter begins with a line that is not read aloud: a title line in a
    // text file, a title page in an EPUB. Rows are in the book's own order.
    private fun row(
        block: String,
        chapter: String,
        text: String,
        id: String? = null,
        heading: Boolean = false,
        starts: Boolean = false,
        aside: Boolean = false,
    ) =
        Line(
            key = block,
            id = id,
            chapterId = chapter,
            blockId = block,
            text = text,
            // Before a chapter is planned every row counts as included, set aside or not.
            included = true,
            heading = heading,
            startsChapter = starts,
            aside = aside,
        )

    private val twoChapters =
        mapOf(
            "chapter-1" to ChapterName("chapter-1", "Chapter 1", 0),
            "chapter-2" to ChapterName("chapter-2", "Chapter 2", 1),
        )

    private fun page(lines: List<Line>) =
        Reading.items(lines, twoChapters).map {
            when (it) {
                is ChapterOpener -> "opener: ${it.title}"
                is Paragraph -> (if (it.heading) "heading: " else "text: ") + it.text
                else -> it.toString()
            }
        }

    @Test
    fun whatStandsBeforeAChaptersHeadingStandsBeforeItsOpenerAndTheHeadingIsNotRepeated() {
        val lines =
            listOf(
                row("b1", "chapter-1", "The Lamp Keeper", starts = true, aside = true),
                row("b2", "chapter-1", "Chapter 1", heading = true),
                row("b3", "chapter-1", "The fog came in before supper.", id = "u1"),
                row("b4", "chapter-2", "Chapter 2", heading = true, starts = true),
                row("b5", "chapter-2", "The letter arrived on a Tuesday.", id = "u2"),
            )
        assertEquals(
            listOf(
                "text: The Lamp Keeper",
                "opener: Chapter 1",
                "text: The fog came in before supper.",
                "opener: Chapter 2",
                "text: The letter arrived on a Tuesday.",
            ),
            page(lines),
        )
    }

    @Test
    fun aTitleLineBeforeTheOpenerIsNotCrossedOutOnceItsChapterIsPlanned() {
        // Once a chapter is planned, the plumbing reports text that is never read aloud as not
        // included, exactly as it reports a line the listener left out.
        val lines =
            listOf(
                row("b1", "chapter-1", "The Lamp Keeper", starts = true, aside = true)
                    .copy(included = false),
                row("b2", "chapter-1", "Chapter 1", heading = true),
                row("b3", "chapter-1", "The fog came in before supper.", id = "u1"),
            )
        val title = Reading.items(lines, twoChapters).first() as Paragraph
        assertEquals("The Lamp Keeper", title.text)
        assertFalse("The book's own title is not a line the listener left out", title.sentences.single().leftOut)
    }

    @Test
    fun aChapterThatBeginsWithTextReadAloudKeepsThatTextUnderItsOpener() {
        val lines =
            listOf(
                row("b1", "chapter-1", "It began in the fog.", id = "u1", starts = true),
                row("b2", "chapter-1", "A Later Heading", heading = true),
                row("b3", "chapter-1", "The fog came in before supper.", id = "u2"),
            )
        assertEquals(
            listOf(
                "opener: Chapter 1",
                "text: It began in the fog.",
                "heading: A Later Heading",
                "text: The fog came in before supper.",
            ),
            page(lines),
        )
    }

    @Test
    fun aChapterWithFrontMatterAndNoHeadingKeepsItUnderTheOpener() {
        val lines =
            listOf(
                row("b1", "chapter-1", "iii", starts = true, aside = true),
                row("b2", "chapter-1", "The fog came in before supper.", id = "u1"),
            )
        assertEquals(listOf("opener: Chapter 1", "text: iii", "text: The fog came in before supper."), page(lines))
    }

    @Test
    fun furnitureAndNotesAreSetAsideAndStoryTextIsNot() {
        assertTrue(isSetAside("furniture"))
        assertTrue(isSetAside("note"))
        assertTrue(isSetAside("unknown"))
        assertFalse(isSetAside("narration"))
        assertFalse(isSetAside("dialogue"))
        assertFalse(isSetAside("heading"))
        // A row whose role is not known is treated as story text.
        assertFalse(isSetAside(null))
        assertFalse(isSetAside(""))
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
    fun atTheEndOfTheStoryThePlayerSaysSoAndOffersToPlayItAgain() {
        // What the app sees right after the last line: the player still holds it, nothing lies ahead.
        val ended =
            SampleStory.playing.copy(playing = false, wantsToPlay = false, ended = true, finished = true)
        val player = model("u8", ended).player
        assertEquals(PlayerVoice.Finished, player.voice)
        assertEquals(PlayerButton.Play, player.button)
        assertTrue(player.enabled)
        assertNull("No line is waiting for a speaker at the end", player.lineId)
    }

    @Test
    fun aFinishedStoryOpenedLaterSaysSoWithoutAHeldLine() {
        val reopened =
            SampleStory.playing.copy(
                playing = false,
                wantsToPlay = false,
                holdsLine = false,
                finished = true,
            )
        val player = Reading.player(reopened, twelve, null, emptyMap())
        assertEquals(PlayerVoice.Finished, player.voice)
        assertEquals(PlayerButton.Play, player.button)
    }

    @Test
    fun aFinishedLongBookWithNothingQueuedStillOffersPlayNotPreparation() {
        // A long book at its end: no line is held and no recording is queued from a place.
        val ended =
            SampleStory.playing.copy(
                playing = false,
                wantsToPlay = false,
                holdsLine = false,
                queueReady = false,
                finished = true,
            )
        val player = Reading.player(ended, ReadyAudio.None, null, emptyMap())
        assertEquals(PlayerButton.Play, player.button)
        assertTrue(player.enabled)
        assertEquals(PlayerVoice.Finished, player.voice)
    }

    @Test
    fun hearingAgainStartsAtTheFirstLineThatCanBePlayed() {
        val lines =
            listOf(
                SampleStory.line(0, "The Long Road", included = false, recorded = false),
                SampleStory.line(1, "The Crossing", heading = true, id = null),
                SampleStory.line(2, "A line left out.", included = false),
                SampleStory.line(3, "Not recorded yet.", recorded = false),
                SampleStory.line(4, "The ferry was late."),
                SampleStory.line(5, "Nobody minded."),
            )
        assertEquals("u4", Reading.firstToHear(lines))
        assertNull(Reading.firstToHear(lines.take(4)))
    }

    @Test
    fun soundComingAgainAfterTheEndNamesTheSpeaker() {
        val again = SampleStory.playing.copy(finished = true)
        assertEquals(PlayerVoice.Speaking(Speaker.Named("Elsa")), model("u3", again).player.voice)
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
