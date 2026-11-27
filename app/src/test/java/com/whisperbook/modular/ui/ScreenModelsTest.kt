package com.whisperbook.modular.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenModelsTest {
    // Ready audio

    private fun take(id: String, seconds: Long, rate: Int = 44100) = Take(id, seconds * rate, rate)

    @Test
    fun readyAudioCountsWholeMinutesFromTheLineBeingHeard() {
        val takes = listOf(take("a", 300), take("b", 400), take("c", 120))
        assertEquals(ReadyAudio.Minutes(13, false), ReadyAudio.of(takes, null, 0, false, false))
        // From "b", thirty seconds in: 400 - 30 + 120 = 490 s.
        assertEquals(ReadyAudio.Minutes(8, false), ReadyAudio.of(takes, "b", 30_000, false, false))
    }

    @Test
    fun readyAudioSaysWhenItCanOnlyMeasureTheOpenPart() {
        val takes = listOf(take("a", 600))
        assertEquals(ReadyAudio.Minutes(10, true), ReadyAudio.of(takes, null, 0, true, true))
    }

    @Test
    fun readyAudioTellsUnderAMinuteNothingAndPreparingApart() {
        assertEquals(ReadyAudio.UnderAMinute, ReadyAudio.of(listOf(take("a", 40)), null, 0, false, false))
        assertEquals(ReadyAudio.None, ReadyAudio.of(emptyList(), null, 0, false, false))
        assertEquals(ReadyAudio.Preparing, ReadyAudio.of(emptyList(), null, 0, true, false))
        assertEquals(ReadyAudio.None, ReadyAudio.of(listOf(take("a", 40)), "a", 90_000, false, false))
        assertEquals(ReadyAudio.None, ReadyAudio.of(listOf(Take("a", 100, 0)), null, 0, false, false))
    }

    // Numbers

    @Test
    fun numbersAreWrittenInWordsUpToNinetyNine() {
        assertEquals("twelve", Numbers.words(12))
        assertEquals("Twelve", Numbers.sentenceWords(12))
        assertEquals("forty-two", Numbers.words(42))
        assertEquals("ninety", Numbers.words(90))
        assertEquals("one", Numbers.words(1))
        assertEquals("134", Numbers.words(134))
        assertEquals("-3", Numbers.words(-3))
    }

    @Test
    fun paceIsShownShortAndCyclesThroughFourSteps() {
        assertEquals("1×", Numbers.pace(1f))
        assertEquals("1.25×", Numbers.pace(1.25f))
        assertEquals("1.5×", Numbers.pace(1.5f))
        assertEquals("0.75×", Numbers.pace(0.75f))
        assertEquals(1.25f, Numbers.nextPace(1f))
        assertEquals(1.5f, Numbers.nextPace(1.25f))
        assertEquals(0.75f, Numbers.nextPace(1.5f))
        assertEquals(1f, Numbers.nextPace(0.75f))
        assertEquals(1f, Numbers.nextPace(2f))
    }

    // Your stories

    private fun home(
        current: Boolean = true,
        started: Boolean = true,
        shelf: List<ShelfFact> = emptyList(),
        import: ImportFact? = null,
        finished: Boolean = false,
        paused: Boolean = false,
    ) =
        Home.build(
            hour = 21,
            currentId = "long-road".takeIf { current },
            currentName = "The Long Road.epub".takeIf { current },
            started = started,
            chapter = SampleStory.chapters[2],
            ready = ReadyAudio.Minutes(12, false),
            shelf = shelf,
            import = import,
            opening = false,
            finished = finished,
            paused = paused,
        )

    // The greeting

    @Test
    fun theGreetingFollowsTheHourOfTheDay() {
        for (hour in 5..11) assertEquals("hour $hour", "Good morning", greetingFor(hour))
        for (hour in 12..17) assertEquals("hour $hour", "Good afternoon", greetingFor(hour))
        for (hour in 18..23) assertEquals("hour $hour", "Good evening", greetingFor(hour))
    }

    @Test
    fun lateAtNightTheGreetingIsStillTheEveningsNotAFarewell() {
        // "Good night" takes leave; someone opening a story at two in the morning is arriving.
        for (hour in 0..4) assertEquals("hour $hour", "Good evening", greetingFor(hour))
    }

    @Test
    fun anHourOutsideTheDayWrapsAroundTheClock() {
        assertEquals(greetingFor(0), greetingFor(24))
        assertEquals(greetingFor(5), greetingFor(29))
        assertEquals(greetingFor(23), greetingFor(-1))
        assertEquals("Good morning", greetingFor(-15))
    }

    @Test
    fun homeGreetsByTheHourItIsGiven() {
        assertEquals("Good evening", home().greeting)
    }

    // The end of a story

    private fun heard(lastLine: Boolean? = true, planned: Boolean = true) = ChapterHearing(planned, lastLine)

    @Test
    fun aStoryIsHeardToTheEndWhenNoPlaceIsSavedAndItsLastLineWasHeard() {
        assertTrue(heardToTheEnd(null, listOf(heard(), heard(), heard())))
    }

    @Test
    fun linesSkippedOnTheWayDoNotKeepAStoryFromItsEnd() {
        assertTrue(heardToTheEnd(null, listOf(heard(lastLine = false), heard())))
    }

    @Test
    fun aStoryWithASavedPlaceIsNotAtItsEnd() {
        assertFalse(heardToTheEnd("u8", listOf(heard(), heard())))
    }

    @Test
    fun aStoryMadeReadyButNeverHeardIsNotAtItsEnd() {
        assertFalse(heardToTheEnd(null, listOf(heard(lastLine = false), heard(lastLine = false))))
    }

    @Test
    fun waitingForTheNextChaptersScriptIsNotTheEnd() {
        val waiting = listOf(heard(), heard(lastLine = null, planned = false))
        assertFalse(heardToTheEnd(null, waiting))
    }

    @Test
    fun aLastChapterWithNothingReadAloudLeavesTheEndToTheOneBefore() {
        assertTrue(heardToTheEnd(null, listOf(heard(), heard(lastLine = null))))
        assertFalse(heardToTheEnd(null, listOf(heard(lastLine = false), heard(lastLine = null))))
    }

    @Test
    fun aStoryWithNothingReadAloudHasNoEndToReach() {
        assertFalse(heardToTheEnd(null, emptyList()))
        assertFalse(heardToTheEnd(null, listOf(heard(lastLine = null))))
    }

    // The Conductor's own word, when the view carries it (the head of a long book).

    @Test
    fun theConductorsWordThatAStoryEndedIsEnoughWithoutCountingLines() {
        assertTrue(storyFinished(published = true, savedLineId = null, chapters = emptyList()))
    }

    @Test
    fun withoutTheConductorsWordALongBookIsNotKnownToBeFinished() {
        assertFalse(storyFinished(published = false, savedLineId = null, chapters = emptyList()))
    }

    @Test
    fun aViewThatCarriesNoWordFallsBackOnWhatWasHeard() {
        assertTrue(storyFinished(published = null, savedLineId = null, chapters = listOf(heard(), heard())))
        assertFalse(storyFinished(published = null, savedLineId = "u8", chapters = listOf(heard(), heard())))
    }

    @Test
    fun aFinishedBookOnTheShelfSaysSoInsteadOfNotStarted() {
        val shelf =
            home(
                    shelf =
                        listOf(
                            ShelfFact("winter", "Winter Letters.txt", false, null, finished = true),
                            ShelfFact("nine", "Nine Tales", false, null),
                        )
                )
                .shelf
        assertEquals(ShelfState.Finished, shelf[0].state)
        assertEquals(ShelfState.NotStarted, shelf[1].state)
        assertFalse("A finished book has no place in it", shelf[0].state.started)
    }

    @Test
    fun homeSaysAFinishedStoryWasHeardToTheEndAndNamesNoChapter() {
        val current = home(started = false, finished = true).current!!
        assertTrue(current.finished)
        assertNull(current.chapter)
        assertFalse(current.started)
    }

    @Test
    fun aStoryInProgressIsNotFinished() {
        assertFalse(home().current!!.finished)
        assertEquals("The Crossing", home().current!!.chapter?.title)
    }

    @Test
    fun homeShowsTheCurrentBookWithItsChapterAndWhatIsReady() {
        val current = home().current!!
        assertEquals("The Long Road", current.title)
        assertEquals("The Crossing", current.chapter?.title)
        assertEquals(ReadyAudio.Minutes(12, false), current.ready)
        assertTrue(current.started)
        assertTrue(home().greeting.isNotEmpty())
    }

    @Test
    fun theShelfLeavesOutTheCurrentBookAndTellsEachBooksPlace() {
        val shelf =
            home(
                    shelf =
                        listOf(
                            ShelfFact("long-road", "The Long Road.epub", true, 2),
                            ShelfFact("winter", "Winter Letters.txt", false, null),
                            ShelfFact("nine", "Nine Tales", true, 1),
                            ShelfFact("orchard", "The Orchard.pdf", true, null),
                            ShelfFact("old", "An Old Book", null, null),
                        )
                )
                .shelf
        assertEquals(listOf("Winter Letters", "Nine Tales", "The Orchard", "An Old Book"), shelf.map { it.title })
        assertEquals(ShelfState.NotStarted, shelf[0].state)
        assertEquals(ShelfState.Reading(2), shelf[1].state)
        assertEquals(ShelfState.Reading(null), shelf[2].state)
        assertEquals(ShelfState.Unknown, shelf[3].state)
        assertFalse(shelf[0].state.started)
        assertTrue(shelf[1].state.started)
    }

    @Test
    fun aBooksClothIsChosenFromItsIdAndStaysTheSame() {
        assertEquals(clothFor("long-road"), clothFor("long-road"))
        assertTrue(clothFor("long-road") in Palette.Cloth.indices)
        assertTrue(listOf("a", "b", "c", "d", "e", "f", "g", "h").map { clothFor(it) }.toSet().size > 1)
        assertEquals(home().current!!.cloth, clothFor("long-road"))
    }

    @Test
    fun aPausedStorySaysSoUntilItIsHeardToTheEnd() {
        assertTrue(home(paused = true).current!!.paused)
        assertFalse(home().current!!.paused)
        // A story heard to its end has nothing left to prepare: no pause to lift.
        assertFalse(home(paused = true, finished = true).current!!.paused)
    }

    @Test
    fun withNoBookOpenThereIsNoCurrentStory() {
        assertNull(home(current = false).current)
    }

    @Test
    fun aBookIsCalledByItsOwnTitleWhenItsTextGivesOne() {
        assertEquals("The Lamp Keeper", storyTitle("the-lamp-keeper.txt", "The Lamp Keeper"))
        assertEquals("The Lamp Keeper", storyTitle("the-lamp-keeper.txt", "  The Lamp Keeper "))
        // A title is shown as written, even when it looks like a file name.
        assertEquals("Notes.txt", storyTitle("scan-0042.pdf", "Notes.txt"))
    }

    @Test
    fun aBookWithoutATitleOfItsOwnIsCalledByItsFileName() {
        assertEquals("the-lamp-keeper", storyTitle("the-lamp-keeper.txt", null))
        assertEquals("the-lamp-keeper", storyTitle("the-lamp-keeper.txt", ""))
        assertEquals("the-lamp-keeper", storyTitle("the-lamp-keeper.txt", "   "))
    }

    @Test
    fun yourStoriesShowsEachBooksOwnTitle() {
        val model =
            Home.build(
                hour = 21,
                currentId = "lamp",
                currentName = "the-lamp-keeper.txt",
                currentTitle = "The Lamp Keeper",
                started = false,
                chapter = null,
                ready = ReadyAudio.Minutes(12, false),
                shelf =
                    listOf(
                        ShelfFact("winter", "winter-letters.txt", false, null, title = "Winter Letters"),
                        ShelfFact("nine", "Nine Tales.epub", true, 1),
                    ),
                import = null,
                opening = false,
            )
        assertEquals("The Lamp Keeper", model.current!!.title)
        assertEquals(listOf("Winter Letters", "Nine Tales"), model.shelf.map { it.title })
    }

    @Test
    fun titlesDropTheFileExtensionOnly() {
        assertEquals("The Long Road", displayTitle("The Long Road.epub"))
        assertEquals("Notes v1.2", displayTitle("Notes v1.2"))
        assertEquals("Mr. Fox", displayTitle("Mr. Fox.PDF"))
        assertEquals(".txt", displayTitle(".txt"))
    }

    private fun importFact(state: String, phase: String = "document.extract", total: Long = 340, retry: Boolean = false) =
        ImportFact("attempt", "big.pdf", state, "Extracting text from your book", phase, "application/pdf", 12, total, retry)

    @Test
    fun anArrivingStorySaysWhatIsHappeningAndHowFar() {
        val arriving = home(import = importFact("preparing")).arriving!!
        assertEquals("big", arriving.title)
        assertEquals("Extracting text from your book", arriving.happening)
        assertEquals(ArrivalState.Working, arriving.state)
        assertEquals(CountUnit.Page, arriving.progress!!.unit)
        assertEquals(12L, arriving.progress!!.current)
        assertEquals(340L, arriving.progress!!.total)
        assertEquals(12f / 340f, arriving.fraction!!, 0.0001f)
        assertFalse(arriving.canRetry)
    }

    @Test
    fun anArrivingStoryCountsChaptersWhileItsPeopleAreFound() {
        val fact =
            importFact("preparing", phase = "cast.mentions")
                .copy(message = "Finding chapters and character proposals", count = chapters(2, 36))
        val progress = Home.arriving(fact)!!.progress!!
        assertEquals(CountUnit.Chapter, progress.unit)
        // Two chapters are done: the third is the one being read now.
        assertEquals(3L, progress.current)
        assertEquals(36L, progress.total)
        assertEquals(2f / 36f, progress.fraction, 0.0001f)
    }

    // How far a long step has come

    private fun chapters(done: Long, total: Long, startedAt: Long = 0, startedDone: Long = 0, now: Long = 0) =
        ProgressFact(CountUnit.Chapter, done, total, startedAt, startedDone, now)

    @Test
    fun aCountNeedsAUnitAndATotal() {
        assertNull(Progress.of(ProgressFact(null, 3, 36, 0, 0, 0)))
        assertNull(Progress.of(chapters(0, 0)))
    }

    @Test
    fun pagesCountWhatIsDoneAndChaptersTheOneBeingWorkedOn() {
        assertEquals(120L, Progress.of(ProgressFact(CountUnit.Page, 120, 2390, 0, 0, 0))!!.current)
        assertEquals(3L, Progress.of(chapters(2, 36))!!.current)
        // The last chapter is never counted past the total.
        assertEquals(36L, Progress.of(chapters(36, 36))!!.current)
    }

    @Test
    fun timeLeftIsOnlyGivenOnceSomethingHasBeenDoneForAWhile() {
        val minute = 60_000L
        assertNull(Progress.of(chapters(0, 20, startedAt = 0, now = 10 * minute))!!.minutesLeft)
        assertNull(Progress.of(chapters(1, 20, startedAt = 0, now = 10_000))!!.minutesLeft)
        // Five chapters in ten minutes: fifteen more take thirty.
        assertEquals(30, Progress.of(chapters(5, 20, startedAt = 0, now = 10 * minute))!!.minutesLeft)
    }

    @Test
    fun timeLeftIsMeasuredFromWhereThisCountBegan() {
        val minute = 60_000L
        // Preparation picked up at chapter ten: four chapters in eight minutes, six more to go.
        val resumed = chapters(13, 19, startedAt = 0, startedDone = 9, now = 8 * minute)
        assertEquals(12, Progress.of(resumed)!!.minutesLeft)
    }

    @Test
    fun aFinishedCountHasNoTimeLeft() {
        assertNull(Progress.of(chapters(20, 20, startedAt = 0, now = 600_000))!!.minutesLeft)
    }

    @Test
    fun aLongChapterFillsItsShareOfTheLineAsItIsPlanned() {
        // The first of two chosen chapters, three quarters planned: the line stands at three eighths.
        val progress = Progress.of(chapters(0, 2).copy(within = 0.75))!!
        assertEquals(1L, progress.current)
        assertEquals(0.375f, progress.fraction, 0.0001f)
        assertEquals(1f, Progress.of(chapters(2, 2).copy(within = 0.5))!!.fraction, 0.0001f)
    }

    @Test
    fun pagesAreOnlyCountedWhileAPdfIsBeingExtracted() {
        assertNull(Home.arriving(importFact("preparing", phase = "document.prepare"))!!.fraction)
        assertNull(Home.arriving(importFact("preparing", total = 0))!!.fraction)
    }

    @Test
    fun aStoppedOrFailedArrivalOffersRetryOnlyWhenItsSourceIsKept() {
        assertEquals(ArrivalState.Stopped, Home.arriving(importFact("cancelled", retry = true))!!.state)
        assertTrue(Home.arriving(importFact("cancelled", retry = true))!!.canRetry)
        assertEquals(ArrivalState.Failed, Home.arriving(importFact("error"))!!.state)
        assertFalse(Home.arriving(importFact("error"))!!.canRetry)
    }

    @Test
    fun aFinishedImportIsNotShown() {
        assertNull(Home.arriving(importFact("ready")))
        assertNull(Home.arriving(null))
    }

    @Test
    fun theGreetingIsNeverEmpty() {
        assertTrue(greetingFor(9).isNotEmpty())
    }

    // Who is speaking?

    @Test
    fun theSpeakerSheetPutsTheLinesOwnSpeakerFirstThenTheMostRecentPeople() {
        val sheet = SpeakerSheet.build("u6", SampleStory.lines, SampleStory.people)!!
        assertEquals("“I keep everything,”", sheet.text)
        assertEquals(Speaker.Named("Elsa"), sheet.current)
        assertEquals(listOf("elsa", "tom", STORYTELLER, SOMEONE_ELSE), sheet.choices.map { it.id })
        assertEquals(listOf(true, false, false, false), sheet.choices.map { it.selected })
        assertTrue(sheet.canListenFromHere)
        assertFalse(sheet.leftOut)
    }

    @Test
    fun aStorytellerLineListsRecentPeopleBeforeTheStoryteller() {
        val sheet = SpeakerSheet.build("u7", SampleStory.lines, SampleStory.people)!!
        assertEquals(Speaker.Storyteller, sheet.current)
        assertEquals(listOf("elsa", "tom", STORYTELLER, SOMEONE_ELSE), sheet.choices.map { it.id })
        assertTrue(sheet.choices[2].selected)
    }

    @Test
    fun aLineWithoutARecordingCannotBeListenedFromYet() {
        assertFalse(SpeakerSheet.build("u8", SampleStory.lines, SampleStory.people)!!.canListenFromHere)
    }

    @Test
    fun onlyPeopleTheListenerHasMetAreOffered() {
        val sheet = SpeakerSheet.build("u8", SampleStory.lines, SampleStory.people.take(1))!!
        assertEquals(listOf("elsa", STORYTELLER, SOMEONE_ELSE), sheet.choices.map { it.id })
        assertEquals(Speaker.SomeoneElse, sheet.current)
        assertTrue(sheet.choices.none { it.selected })
    }

    @Test
    fun aLineThatIsNotOnThePageHasNoSheet() {
        assertNull(SpeakerSheet.build("gone", SampleStory.lines, SampleStory.people))
    }

    // Contents

    private fun chapter(
        n: Int,
        selected: Boolean = true,
        begun: Boolean = false,
        ready: Boolean = false,
        heard: Boolean? = null,
    ) = Chapter(ChapterName("c$n", "Chapter title $n", n - 1), selected, begun, ready, heard)

    private val bookChapters =
        listOf(
            chapter(1, begun = true, ready = true, heard = true),
            chapter(2, begun = true, ready = true, heard = false),
            chapter(3, begun = true, ready = true),
            chapter(4),
            chapter(5, selected = false),
            chapter(6),
            chapter(7, begun = true),
            chapter(8, begun = true, ready = true, heard = null),
        )

    private fun contents(preparing: Boolean = true, number: Int? = null) =
        Contents.build("The Long Road", bookChapters, "c3", ReadyAudio.Minutes(12, false), preparing, number)

    @Test
    fun contentsGivesEachChapterAPlainState() {
        val states = contents().rows.map { it.state }
        assertEquals(ChapterState.Heard, states[0])
        assertEquals(ChapterState.Ready, states[1])
        assertEquals(ChapterState.Here(ReadyAudio.Minutes(12, false)), states[2])
        assertEquals(ChapterState.GettingReady, states[3])
        assertEquals(ChapterState.LeftOut, states[4])
        assertEquals(ChapterState.NotReadyYet, states[5])
        assertEquals(ChapterState.PartlyReady, states[6])
        assertEquals(ChapterState.Ready, states[7])
        assertEquals(listOf(1, 2, 3, 4, 5, 6, 7, 8), contents().rows.map { it.number })
    }

    @Test
    fun whileTheListenersOwnChapterIsStillWantingAudioNoLaterChapterIsGettingReady() {
        val chapters = listOf(chapter(1, begun = true), chapter(2))
        val rows = Contents.build("B", chapters, "c1", ReadyAudio.Preparing, true, null).rows
        assertEquals(ChapterState.Here(ReadyAudio.Preparing), rows[0].state)
        assertEquals(ChapterState.NotReadyYet, rows[1].state)
    }

    @Test
    fun nothingIsGettingReadyWhenPreparationIsNotRunning() {
        val states = contents(preparing = false).rows.map { it.state }
        assertEquals(ChapterState.NotReadyYet, states[3])
        assertTrue(states.none { it == ChapterState.GettingReady })
    }

    @Test
    fun theChapterThePreparationNamesIsTheOneGettingReady() {
        val states = contents(number = 7).rows.map { it.state }
        assertEquals(ChapterState.GettingReady, states[6])
        assertEquals(ChapterState.NotReadyYet, states[3])
    }

    @Test
    fun aChapterIsOnlyHeardWhenThePlumbingSaysEveryLineWas() {
        val unknown = Contents.build("B", listOf(chapter(1, begun = true, ready = true, heard = null)), null, ReadyAudio.None, false, null)
        assertEquals(ChapterState.Ready, unknown.rows.single().state)
    }

    // The people in this story

    private val voices = mapOf("lyra" to "Lyra", "hugo" to "Hugo", "sol" to "Sol")

    @Test
    fun thePeopleListStartsWithTheStorytellerAndNamesEachVoice() {
        val cast = Cast.build(SampleStory.people, SampleStory.lines, voices, "sol", "elsa")
        assertEquals(listOf(STORYTELLER, "elsa", "tom"), cast.rows.map { it.id })
        assertEquals(listOf("Sol", "Lyra", "Hugo"), cast.rows.map { it.voiceName })
        assertEquals(listOf(false, true, false), cast.rows.map { it.speakingNow })
    }

    @Test
    fun aVoiceSampleIsALineOfTheirsAlreadyHeardAndRecorded() {
        val cast = Cast.build(SampleStory.people, SampleStory.lines, voices, "sol", null)
        assertEquals("u2", cast.rows[0].sampleLineId)
        assertEquals("u3", cast.rows[1].sampleLineId)
        assertNull(cast.rows[2].sampleLineId)
    }

    @Test
    fun aPersonWithoutAChosenVoiceIsGivenTheVoiceTheirLinesUse() {
        val unchosen = listOf(Person("tom", "Tom", null))
        assertEquals("Hugo", Cast.build(unchosen, SampleStory.lines, voices, null, null).rows[1].voiceName)
        assertNull(Cast.build(listOf(Person("ann", "Ann", null)), SampleStory.lines, voices, null, null).rows[1].voiceName)
    }

    // Navigation

    @Test
    fun systemBackWalksFromContentsToReadingToTheShelfAndStaysThere() {
        var stack = Navigation.stackFor(Screen.Contents)
        assertEquals(listOf(Screen.Home, Screen.Reading, Screen.Contents), stack)
        stack = Navigation.back(stack)
        assertEquals(Screen.Reading, stack.last())
        stack = Navigation.back(stack)
        assertEquals(listOf(Screen.Home), stack)
        assertEquals(listOf(Screen.Home), Navigation.back(stack))
    }

    @Test
    fun peopleAndSettingsHaveTheirOwnWayBack() {
        assertEquals(listOf(Screen.Home, Screen.Reading, Screen.People), Navigation.stackFor(Screen.People))
        assertEquals(listOf(Screen.Home, Screen.Settings), Navigation.stackFor(Screen.Settings))
    }

    @Test
    fun theStorysOwnSettingsLiveInsideTheStoryNotOffTheShelf() {
        assertEquals(listOf(Screen.Home, Screen.Reading, Screen.Book), Navigation.stackFor(Screen.Book))
        assertEquals(Screen.Reading, Navigation.back(Navigation.stackFor(Screen.Book)).last())
        assertEquals(listOf(Screen.Home), Navigation.without(Navigation.stackFor(Screen.Book), story = false))
    }

    @Test
    fun withoutAnOpenStoryOnlyTheShelfAndSettingsRemain() {
        assertEquals(listOf(Screen.Home), Navigation.without(Navigation.stackFor(Screen.Contents), story = false))
        assertEquals(
            listOf(Screen.Home, Screen.Settings),
            Navigation.without(Navigation.stackFor(Screen.Settings), story = false),
        )
        assertNotNull(Navigation.without(Navigation.stackFor(Screen.People), story = true))
    }
}
