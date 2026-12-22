package com.whisperbook.modular.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import com.whisperbook.modular.SamePerson

/**
 * Debug builds only. Draws one designed screen from an authored sample story ("The Long Road",
 * chapter three, "The Crossing"), built through the same pure builders the app uses. Nothing here
 * reads the library or the native processors, and nothing a tap does is carried out.
 *
 * `adb shell am start -n com.whisperbook.modular.debug/com.whisperbook.modular.ui.PreviewActivity
 * --es screen home|home-many|home-preparing|home-paused|book-paused|arriving|reading|preparing|speaker|contents|people|people-same|people-confirmed|book|
 * settings|settings-nostory|library|library-archived|library-archived-shown|library-delete|models|
 * model-pack|model-pack-working|voices|home-long-title`
 */
class PreviewActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val screen = intent.getStringExtra("screen") ?: "home"
        setContent { WhisperbookTheme { Sample(screen) } }
    }
}

private object SampleState {
    val twelve = ReadyAudio.Minutes(12, atLeast = false)
    val chapterTitles =
        listOf(
            "The Quay", "The Ticket", "The Crossing", "The Inn", "Notes on the Text", "The Bridge",
            "Snow", "The Pass",
        )
    val chapterNames =
        chapterTitles.mapIndexed { index, title -> ChapterName("c${index + 1}", title, index) }
    val people =
        listOf(
            Person("elsa", "Elsa", "lyra"),
            Person("tom", "Tom", "hugo"),
            Person("hart", "Miss Hart", "lyra"),
            Person("ferryman", "The ferryman", "sol"),
        )
    val names = people.associate { it.id to it.name }
    val voices = mapOf("lyra" to "Lyra", "hugo" to "Hugo", "sol" to "Sol")

    private var count = 0

    private fun line(
        text: String,
        block: String,
        speaker: String = STORYTELLER,
        starts: Boolean = false,
        heading: Boolean = false,
        heard: Boolean = false,
    ): Line {
        val n = count++
        return Line(
            key = "k$n",
            id = "u$n",
            chapterId = "c3",
            blockId = block,
            text = text,
            speakerId = speaker,
            voiceId =
                when (speaker) {
                    "elsa", "hart" -> "lyra"
                    "tom" -> "hugo"
                    else -> "sol"
                },
            recorded = true,
            heard = heard,
            heading = heading,
            startsChapter = starts,
        )
    }

    val lines =
        listOf(
            line("The Crossing", "h", starts = true, heading = true, heard = true),
            line("The ferry was late, and nobody on the quay seemed to mind.", "p1", heard = true),
            line("The rain had stopped an hour before.", "p1", heard = true),
            line("“You kept the ticket all this time?”", "p2", speaker = "elsa", heard = true),
            line("she asked.", "p2"),
            line("“I thought you had thrown it away.”", "p2", speaker = "elsa"),
            line("“I keep everything,” Tom said.", "p3", speaker = "elsa"),
            line("“That is the whole trouble with me.”", "p3", speaker = "tom"),
            line("She laughed, and the gulls rose from the rail all at once.", "p4"),
            line("The boat came in under a grey sky, slow as a held breath.", "p5"),
            line("“Mind the step,” said the ferryman.", "p6", speaker = "ferryman", heard = true),
            line("Miss Hart was already aboard.", "p7"),
            line("“You are late, both of you.”", "p7", speaker = "hart", heard = true),
        )
    const val SPOKEN = "u3"
    const val PICKED = "u6"

    val playing =
        PlaybackFacts(
            playing = true,
            wantsToPlay = true,
            holdsLine = true,
            ended = false,
            queueReady = true,
            preparing = true,
            refreshing = false,
            pace = 1f,
        )

    /** An id whose cover takes the wanted cloth, so the sample matches the design's colours. */
    fun idFor(name: String, cloth: Int): String =
        (0..200).map { "$name-$it" }.first { clothFor(it) == cloth }

    val reading =
        Reading.build(lines, chapterNames.associateBy { it.id }, names, playing, twelve, SPOKEN)

    val shelf =
        listOf(
            ShelfFact(idFor("winter-letters", 1), "Winter Letters", false, null),
            ShelfFact(idFor("the-orchard", 2), "The Orchard", true, null),
            ShelfFact(idFor("nine-tales", 3), "Nine Tales", true, 1),
        )

    /** A full shelf: enough books that the foot of the page is far below the fold. */
    val manyBooks =
        shelf +
            listOf(
                ShelfFact(idFor("the-salt-road", 0), "The Salt Road", true, 4),
                ShelfFact(idFor("harbour-lights", 1), "Harbour Lights", false, null),
                ShelfFact(idFor("a-year-in-provence-notes", 2), "Notes from the Hill Country", true, 9),
                ShelfFact(idFor("the-glass-house", 3), "The Glass House", false, null),
                ShelfFact(idFor("letters-home", 0), "Letters Home", true, 2),
                ShelfFact(idFor("the-tide-clock", 1), "The Tide Clock", false, null),
            )

    val home =
        Home.build(
            hour = 21,
            currentId = idFor("the-long-road", 0),
            currentName = "The Long Road",
            started = true,
            chapter = chapterNames[2],
            ready = twelve,
            shelf = shelf,
            import = null,
            opening = false,
        )

    val contents =
        Contents.build(
            bookTitle = "The Long Road",
            chapters =
                listOf(
                    Chapter(chapterNames[0], selected = true, begun = true, ready = true, heard = true),
                    Chapter(chapterNames[1], selected = true, begun = true, ready = true, heard = true),
                    Chapter(chapterNames[2], selected = true, begun = true, ready = true, heard = false),
                    Chapter(chapterNames[3], selected = true, begun = true, ready = false, heard = false),
                    Chapter(chapterNames[4], selected = false, begun = false, ready = false, heard = false),
                    Chapter(chapterNames[5], selected = true, begun = false, ready = false, heard = false),
                    Chapter(chapterNames[6], selected = true, begun = false, ready = false, heard = false),
                    Chapter(chapterNames[7], selected = true, begun = true, ready = false, heard = false),
                ),
            currentChapterId = "c3",
            ready = twelve,
            preparing = true,
            preparingNumber = null,
        )

    val cast = Cast.build(people, lines, voices, "sol", speakingNowId = "elsa")

    /** A described person the ranker names: "the doctor" is probably Mr. Losberne. */
    val castAsking =
        Cast.build(
            people + Person("doctor", "The doctor", "sol") + Person("losberne", "Mr. Losberne", "hugo"),
            lines,
            voices,
            "sol",
            speakingNowId = "elsa",
            asks = mapOf("doctor" to SamePerson.Ask("cand-doctor", "cand-losberne", "Mr. Losberne")),
        )

    /** After "Same person": one Mr. Losberne, and no doctor row. */
    val castConfirmed =
        Cast.build(
            people + Person("losberne", "Mr. Losberne", "hugo"),
            lines,
            voices,
            "sol",
            speakingNowId = "elsa",
            also = mapOf("losberne" to listOf(SamePerson.Also("cand-doctor", "the doctor"))),
        )

    private const val MINUTE = 60_000L

    /** Narration being prepared: chapter four of eight, two done in eighteen minutes. */
    val preparing =
        Progress.of(ProgressFact(CountUnit.Chapter, 3, 8, 0, 1, 18 * MINUTE))!!

    val homePreparing =
        Home.build(
            hour = 21,
            currentId = idFor("the-long-road", 0),
            currentName = "The Long Road",
            started = true,
            chapter = chapterNames[2],
            ready = twelve,
            shelf = shelf,
            import = null,
            opening = false,
            progress = preparing,
            step = "Preparing the next part of chapter 4",
        )

    /** The same story with its preparation paused by the listener. */
    val homePaused =
        Home.build(
            hour = 21,
            currentId = idFor("the-long-road", 0),
            currentName = "The Long Road",
            started = true,
            chapter = chapterNames[2],
            ready = twelve,
            shelf = shelf,
            import = null,
            opening = false,
            paused = true,
        )

    val homeMany =
        Home.build(
            hour = 21,
            currentId = idFor("the-long-road", 0),
            currentName = "The Long Road",
            started = true,
            chapter = chapterNames[2],
            ready = twelve,
            shelf = manyBooks,
            import = null,
            opening = false,
            progress = preparing,
            step = "Preparing the next part of chapter 4",
        )

    /** A long PDF arriving: its people are being found, chapter eleven of thirty-six. */
    val arriving =
        Home.build(
            hour = 21,
            currentId = idFor("the-long-road", 0),
            currentName = "The Long Road",
            started = true,
            chapter = chapterNames[2],
            ready = twelve,
            shelf = emptyList(),
            import =
                ImportFact(
                    "attempt",
                    "The Count of Monte Cristo.pdf",
                    "preparing",
                    "Finding chapters and character proposals",
                    "cast.mentions",
                    "application/pdf",
                    0,
                    0,
                    false,
                    ProgressFact(CountUnit.Chapter, 10, 36, 0, 0, 4 * MINUTE),
                ),
            opening = false,
        )

    val readingPreparing =
        Reading.build(
            lines,
            chapterNames.associateBy { it.id },
            names,
            playing.copy(playing = false, wantsToPlay = false, holdsLine = false, queueReady = false),
            ReadyAudio.Preparing,
            SPOKEN,
            preparing,
        )

    val story =
        StorySettings(
            title = "The Long Road",
            french = false,
            legacyWarning = null,
            preparationState = "preparing",
            preparationMessage = "Preparing the next part of chapter 4",
            progress = preparing,
            chapters =
                chapterTitles.mapIndexed { index, title ->
                    ChapterToggle("c${index + 1}", title, included = index != 4)
                },
            chaptersPaged = false,
            chaptersHasMore = false,
            corrections =
                listOf(
                    CorrectionRow(
                        "r1",
                        "speaker",
                        "placed",
                        "“I keep everything,” Tom said.",
                        null,
                        active = true,
                    )
                ),
            correctionsPaged = false,
            correctionsHasMore = false,
            setAside = listOf(SetAside("page_number", "112")),
            longBook = true,
            hasNextPart = true,
            allPeopleShown = false,
        )

    val settings = SettingsModel(storyOpen = true, offload = null)

    val library =
        LibraryModel(
            storage = "1.2 GB",
            showArchived = false,
            books =
                listOf(
                    LibraryBook("a", "The Long Road", archived = false, current = true),
                    LibraryBook("b", "Winter Letters", archived = false, current = false),
                    LibraryBook("c", "The Orchard", archived = false, current = false),
                ),
        )

    /** Books archived before 1.5.33 stay listed under "Show archived books" until restored or deleted. */
    val libraryArchived =
        library.copy(
            books =
                library.books +
                    listOf(
                        LibraryBook("d", "Nine Princes in Amber", archived = true, current = false),
                        LibraryBook("e", "Nine Princes in Amber", archived = true, current = false, deleting = true),
                        LibraryBook("f", "Nine Princes in Amber", archived = true, current = false),
                    )
        )

    /** The pinned packs as a phone without the NPU might see them, words shortened. */
    val packs =
        listOf(
            PackFacts(
                "voice", "English neural voices", PackKind.Voice,
                "Supertonic 3 · English · ten presets.", listOf("en"), 145_300_000,
                "OpenRAIL-M (weights); MIT (export code)", 7, installed = true, selected = true,
                downloadable = true,
                words = PackWords(use = "Neural narration for new English books"),
            ),
            PackFacts(
                "voice-fr", "French neural voices", PackKind.Voice,
                "Piper Siwis and Tom · French · two distinct presets", listOf("fr"), 134_400_000,
                "Siwis: CC-BY-4.0; Tom: AGPLv3", 2, installed = false, selected = true,
                downloadable = true,
                words =
                    PackWords(
                        use = "Neural narration for new French books",
                        missing = "Install this pack before preparing narration.",
                        importHint = "Import each original Siwis or Tom .tar.bz2.",
                    ),
            ),
            PackFacts(
                "cast-ranker", "English speaker ranker", PackKind.Speakers,
                "Ettin 150M fine-tuned on PDNC · English · rules first, then the ranker names the speakers it is sure of",
                listOf("en"), 600_100_000, "MIT (Ettin 150M); trained on PDNC labels, CC BY 4.0", 2,
                installed = true, selected = false, downloadable = true,
                words =
                    PackWords(
                        note = "For new English books: Cast’s rules first, then the ranker names the speakers it is sure of.",
                        use = "Speaker attribution for new English books",
                        off = "Off. New English books use the next pack that is on, or structural character proposals.",
                    ),
            ),
            PackFacts(
                "cast", "Character understanding · Experimental", PackKind.Characters,
                "Qwen3 4B Instruct · English and French · offline speaker proposals", listOf("en", "fr"),
                2_500_000_000, "Apache-2.0", 1, installed = false, selected = false, downloadable = true,
                words = PackWords(use = "Neural character proposals for new imports"),
            ),
            PackFacts(
                "cast-ranker-npu", "English speaker ranker · NPU", PackKind.Speakers,
                "The same ranker on the phone's Qualcomm NPU", listOf("en"), 160_000_000,
                "MIT (Ettin 150M); compiled with Qualcomm QAIRT", 11, installed = false, selected = false,
                downloadable = true, fitsPhone = false,
                words =
                    PackWords(
                        note = "Not available on this phone: its NPU has not been measured with this pack.",
                        use = "Speaker attribution for new English books",
                    ),
            ),
        )

    /** The French voices half fetched. */
    val packsWorking =
        packs.map {
            if (it.id != "voice-fr") it
            else it.copy(setup = PackSetup("downloading", "Downloading Siwis…", 52_000_000, running = true))
        }

    val speaker = SpeakerSheet.build(PICKED, lines, people.take(2))!!

    /** The ten Supertonic voices as a book records them (labels "Supertonic F1" to "M5"). */
    val bookVoices =
        org.json.JSONObject().put(
            "voices",
            org.json.JSONArray(
                (0..9).map {
                    org.json.JSONObject()
                        .put("name", it.toString())
                        .put("language", "en")
                        .put("label", if (it < 5) "Supertonic F${it + 1}" else "Supertonic M${it - 4}")
                        .put("engine", "Supertonic 3")
                }
            ),
        )
}

@Composable
private fun Sample(screen: String) {
    val none: @Composable () -> Unit = {}
    val readingActions = ReadingActions({}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, {})
    val libraryActions = LibraryActions({}, {}, {}, {}, {})
    val modelsActions = ModelsActions({}, {}, { _, _ -> }, { _, _ -> }, { _, _ -> })
    when (screen) {
        "reading", "speaker" -> {
            ReadingScreen(
                SampleState.reading,
                markedLineId = if (screen == "speaker") SampleState.PICKED else SampleState.SPOKEN,
                listState =
                    rememberLazyListState(
                        if (screen == "speaker") SampleState.reading.indexOf(SampleState.PICKED) - 1
                        else 0
                    ),
                canReadOn = false,
                away = false,
                underSheet = screen == "speaker",
                actions = readingActions,
                notice = none,
                chapters = SampleState.contents.rows,
            )
            if (screen == "speaker")
                SpeakerSheet(SampleState.speaker, SpeakerActions({}, {}, {}, {}, {}, {}))
        }
        "preparing" ->
            ReadingScreen(
                SampleState.readingPreparing,
                markedLineId = SampleState.SPOKEN,
                listState = rememberLazyListState(),
                canReadOn = true,
                away = false,
                underSheet = false,
                actions = readingActions,
                notice = none,
                chapters = SampleState.contents.rows,
            )
        "book", "book-paused" ->
            BookScreen(
                if (screen == "book") SampleState.story
                else
                    SampleState.story.copy(
                        preparationState = "paused",
                        preparationMessage = "Paused. The passages already recorded stay ready to hear.",
                        progress = null,
                    ),
                BookActions({}, {}, {}, { _, _ -> }, {}, {}, {}, {}, {}, {}, {}, {}, {}),
                none,
            )
        "settings", "settings-nostory" ->
            SettingsScreen(
                SampleState.settings.copy(storyOpen = screen == "settings"),
                SettingsActions({}, {}, {}, {}, {}, {}),
                none,
            )
        "library" -> LibraryScreen(SampleState.library, libraryActions, none)
        "library-archived", "library-archived-shown" ->
            LibraryScreen(
                SampleState.libraryArchived.copy(showArchived = screen == "library-archived-shown"),
                libraryActions,
                none,
            )
        "library-delete" -> {
            LibraryScreen(SampleState.library, libraryActions, none)
            DeleteBookDialog("Winter Letters", onConfirm = {}, onDismiss = {})
        }
        "benchmark", "benchmark-done", "benchmark-running", "benchmark-nomail" -> {
            val cpu = com.whisperbook.modular.CastRouting.RANKER
            val gpu = com.whisperbook.modular.CastRouting.RANKER_GPU
            val npu = com.whisperbook.modular.CastRouting.RANKER_NPU
            val done = com.whisperbook.modular.PackState.Done
            val plan =
                listOf(
                    com.whisperbook.modular.PackResult(cpu, done),
                    com.whisperbook.modular.PackResult(gpu, done),
                    com.whisperbook.modular.PackResult(npu, com.whisperbook.modular.PackState.NotOnThisPhone),
                )
            val last =
                com.whisperbook.modular.BenchmarkResult(
                    listOf(
                        com.whisperbook.modular.PackResult(cpu, done, seconds = 41.2),
                        com.whisperbook.modular.PackResult(gpu, done, seconds = 18.7, agreement = 0.99),
                        plan[2],
                    ),
                    "1.7.3",
                    0,
                )
            val ran = screen != "benchmark"
            BenchmarkScreen(
                BenchmarkModel(
                    phone = "SM8650 (QTI) · Android 15",
                    running = if (screen == "benchmark-running") gpu else null,
                    message = null,
                    rows = BenchmarkRows.build(plan, if (ran) last else null),
                    best = if (screen == "benchmark-done") gpu else null,
                    request = com.whisperbook.modular.RequestKind.Npu,
                    noMailApp = screen == "benchmark-nomail",
                    noAddress = screen == "benchmark-nomail",
                ),
                BenchmarkActions({}, {}, {}, {}, {}, {}),
                none,
            )
        }
        "benchmark-estimate", "benchmark-estimate-gpu-loses", "benchmark-mixed", "benchmark-estimating" -> {
            val cpu = com.whisperbook.modular.CastRouting.RANKER
            val gpu = com.whisperbook.modular.CastRouting.RANKER_GPU
            val npu = com.whisperbook.modular.CastRouting.RANKER_NPU

            fun e(m: String, v: Double, lo: Double, hi: Double) = com.whisperbook.modular.Estimate(m, v, lo, hi, source = com.whisperbook.modular.Source.Estimated)
            fun r(m: String, v: Double, lo: Double, hi: Double) =
                com.whisperbook.modular.Estimate(m, low = lo, high = hi, rtf = v, source = com.whisperbook.modular.Source.Estimated)
            val loses = screen == "benchmark-estimate-gpu-loses"
            val rows =
                listOf(
                    if (loses) e(cpu, 25.0, 20.0, 31.0) else e(cpu, 41.0, 33.0, 52.0),
                    if (loses) e(gpu, 140.0, 100.0, 190.0) else e(gpu, 18.0, 14.0, 23.0),
                    com.whisperbook.modular.Estimate(npu, source = com.whisperbook.modular.Source.NoModel),
                    if (loses) r("voice", 1.3, 1.0, 1.7) else r("voice", 0.35, 0.28, 0.45),
                    if (loses) r("voice-fr", 0.8, 0.6, 1.0) else r("voice-fr", 0.4, 0.3, 0.5),
                    com.whisperbook.modular.Estimates.systemVoice(0.6, 41.9),
                )
            val estimate = com.whisperbook.modular.EstimateResult(rows, "1.8.3", 1, 1, 0, mapOf("cpu" to 37.1))
            val done = com.whisperbook.modular.PackState.Done
            val notInstalled = com.whisperbook.modular.PackState.NotInstalled
            val plan =
                listOf(
                    com.whisperbook.modular.PackResult(cpu, done),
                    com.whisperbook.modular.PackResult(gpu, notInstalled),
                    com.whisperbook.modular.PackResult(npu, notInstalled),
                )
            val last =
                if (screen == "benchmark-mixed")
                    com.whisperbook.modular.BenchmarkResult(
                        listOf(com.whisperbook.modular.PackResult(cpu, done, seconds = 38.6)),
                        "1.8.3",
                        0,
                    )
                else null
            val downloads = mapOf(cpu to 605_300_000L, gpu to 325_300_000L, npu to 589_100_000L, "voice" to 145_300_000L, "voice-fr" to 134_400_000L)
            BenchmarkScreen(
                BenchmarkModel(
                    phone = if (loses) "SDM845 (QTI) · Android 11" else "SM8650 (QTI) · Android 15",
                    running = null,
                    message = null,
                    rows = BenchmarkRows.build(plan, last, estimate),
                    best = null,
                    request = com.whisperbook.modular.RequestKind.Npu,
                    noMailApp = false,
                    noAddress = false,
                    estimating = if (screen == "benchmark-estimating") com.whisperbook.modular.QuickEstimate.Step.Probes else null,
                    voices = VoiceRows.build(estimate),
                    suggestions =
                        BenchmarkSuggestions.build(estimate, last, { it == cpu || it == "voice" }, { true }, downloads),
                    sizes = downloads.mapValues { Packs.size(it.value) },
                ),
                BenchmarkActions({}, {}, {}, {}, {}, {}),
                none,
            )
        }
        "models" -> ModelsScreen(Packs.build(SampleState.packs), modelsActions, none)
        "model-pack", "model-pack-working" -> {
            val model = Packs.build(if (screen == "model-pack") SampleState.packs else SampleState.packsWorking)
            ModelPackScreen(model.row("voice-fr")!!, model.busy, modelsActions, none)
        }
        "home-many" -> HomeScreen(SampleState.homeMany, HomeActions({}, {}, {}, {}, {}, {}, {}), none)
        "home-long-title" ->
            HomeScreen(
                SampleState.home.copy(
                    current =
                        SampleState.home.current!!.copy(
                            title = "Chronicles of Amber, The - Roger Zelazny"
                        )
                ),
                HomeActions({}, {}, {}, {}, {}, {}, {}),
                none,
            )
        "voices" -> {
            ReadingScreen(
                SampleState.reading,
                markedLineId = SampleState.SPOKEN,
                listState = rememberLazyListState(),
                canReadOn = false,
                away = false,
                underSheet = true,
                actions = readingActions,
                notice = none,
            )
            VoiceSheet(
                "The storyteller",
                StateReader.voiceChoices(SampleState.bookVoices, "0"),
                VoiceActions({}, {}, {}),
            )
        }
        "home-preparing" ->
            HomeScreen(SampleState.homePreparing, HomeActions({}, {}, {}, {}, {}, {}, {}), none)
        "home-paused" ->
            HomeScreen(SampleState.homePaused, HomeActions({}, {}, {}, {}, {}, {}, {}), none)
        "arriving" -> HomeScreen(SampleState.arriving, HomeActions({}, {}, {}, {}, {}, {}, {}), none)
        "contents" ->
            ContentsScreen(
                SampleState.contents,
                hasEarlier = false,
                hasMore = false,
                actions = ContentsActions({}, {}, {}, {}, {}, {}),
                notice = none,
            )
        "people", "people-same", "people-confirmed" ->
            CastScreen(
                when (screen) {
                    "people-same" -> SampleState.castAsking
                    "people-confirmed" -> SampleState.castConfirmed
                    else -> SampleState.cast
                },
                hasEarlier = false,
                hasMore = false,
                actions = CastActions({}, {}, {}, {}, {}, {}, {}),
                notice = none,
            )
        else -> HomeScreen(SampleState.home, HomeActions({}, {}, {}, {}, {}, {}, {}), none)
    }
}
