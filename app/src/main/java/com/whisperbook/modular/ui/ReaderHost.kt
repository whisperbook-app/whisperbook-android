package com.whisperbook.modular.ui

import android.widget.Toast
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.media3.common.Player
import com.whisperbook.modular.Benchmark
import com.whisperbook.modular.BenchmarkResult
import com.whisperbook.modular.BenchmarkRunner
import com.whisperbook.modular.BenchmarkSession
import com.whisperbook.modular.Calibration
import com.whisperbook.modular.EstimateResult
import com.whisperbook.modular.EstimateSession
import com.whisperbook.modular.Estimates
import com.whisperbook.modular.BuildConfig
import com.whisperbook.modular.ChapterPipeline
import com.whisperbook.modular.CompanionClient
import com.whisperbook.modular.CompanionPanel
import com.whisperbook.modular.DeviceFacts
import com.whisperbook.modular.GenerationPause
import com.whisperbook.modular.ListeningSession
import com.whisperbook.modular.SleepTimer
import com.whisperbook.modular.MainActivity
import com.whisperbook.modular.ModelPacks
import com.whisperbook.modular.ModelPackFacts
import com.whisperbook.modular.NpuRequest
import com.whisperbook.modular.PackResult
import com.whisperbook.modular.PipelineGovernor
import com.whisperbook.modular.CastRouting
import com.whisperbook.modular.QuickEstimate
import com.whisperbook.modular.R
import com.whisperbook.modular.ReaderLibrary
import com.whisperbook.modular.ReaderToolsViewModel
import com.whisperbook.modular.SamePerson
import com.whisperbook.modular.RemoteImport
import com.whisperbook.modular.SessionPlanner
import com.whisperbook.modular.Stage
import com.whisperbook.modular.StageRoute
import com.whisperbook.modular.UiReaderPolling
import com.whisperbook.modular.VoiceLicence
import com.whisperbook.modular.VoiceLicenceAcceptances
import com.whisperbook.modular.VoiceRouting
import com.whisperbook.modular.WindowReader
import java.io.File
import java.util.Calendar
import java.util.UUID
import android.os.SystemClock
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Where the listener was, so that "Undo" can take them back. */
private class Place(val lineId: String, val positionMs: Long, val playing: Boolean)

/** What the plumbing says about a book on the shelf that is not the open one. */
private fun MainActivity.shelfFact(summary: JSONObject): ShelfFact {
    val id = summary.getString("id")
    val name = summary.optString("name")
    val title = summary.optString("title")
    return runCatching {
            val head = composition.windowHeadOrNull(id) ?: return ShelfFact(id, name, null, null, title)
            val saved = head.optJSONObject("playback")?.optString("logical_utterance_id").orEmpty()
            val started = saved.isNotEmpty() && saved != "null"
            val chapter =
                head.optJSONObject("playback_locator")?.optString("chapter_id")?.takeIf {
                    it.isNotEmpty() && it != "null"
                }
            val index =
                if (!started || chapter == null) null
                else
                    ReaderLibrary.objects(composition.windowPage(head, "chapters").optJSONArray("items"))
                        .indexOfFirst { it.optString("chapter_id") == chapter }
                        .takeIf { it >= 0 }
            ShelfFact(id, name, started, index, title, head.optBoolean("playback_ended"))
        }
        .getOrElse { ShelfFact(id, name, null, null, title) }
}

/**
 * Joins the plumbing to the screens. It keeps the reader's polling exactly as the earlier interface
 * had it, builds each screen's model from that state with the pure builders, and sends each thing
 * the listener does to the existing path in [MainActivity].
 */
@Composable
internal fun MainActivity.ReaderHost() {
    val nav = rememberNav()
    val readerList = rememberLazyListState()
    val toolsVm: ReaderToolsViewModel = viewModel()
    val plugins by appGraph.plugins.collectAsState()
    val skipSilence by appGraph.skipSilence.collectAsState()
    val onboardingDone by appGraph.onboardingDone.collectAsState()
    val bookmarks by toolsVm.bookmarks.collectAsState()
    val searchResults by toolsVm.searchResults.collectAsState()
    val exportState by toolsVm.exportState.collectAsState()
    val previewingVoiceId by toolsVm.previewingVoiceId.collectAsState()
    var bookmarksSheet by remember { mutableStateOf(false) }
    var searchSheet by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var status by remember { mutableStateOf(JSONObject()) }
    var documentImport by remember { mutableStateOf(JSONObject()) }
    var playlist by remember { mutableStateOf(JSONArray()) }
    var playing by remember { mutableStateOf(false) }
    var wantsToPlay by remember { mutableStateOf(false) }
    var ended by remember { mutableStateOf(false) }
    var queued by remember { mutableIntStateOf(0) }
    var positionMs by remember { mutableLongStateOf(0) }
    var sleepMinutes by remember { mutableStateOf(SleepTimer.minutesLeft()) }
    var sleepMs by remember { mutableStateOf(SleepTimer.remainingMs()) }
    var sleepSheet by remember { mutableStateOf(false) }
    var pace by remember { mutableFloatStateOf(1f) }
    var currentId by remember { mutableStateOf("") }
    var snapshot by remember { mutableStateOf(JSONObject()) }
    var savedBooks by remember { mutableStateOf(emptyList<JSONObject>()) }
    var shelf by remember { mutableStateOf(emptyList<ShelfFact>()) }
    var showArchived by remember { mutableStateOf(false) }
    var storageBytes by remember { mutableLongStateOf(0) }
    var libraryChanges by remember { mutableIntStateOf(0) }
    val bookId = book?.optString("id")
    var windowCursor by remember(bookId) { mutableStateOf<JSONObject?>(null) }
    // The listener asked for the plain text of a long book; otherwise the narration is shown, and
    // the plain text only while no narration exists yet.
    var textChosen by remember(bookId) { mutableStateOf(false) }
    var textWhileUnplanned by remember(bookId) { mutableStateOf(false) }
    var textFailed by remember(bookId) { mutableStateOf(false) }
    var chapterCursor by remember(bookId) { mutableStateOf<JSONObject?>(null) }
    var auxiliaryCursor by remember(bookId) { mutableStateOf<JSONObject?>(null) }
    var showAllCharacters by remember(bookId) { mutableStateOf(false) }
    // "Same person as ...?": what the ranker suggested and which characters are bound, read while
    // the people are shown, and a count that re-reads them after an answer.
    var samePersonFacts by remember(bookId) { mutableStateOf<SamePerson.Facts?>(null) }
    var samePersonAnswers by remember(bookId) { mutableIntStateOf(0) }
    // Descriptions answered and applied but not yet re-read: their question or line is hidden
    // until the facts reload, so a second tap cannot race the first.
    var samePersonPending by remember(bookId) { mutableStateOf(emptySet<String>()) }
    // Names of the people, kept per cast revision so the reading page can say who is speaking
    // without re-reading the cast on every tick of a long book.
    var names by remember(bookId) { mutableStateOf(emptyMap<String, String>()) }
    var namesCast by remember(bookId) { mutableStateOf<Long?>(null) }

    var pickedLineId by remember(bookId) { mutableStateOf<String?>(null) }
    var toolsLineId by remember(bookId) { mutableStateOf<String?>(null) }
    var lineVoiceFor by remember(bookId) { mutableStateOf<String?>(null) }
    var editLine by remember(bookId) { mutableStateOf<JSONObject?>(null) }
    var editedText by remember { mutableStateOf("") }
    var voiceFor by remember(bookId) { mutableStateOf<String?>(null) }
    var addStory by remember { mutableStateOf(false) }
    var linkDialog by remember { mutableStateOf(false) }
    var address by remember { mutableStateOf("") }
    // The model pages: the packs' facts, re-read while a model page is shown, and the pack opened.
    val modelPacks = remember { ModelPacks(this) }
    var packFacts by remember { mutableStateOf(emptyList<PackFacts>()) }
    var packsChanged by remember { mutableIntStateOf(0) }
    // The benchmark page: what runs on this phone, the last result, and the pack new books use now.
    var benchmarkPlan by remember { mutableStateOf<List<PackResult>>(emptyList()) }
    var benchmarkLast by remember { mutableStateOf<BenchmarkResult?>(null) }
    var benchmarkBest by remember { mutableStateOf<String?>(null) }
    var benchmarkNote by remember { mutableStateOf<String?>(null) }
    var benchmarkNoMail by remember { mutableStateOf(false) }
    // The quick estimate: the last one, what it suggests, and whether its calibration is current.
    var benchmarkEstimate by remember { mutableStateOf<EstimateResult?>(null) }
    var benchmarkSuggestions by remember { mutableStateOf<List<Suggest>>(emptyList()) }
    var benchmarkStale by remember { mutableStateOf(false) }
    var benchmarkSizes by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    val benchmark = remember { BenchmarkRunner(composition, modelPacks) }
    val benchmarkPhone = remember {
        listOfNotNull(
                CastRouting.deviceSoc()?.let { soc ->
                    CastRouting.deviceSocManufacturer()?.let { "$soc ($it)" } ?: soc
                } ?: "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}",
                "Android ${android.os.Build.VERSION.RELEASE}",
            )
            .joinToString(" · ")
    }
    LaunchedEffect(nav.current == Screen.Benchmark, packsChanged, BenchmarkSession.changes, EstimateSession.changes) {
        if (nav.current == Screen.Benchmark)
            withContext(Dispatchers.IO) {
                val plan = benchmark.plan()
                val last = benchmark.last()
                val inUse =
                    CastRouting.module(
                        "en",
                        modelPacks::selected,
                        modelPacks::installed,
                        CastRouting.npuDevice(CastRouting.deviceSoc()),
                        CastRouting.gpuDevice(CastRouting.deviceSocManufacturer()),
                    )
                benchmarkPlan = plan
                benchmarkLast = last
                benchmarkBest = last?.let { Benchmark.recommend(it.results) }?.takeIf { it != inUse }
                val estimate = QuickEstimate(composition).last()
                val downloads =
                    (Benchmark.ORDER + listOf("voice")).associateWith { modelPacks.total(it) }
                benchmarkEstimate = estimate
                benchmarkSizes = downloads.mapValues { Packs.size(it.value) }
                benchmarkSuggestions =
                    BenchmarkSuggestions.build(estimate, last, modelPacks::installed, modelPacks::selected, downloads)
                benchmarkStale =
                    estimate != null && runCatching { Estimates.stale(estimate, Calibration.load(this@ReaderHost)) }
                        .getOrDefault(false)
            }
    }
    var openPack by rememberSaveable { mutableStateOf<String?>(null) }
    var modelsTarget by rememberSaveable { mutableStateOf(ModelsTarget.Phone) }
    var companionPacksRefresh by remember { mutableIntStateOf(0) }
    var companionPacksState by remember { mutableStateOf(CompanionPacksState()) }
    var companionPanel by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val companionClient = remember { CompanionClient(this) }
    LaunchedEffect(pendingPairUri) {
        if (pendingPairUri != null) companionPanel = true
    }
    LaunchedEffect(nav.current, modelsTarget, companionPacksRefresh, companionPanel) {
        if (nav.current == Screen.Models) {
            appGraph.refreshPlugins()
            val paired = withContext(Dispatchers.IO) { companionClient.connectionSummary() != null }
            if (!paired) {
                companionPacksState = CompanionPacksState(paired = false)
            } else if (modelsTarget == ModelsTarget.Companion) {
                companionPacksState =
                    companionPacksState.copy(paired = true, loading = true, error = null)
                companionPacksState =
                    withContext(Dispatchers.IO) {
                        runCatching { CompanionPackCatalog.parse(companionClient.listPacks()) }
                            .fold(
                                onSuccess = { catalog ->
                                    companionPacksState.copy(
                                        paired = true,
                                        loading = false,
                                        catalog = catalog,
                                        error = null,
                                    )
                                },
                                onFailure = { err ->
                                    companionPacksState.copy(
                                        paired = true,
                                        loading = false,
                                        error = err.message ?: "Could not load Companion model library.",
                                    )
                                },
                            )
                    }
            } else {
                companionPacksState = companionPacksState.copy(paired = true)
            }
        }
    }
    // The chosen server's name, read once per choice and off the main thread (it opens the pairing).
    val chosenServer by
        produceState<String?>(null, nextImportRoute) {
            value = nextImportRoute?.let { withContext(Dispatchers.IO) { composition.serverNameForRoute() } }
        }
    var deleteCandidate by remember { mutableStateOf<LibraryBook?>(null) }
    var deletingId by remember { mutableStateOf<String?>(null) }
    var revealCharacters by remember { mutableStateOf(false) }
    /** The server a routed story is being moved off, while the restart question is open. */
    var restartHere by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<Notice?>(null) }
    var closedProblemAt by remember { mutableLongStateOf(-1) }
    // A long book's next set of chapters, offered once its chosen chapters are prepared.
    var sessionOffer by remember(bookId) { mutableStateOf<ListeningSession.Offer?>(null) }
    val sessionPolicy = remember(bookId) { SessionPlanner.policy(composition) }
    var dismissedPrompts by remember { mutableStateOf(dismissedSessionPrompts()) }

    val windowCollection = if (textChosen || textWhileUnplanned) "reading_blocks" else "utterances"
    val wantsPeople =
        nav.current == Screen.People ||
            pickedLineId != null ||
            toolsLineId != null ||
            voiceFor != null
    val wantsNames =
        nav.current == Screen.Reading &&
            WindowReader.isWindowView(snapshot) &&
            namesCast != snapshot.optLong("cast_revision") &&
            (snapshot.optJSONObject("window_head")?.optJSONObject("counts")?.optLong("characters")
                ?: 0) > 0
    val auxiliaryCollection =
        when {
            wantsPeople || wantsNames -> "characters"
            nav.current == Screen.Book -> "corrections"
            else -> null
        }
    LaunchedEffect(auxiliaryCollection) { auxiliaryCursor = null }
    LaunchedEffect(
        bookId,
        wantsPeople,
        snapshot.optLong("cast_revision"),
        samePersonAnswers,
    ) {
        if (!wantsPeople || bookId == null) return@LaunchedEffect
        withContext(Dispatchers.IO) {
            runCatching {
                    val bindings = composition.candidateBindings(bookId, snapshot)
                    if (bindings == null) {
                        Log.w("WhisperbookSamePerson", "bindings not read: the library moved; keeping the last facts")
                        return@runCatching
                    }
                    val seen = snapshot.optJSONObject("characters")?.keys()?.asSequence()?.toList().orEmpty()
                    samePersonFacts =
                        SamePerson.facts(composition.savedBook(bookId), composition::artifact, bindings, seen)
                    samePersonPending = emptySet()
                }
                .onFailure {
                    if (it is CancellationException) throw it
                    Log.w("WhisperbookSamePerson", "reading the same-person facts failed; keeping the last facts", it)
                }
        }
    }
    // Who the listener has met: the named one must be among them (or everyone was asked for).
    val metCharacters =
        remember(snapshot.opt("characters"), snapshot.opt("utterances"), snapshot.opt("playback"), showAllCharacters) {
            ReaderLibrary.visibleCharacters(snapshot, showAllCharacters).map { it.first }.toSet()
        }
    val samePersonAsks =
        remember(samePersonFacts, samePersonAnswers, samePersonPending, metCharacters) {
            val facts = samePersonFacts
            val sha = book?.optJSONObject("candidates")?.optString("sha256")
            if (facts == null || bookId == null || sha.isNullOrEmpty()) emptyMap()
            else
                SamePerson.asks(facts.suggestions, facts.bindings, facts.labels, { it in metCharacters }) {
                    it !in samePersonPending && !samePersonDeclines.declined(bookId, sha, it)
                }
        }
    val samePersonAlso =
        remember(samePersonFacts, samePersonAnswers, samePersonPending) {
            val facts = samePersonFacts
            val sha = book?.optJSONObject("candidates")?.optString("sha256")
            if (facts == null || bookId == null || sha.isNullOrEmpty()) emptyMap()
            else
                SamePerson.alsoSpeaksAs(
                        samePersonConfirmed.confirmed(bookId, sha).keys - samePersonPending,
                        facts.bindings,
                        facts.labels,
                    )
        }
    val orphanCharacters = samePersonFacts?.orphans.orEmpty()
    // The polling loop below outlives recompositions: it reads these two through their latest value.
    val latestCollection by rememberUpdatedState(windowCollection)
    val latestAuxiliary by rememberUpdatedState(auxiliaryCollection)
    var jumpToTop by remember { mutableStateOf(false) }

    // A benchmark the app did not live to finish puts the library back first (BenchmarkRunner).
    LaunchedEffect(Unit) {
        val recovered =
            withContext(Dispatchers.IO) {
                runCatching { BenchmarkRunner(composition, modelPacks).recover() }.getOrDefault(false)
                    .also {
                        // A quick estimate cut short left only its own files: nothing to put back.
                        runCatching { QuickEstimate.recover(composition.context) }
                    }
            }
        if (recovered) {
            // The open story the activity read at its start may have been the sample.
            book = withContext(Dispatchers.IO) { composition.current() }
            libraryChanges++
        }
    }
    // A run ended: the listener's story is open again (or none), and the library is read anew.
    LaunchedEffect(BenchmarkSession.changes) {
        if (BenchmarkSession.changes > 0) {
            book = withContext(Dispatchers.IO) { composition.current() }
            libraryChanges++
        }
    }
    // While a run goes, the app stays on its page: an import, an opened book, playback or a pack
    // switch would act on the sample or be undone by the restore.
    LaunchedEffect(BenchmarkSession.module, nav.current) {
        if (BenchmarkSession.module != null && nav.current != Screen.Benchmark) nav.open(Screen.Benchmark)
    }
    LaunchedEffect(nav.current, bookId, libraryChanges) {
        if (nav.current == Screen.Home || nav.current == Screen.Library)
            withContext(Dispatchers.IO) {
                // Archived books too: the library offers them only when there is one.
                val books = composition.bookSummaries(includeArchived = true)
                savedBooks = books
                storageBytes = composition.storageBytes()
                shelf =
                    books
                        .filter { !it.optBoolean("archived") && it.optString("id") != bookId }
                        .map { shelfFact(it) }
            }
    }
    // A sweep put off while a worker ran is done when the library is looked at again.
    LaunchedEffect(nav.current == Screen.Library) {
        if (nav.current == Screen.Library && deletingId == null) {
            val swept = withContext(Dispatchers.IO) { runCatching { composition.sweepIfPending() }.getOrNull() }
            if (swept != null && !swept.deferred && swept.deleted > 0) libraryChanges++
        }
    }

    // The packs' facts: read once when Settings opens, and every 0.7 s on the model pages, as the
    // earlier Offline models sheet re-read them while it was up.
    val onModelPages = nav.current == Screen.Models || nav.current == Screen.ModelPack
    LaunchedEffect(onModelPages, nav.current == Screen.Settings, packsChanged) {
        if (!onModelPages && nav.current != Screen.Settings) return@LaunchedEffect
        val npu = CastRouting.npuDevice(CastRouting.deviceSoc())
        val gpu = CastRouting.gpuDevice(CastRouting.deviceSocManufacturer())
        while (true) {
            withContext(Dispatchers.IO) {
                runCatching { ModelPackFacts.read(this@ReaderHost, modelPacks, npu, gpu) }
                    .onSuccess { packFacts = it }
            }
            if (!onModelPages) break
            delay(700)
        }
    }

    // The reader's polling, as the earlier interface had it.
    LaunchedEffect(bookId) {
        var metadataStamp = composition.bookFile.lastModified()
        val readerPolling = UiReaderPolling(composition)
        while (true) {
            withContext(Dispatchers.IO) {
                documentImport = composition.latestDocumentImport() ?: JSONObject()
                status =
                    runCatching { JSONObject(File(composition.home, "preparation.json").readText()) }
                        .getOrDefault(JSONObject())
                // The listener's pause is what the story's preparation says, from the moment it is asked.
                book?.optString("id")?.takeIf { GenerationPause.paused(composition.home, it) }?.let {
                    status = GenerationPause.status(it, status, System.currentTimeMillis())
                }
                sessionOffer = book?.optString("id")?.let { SessionPlanner.readOffer(composition, it) }
                if (
                    status.optString("state") in setOf("preparing", "waiting") &&
                        System.currentTimeMillis() - status.optLong("updated_at") > 4000
                ) {
                    val running =
                        ChapterPipeline.running(
                            this@ReaderHost,
                            status.optString("worker", "preparation"),
                        )
                    if (!running)
                        status =
                            JSONObject(status.toString())
                                .put("state", "error")
                                .put(
                                    "message",
                                    "Preparation was interrupted. Your ready passages are saved; try again to continue.",
                                )
                }
                val collection = latestCollection
                val observed =
                    runCatching {
                            book?.getString("id")?.let {
                                readerPolling.read(
                                    it,
                                    snapshot,
                                    windowCursor = windowCursor,
                                    windowCollection = collection,
                                    chapterCursor = chapterCursor,
                                    auxiliaryCursor = auxiliaryCursor,
                                    auxiliaryCollection = latestAuxiliary,
                                    preparation = status,
                                    sounding = playing,
                                    readingRef = book?.optJSONObject("reading_ref"),
                                )
                            } ?: JSONObject()
                        }
                        .onFailure {
                            if (it !is WindowReader.RevisionChanged) {
                                message = it.message ?: "This part could not be opened. Try again."
                                if (collection == "reading_blocks") {
                                    textChosen = false
                                    textFailed = true
                                    textWhileUnplanned = false
                                    windowCursor = null
                                }
                            }
                        }
                        .getOrElse { failure ->
                            if (
                                failure is WindowReader.RevisionChanged &&
                                    WindowReader.isWindowView(snapshot) &&
                                    snapshot.getJSONObject("window_head").getString("book_id") ==
                                        book?.optString("id")
                            )
                                JSONObject()
                                    .apply { snapshot.keys().forEach { put(it, snapshot.get(it)) } }
                                    .put("window_refreshing", true)
                            else JSONObject()
                        }
                playlist = loadPlaylist(observed = observed)
                val changed = observed !== snapshot
                snapshot = observed
                if (observed.optBoolean("window_characters_reset")) auxiliaryCursor = null
                if (!changed) {
                    // The same view as before: nothing to read from it again.
                } else if (WindowReader.isWindowView(observed)) {
                    // Before any narration is planned, the plain text is what there is to read.
                    textWhileUnplanned =
                        !textFailed && (observed.optJSONArray("utterances")?.length() ?: 0) == 0
                    if (observed.has("window_characters_next_cursor")) {
                        names = names + StateReader.names(observed)
                        namesCast = observed.optLong("cast_revision")
                    }
                } else {
                    textWhileUnplanned = false
                    names = StateReader.names(observed)
                }
                val updatedStamp = composition.bookFile.lastModified()
                if (updatedStamp != metadataStamp) {
                    metadataStamp = updatedStamp
                    composition
                        .current()
                        ?.takeIf { it.optString("id") == book?.optString("id") }
                        ?.let { book = it }
                }
            }
            val player = controller
            playing = player?.isPlaying == true
            currentId = player?.currentMediaItem?.mediaId.orEmpty()
            wantsToPlay = player?.playWhenReady == true
            ended = player?.playbackState == Player.STATE_ENDED
            queued = player?.mediaItemCount ?: 0
            positionMs = player?.currentPosition ?: 0
            sleepMinutes = SleepTimer.minutesLeft()
            sleepMs = SleepTimer.remainingMs()
            pace = player?.playbackParameters?.speed ?: 1f
            delay(500)
        }
    }

    val currentBook = book
    SideEffectNav(nav, currentBook != null)
    LaunchedEffect(storyOpened) { if (storyOpened > 0) nav.open(Screen.Reading) }
    LaunchedEffect(pausedNote) {
        pausedNote?.let {
            notice = Notice(it)
            pausedNote = null
        }
    }

    val windowed = WindowReader.isWindowView(snapshot)
    val refreshing = snapshot.optBoolean("window_refreshing")
    // A preparation waiting for its server is still under way: more audio comes when it answers.
    val preparing = status.optString("state") in setOf("preparing", "waiting")
    val acceptedUtterances = snapshot.optJSONArray("utterances") ?: JSONArray()
    val hasCurrentPlayback =
        (0 until acceptedUtterances.length()).any {
            acceptedUtterances.getJSONObject(it).getString("logical_utterance_id") == currentId
        } && queued > 0
    val passages =
        remember(
            currentBook?.optJSONObject("reading_ref")?.optString("sha256"),
            currentBook?.optString("id"),
            snapshot.optLong("revision"),
            snapshot.optString("window_collection"),
            snapshot.optLong("window_offset"),
            snapshot.optLong("window_text_offset"),
        ) {
            if (currentBook == null) JSONArray()
            else ReaderLibrary.readingPassages(currentBook, snapshot)
        }
    val lines =
        remember(passages) {
            if (currentBook == null) emptyList() else StateReader.lines(passages, currentBook, snapshot)
        }
    val chapters =
        remember(passages, snapshot.opt("window_chapters"), snapshot.opt("chapter_selection")) {
            if (currentBook == null) emptyList()
            else StateReader.chapters(currentBook, snapshot, chapterCursor)
        }
    val chapterNames = remember(chapters, passages) { StateReader.chapterNames(chapters, snapshot) }
    val items = remember(lines, chapterNames) { Reading.items(lines, chapterNames) }
    val lineId = if (hasCurrentPlayback) currentId else StateReader.savedLineId(snapshot)
    val line = remember(lines, lineId) { Reading.line(lines, lineId) }
    val ready =
        ReadyAudio.of(
            StateReader.takes(playlist),
            currentId.takeIf { hasCurrentPlayback },
            positionMs,
            preparing,
            StateReader.moreReadyBeyond(snapshot, playlist),
        )
    // Re-read on every poll: the status changes, and the time left with it.
    val preparationProgress =
        StateReader.preparation(status, currentBook?.optString("id"), System.currentTimeMillis())
    val currentChapterId =
        remember(lines, lineId, snapshot.optLong("revision")) {
            StateReader.currentChapterId(snapshot, lines, lineId)
        }
    val sessionPrompt =
        bookId?.let { id ->
            ListeningSession.visible(
                id,
                sessionOffer,
                ListeningSession.boundary(
                    sessionOffer,
                    ready = status.optString("state") == "ready" && status.optString("book_id") == id,
                    preparing = preparing,
                    currentChapterId = currentChapterId,
                    minutesAhead = StateReader.minutesAhead(ready),
                    policy = sessionPolicy,
                ),
                dismissedPrompts,
            )
        }
    // Read from the plumbing's own state, so a finished story still says so after the app restarts.
    val finished =
        remember(currentBook?.optString("id"), snapshot.optLong("revision")) {
            currentBook != null &&
                storyFinished(
                    StateReader.publishedEnd(snapshot),
                    StateReader.savedLineId(snapshot),
                    StateReader.hearing(currentBook, snapshot),
                )
        }
    // Where the listener is in the chapter, and the lines either side to skip to.
    val lineLengths = remember(snapshot) { ChapterTime.lines(snapshot) }
    val heardMs =
        if (hasCurrentPlayback) ChapterTime.heardMs(lineLengths, currentId, positionMs) else null
    val previousLine = LineSkip.previous(lines, lineId)
    val nextLine = LineSkip.next(lines, lineId)
    val reading =
        ReadingModel(
            items = items,
            spokenLineId = line?.id,
            player =
                Reading.player(
                    PlaybackFacts(
                        playing = playing,
                        wantsToPlay = wantsToPlay,
                        holdsLine = hasCurrentPlayback,
                        ended = ended,
                        queueReady = playlist.length() > 0,
                        preparing = preparing,
                        refreshing = refreshing,
                        pace = pace,
                        finished = finished,
                    ),
                    ready,
                    line,
                    names,
                    preparationProgress,
                    heardMs = heardMs,
                    canBack = previousLine != null || (hasCurrentPlayback && LineSkip.restartsLine(positionMs)),
                    canForward = nextLine != null,
                    sleepMinutes = sleepMinutes,
                    sleepMs = sleepMs,
                ),
        )
    val away =
        windowed && (textChosen || StateReader.cursorOffset(windowCursor, snapshot, "utterances") > 0 ||
            (windowCollection == "reading_blocks" &&
                StateReader.cursorOffset(windowCursor, snapshot, "reading_blocks") > 0))
    val nextPart =
        snapshot.optJSONObject(
            if (snapshot.optString("window_collection") == "reading_blocks") "window_text_next_cursor"
            else "window_next_cursor"
        )

    // On opening the page, start at the listener's place; a picked line is brought to the top, above
    // the sheet. While the story plays, the scroll below follows the voice.
    var settledFor by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(nav.current, reading.spokenLineId, items.size, pickedLineId) {
        if (nav.current != Screen.Reading) return@LaunchedEffect
        val target = pickedLineId ?: reading.spokenLineId
        val at = reading.indexOf(target)
        if (at < 0) return@LaunchedEffect
        val first = settledFor != bookId
        if (pickedLineId != null || first) {
            val index = at + if (away) 1 else 0
            if (first) {
                readerList.scrollToItem(index)
                // What came before shows above the place, which sits on the reading line.
                if (pickedLineId == null)
                    readerList.scrollBy(-readerList.layoutInfo.viewportSize.height * Follow.ANCHOR)
            } else readerList.animateScrollToItem(index)
            settledFor = bookId
        }
    }

    // While the story plays, the page scrolls slowly with the voice (the owner, 2026-11-23), instead
    // of jumping each sentence to the top. It stops while the listener scrolls by hand, and picks up
    // again a little after. With animations turned off, it moves once per sentence.
    val spot = remember { SpokenSpot() }
    val density = LocalDensity.current
    val spokenNow by rememberUpdatedState(reading.spokenLineId)
    val spokenIndex by rememberUpdatedState(
        reading.indexOf(reading.spokenLineId).let { if (it < 0) it else it + if (away) 1 else 0 }
    )
    val following = nav.current == Screen.Reading && playing && pickedLineId == null
    LaunchedEffect(following) {
        if (!following) return@LaunchedEffect
        val still =
            android.provider.Settings.Global.getFloat(
                contentResolver,
                android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) == 0f
        val gap = with(density) { Measure.GapParagraph.toPx() }
        var touching = false
        var heldUntil = 0L
        launch {
            readerList.interactionSource.interactions.collect {
                when (it) {
                    is DragInteraction.Start -> touching = true
                    is DragInteraction.Stop, is DragInteraction.Cancel -> {
                        touching = false
                        heldUntil = SystemClock.uptimeMillis() + Follow.HOLD_MS
                    }
                }
            }
        }
        fun held() = touching || SystemClock.uptimeMillis() < heldUntil
        while (true) {
            val index = spokenIndex
            if (held() || index < 0) {
                delay(250)
                continue
            }
            val shown = readerList.layoutInfo.visibleItemsInfo.any { it.index == index }
            if (!shown) {
                // The voice is out of sight (a chapter was started, a part opened): go there first.
                try {
                    readerList.animateScrollToItem(index)
                } catch (e: CancellationException) {
                    ensureActive()
                }
                withFrameNanos {}
                continue
            }
            if (spot.lineId != spokenNow) {
                // Its paragraph has not been laid out with the mark yet.
                delay(100)
                continue
            }
            try {
                readerList.scroll {
                    var last = withFrameNanos { it }
                    while (!held()) {
                        val now = withFrameNanos { it }
                        val frameMs = (now - last) / 1_000_000f
                        last = now
                        val layout = readerList.layoutInfo
                        val item = layout.visibleItemsInfo.firstOrNull { it.index == spokenIndex } ?: break
                        if (spot.lineId != spokenNow) break
                        val player = controller
                        val progress =
                            when {
                                still -> 0f
                                player != null && player.currentMediaItem?.mediaId == spot.lineId ->
                                    Follow.progress(player.currentPosition, player.duration)
                                // The player has moved on before the page heard of it.
                                else -> 1f
                            }
                        val at = item.offset + Follow.point(spot.top, spot.next, item.size, gap, progress)
                        val readingLine =
                            (layout.viewportEndOffset - layout.viewportStartOffset) * Follow.ANCHOR
                        val distance = at - readingLine
                        val move = if (still) distance else Follow.step(distance, frameMs)
                        // At rest on the reading line: look again a little later, not on every
                        // frame. Moving: every frame, however small the step (the list adds up
                        // fractions of a pixel and lays out only whole ones).
                        if (abs(distance) < Follow.LEAST_PX) delay(Follow.IDLE_MS) else scrollBy(move)
                    }
                }
            } catch (e: CancellationException) {
                // The listener's own scroll took over; wait for it to end.
                ensureActive()
            }
            withFrameNanos {}
        }
    }

    LaunchedEffect(passages) {
        if (jumpToTop) {
            readerList.scrollToItem(0)
            jumpToTop = false
        }
    }

    // The short bar: an undo leaves by itself; a problem stays until closed or solved.
    val timeout = LocalAccessibilityManager.current
    LaunchedEffect(notice?.id) {
        val shown = notice ?: return@LaunchedEffect
        if (shown.problem) return@LaunchedEffect
        delay(
            timeout?.calculateRecommendedTimeoutMillis(
                6000,
                containsIcons = false,
                containsText = true,
                containsControls = shown.action != null,
            ) ?: 6000
        )
        if (notice?.id == shown.id) notice = null
    }
    val undoLabel = stringResource(R.string.undo)
    val undoneText = stringResource(R.string.undone)
    val tryAgain = stringResource(R.string.try_again)
    fun say(text: String, undo: (() -> Unit)? = null) {
        notice =
            Notice(
                text,
                action = undoLabel.takeIf { undo != null },
                onAction =
                    undo?.let {
                        {
                            it()
                            notice = Notice(undoneText)
                        }
                    },
            )
    }
    val problem = message
    val preparationNotice =
        if (currentBook != null)
            PreparationNotice.of(status, closedProblemAt, tryAgain) { prepare() }
        else null
    val shownNotice =
        notice
            ?: problem?.let { raw ->
                val hint = ErrorHints.classify(raw)
                val onFix: (() -> Unit)? =
                    when (hint.action) {
                        ErrorHints.FixAction.OPEN_MODELS -> {
                            {
                                message = null
                                nav.open(Screen.Models)
                            }
                        }
                        ErrorHints.FixAction.OPEN_COMPANION -> {
                            {
                                message = null
                                companionPanel = true
                            }
                        }
                        ErrorHints.FixAction.COMPACT_STORAGE -> {
                            {
                                message = null
                                currentBook?.optString("id")?.let { id ->
                                    toolsVm.compactBook(id) { say(it) }
                                }
                            }
                        }
                        ErrorHints.FixAction.RETRY -> {
                            {
                                message = null
                                prepare()
                            }
                        }
                        null -> null
                    }
                Notice(
                    hint.message,
                    action = hint.actionLabel,
                    onAction = onFix,
                    problem = true,
                    id = raw.hashCode().toLong(),
                )
            }
            ?: preparationNotice
    LaunchedEffect(exportState.readyFile) {
        val readyFile = exportState.readyFile ?: return@LaunchedEffect
        val baseTitle =
            storyTitle(currentBook?.optString("name").orEmpty(), currentBook?.optString("title"))
                .replace(Regex("[^A-Za-z0-9._ -]+"), "")
                .trim()
                .ifEmpty { "whisperbook" }
        val ext = exportState.readyFormat
        saveExportedFile(readyFile, "$baseTitle.$ext") { msg ->
            toolsVm.clearExport()
            say(msg)
        }
    }
    LaunchedEffect(exportState.error) {
        exportState.error?.let { err ->
            message = err
            toolsVm.clearExport()
        }
    }
    val noticeBar: @Composable () -> Unit = {
        shownNotice?.let { shown ->
            NoticeBar(
                shown,
                onDismiss = {
                    when {
                        notice != null -> notice = null
                        problem != null -> message = null
                        else -> closedProblemAt = status.optLong("updated_at")
                    }
                },
            )
        }
    }

    fun passage(id: String?): JSONObject? =
        if (id == null) null
        else ReaderLibrary.objects(passages).firstOrNull { it.optString("logical_utterance_id") == id }

    fun place(): Place? {
        if (hasCurrentPlayback)
            return Place(currentId, controller?.currentPosition ?: 0, playing)
        val saved = StateReader.savedLineId(snapshot) ?: return null
        val queue = loadPlaylist(observed = snapshot)
        val position =
            if (queue.length() > 0) ReaderLibrary.playbackStart(queue, snapshot).second else 0
        return Place(saved, position, false)
    }

    fun restore(place: Place) {
        val bookNow = book ?: return
        runCatching { composition.cancelChapterRequest(bookNow.getString("id")) }
        val queue = loadPlaylist(place.lineId, observed = snapshot)
        if (queue.length() == 0) return
        play(queue, 0)
        controller?.seekTo(place.positionMs)
        if (!place.playing) controller?.pause()
    }

    /** Moves the player to [lineId], playing on if it was playing, else paused there. */
    fun skipTo(lineId: String) {
        val bookNow = book ?: return
        runCatching { composition.cancelChapterRequest(bookNow.getString("id")) }
        val queue = loadPlaylist(lineId, observed = snapshot)
        if (queue.length() == 0) return
        val keepPlaying = playing || wantsToPlay
        play(queue, 0)
        if (!keepPlaying) controller?.pause()
    }

    /**
     * Plays a finished story from its first line. A long book keeps no queue once playback holds
     * no line, and may show a later part: read its first part afresh and start there.
     */
    fun hearAgain() {
        val bookNow = book ?: return
        val first =
            runCatching {
                    composition
                        .observeForUi(bookNow.getString("id"), boundedBeforeScript = true)
                        .getJSONObject("snapshot")
                }
                .getOrNull() ?: return
        val lineId =
            Reading.firstToHear(
                StateReader.lines(ReaderLibrary.readingPassages(bookNow, first), bookNow, first)
            ) ?: return
        textChosen = false
        windowCursor = null
        jumpToTop = true
        play(loadPlaylist(lineId, observed = first), 0)
    }

    val savedForReview = stringResource(R.string.saved_for_review)
    val resources = LocalResources.current
    fun outcome(done: String): (MainActivity.CorrectionOutcome) -> Unit = { result ->
        if (result.placed) say(done) { undoCorrection(result.correctionId) }
        else
            say(
                if (result.bounded) savedForReview.format(result.placement)
                else
                    resources.getQuantityString(
                        R.plurals.saved_for_review_counted,
                        result.affected,
                        result.placement,
                        result.affected,
                    )
            ) {
                undoCorrection(result.correctionId)
            }
    }

    val saysLineNow = stringResource(R.string.says_line_now)
    val someoneElseSaysNow = stringResource(R.string.someone_else_says_now)
    val storyteller = stringResource(R.string.the_storyteller)
    val lineIsLeftOut = stringResource(R.string.line_is_left_out)
    val lineIsReadAgain = stringResource(R.string.line_is_read_again)
    val listeningFromLine = stringResource(R.string.listening_from_line)
    val sleepStopped = stringResource(R.string.sleep_stopped)
    val chapterIsLeftOut = stringResource(R.string.chapter_is_left_out)
    val chapterIsReadToo = stringResource(R.string.chapter_is_read_too)
    val startingFrom = stringResource(R.string.starting_from)
    val startingFromChapter = stringResource(R.string.starting_from_chapter)
    val partNotReady = stringResource(R.string.part_not_ready)
    val startHere = stringResource(R.string.start_here)
    val noNarration = stringResource(R.string.no_narration)
    val sayingAgain = stringResource(R.string.saying_again)
    val wordsChanged = stringResource(R.string.words_changed)
    val lineVoiceChanged = stringResource(R.string.line_voice_changed)
    val correctionWasUndone = stringResource(R.string.correction_was_undone)

    fun startFromChapter(chapterId: String, title: String) {
        val before = place()
        requestChapter(chapterId)
        say(
            if (title.isBlank()) startingFromChapter else startingFrom.format(title),
            before?.let { { restore(it) } },
        )
    }

    // The chapters as Contents lists them: Contents' rows and the reading page's chips.
    val contentsModel =
        Contents.build(
            bookTitle =
                storyTitle(
                    currentBook?.optString("name").orEmpty(),
                    currentBook?.optString("title"),
                ),
            chapters = chapters,
            // A finished story has no bookmark: its last chapter is heard like the others.
            currentChapterId = currentChapterId.takeUnless { finished },
            ready = ready,
            preparing = preparing,
            preparingNumber = status.optInt("chapter_index").takeIf { it > 0 },
        )

    BackHandler(enabled = nav.canGoBack) { nav.back() }

    when (nav.current) {
        Screen.Home ->
            HomeScreen(
                Home.build(
                    hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY),
                    currentId = currentBook?.optString("id"),
                    currentName = currentBook?.optString("name"),
                    currentTitle = currentBook?.optString("title"),
                    started = StateReader.savedLineId(snapshot) != null,
                    chapter = currentChapterId?.let { chapterNames[it] },
                    ready = ready,
                    shelf = shelf,
                    import = StateReader.import(documentImport),
                    opening = importing,
                    finished = finished,
                    progress = preparationProgress,
                    step = status.optString("message").takeIf { preparing },
                    paused = status.optString("state") == GenerationPause.STATE,
                ),
                HomeActions(
                    onContinue = { nav.open(Screen.Reading) },
                    onOpenStory = { openLibraryBook(it) },
                    onAddStory = { addStory = true },
                    onLibrary = { nav.open(Screen.Library) },
                    onSettings = { nav.open(Screen.Settings) },
                    onStopArriving = { cancelDocumentImport(it) },
                    onRetryArriving = { retryDocumentImport(it) },
                    onPausePreparation = { pausePreparation() },
                    onResumePreparation = { prepare() },
                ),
                noticeBar,
            )
        Screen.Reading ->
            ReadingScreen(
                reading,
                markedLineId = pickedLineId ?: reading.spokenLineId,
                listState = readerList,
                canReadOn = windowed && nextPart != null,
                away = away,
                underSheet = pickedLineId != null,
                actions =
                    ReadingActions(
                        onBack = { nav.back() },
                        onContents = { nav.open(Screen.Contents) },
                        onPeople = { nav.open(Screen.People) },
                        onBook = { nav.open(Screen.Book) },
                        onPickLine = { pickedLineId = it },
                        onPendingText = { chapterId ->
                            notice =
                                Notice(
                                    partNotReady,
                                    action = startHere,
                                    onAction = {
                                        startFromChapter(
                                            chapterId,
                                            chapterNames[chapterId]?.title.orEmpty(),
                                        )
                                    },
                                )
                        },
                        onPlainText = { say(noNarration) },
                        onPlayer = {
                            if (playing) controller?.pause()
                            else if (
                                hasCurrentPlayback &&
                                    (controller?.playbackState != Player.STATE_ENDED || preparing)
                            )
                                controller?.play()
                            else if (playlist.length() > 0) play(playlist)
                            else if (finished) hearAgain()
                            else prepare()
                        },
                        onSpeaker = { pickedLineId = reading.player.lineId },
                        onPace = {
                            val next = Numbers.nextPace(pace)
                            controller?.setPlaybackSpeed(next)
                            pace = controller?.playbackParameters?.speed ?: next
                        },
                        onReadOn = {
                            nextPart?.let {
                                windowCursor = it
                                jumpToTop = true
                            }
                        },
                        onReturn = {
                            textChosen = false
                            windowCursor = null
                            jumpToTop = true
                        },
                        onChapter = { row -> startFromChapter(row.id, row.title) },
                        onBackLine = {
                            if (hasCurrentPlayback && LineSkip.restartsLine(controller?.currentPosition ?: 0))
                                controller?.seekTo(0)
                            else previousLine?.let { skipTo(it) }
                        },
                        onForwardLine = { nextLine?.let { skipTo(it) } },
                        onSleep = { sleepSheet = true },
                        onJumpLine = { targetId ->
                            val before = place()
                            val queue = loadPlaylist(targetId, observed = snapshot)
                            if (queue.length() > 0) {
                                play(queue, 0)
                                say(listeningFromLine, before?.let { { restore(it) } })
                            } else {
                                pickedLineId = targetId
                            }
                        },
                        onSearch = {
                            searchQuery = ""
                            toolsVm.searchBook(currentBook, snapshot, "")
                            searchSheet = true
                        },
                        onBookmarks = {
                            currentBook?.optString("id")?.let { toolsVm.loadBookmarks(it) }
                            bookmarksSheet = true
                        },
                    ),
                notice = noticeBar,
                chapters = contentsModel.rows,
                spot = spot,
            )
        Screen.Contents ->
            ContentsScreen(
                contentsModel,
                hasEarlier = windowed && StateReader.cursorOffset(chapterCursor, snapshot, "chapters") > 0,
                hasMore = windowed && snapshot.optJSONObject("window_chapters_next_cursor") != null,
                actions =
                    ContentsActions(
                        onBack = { nav.back() },
                        onStartHere = { row ->
                            startFromChapter(row.id, row.title)
                            nav.back()
                        },
                        onLeaveOut = { row ->
                            setChapterIncluded(row.id, false, snapshot) {
                                say(chapterIsLeftOut.format(row.title)) {
                                    setChapterIncluded(row.id, true, snapshot)
                                }
                            }
                        },
                        onReadToo = { row ->
                            setChapterIncluded(row.id, true, snapshot) {
                                say(chapterIsReadToo.format(row.title)) {
                                    setChapterIncluded(row.id, false, snapshot)
                                }
                            }
                        },
                        onEarlier = { chapterCursor = null },
                        onMore = {
                            chapterCursor = snapshot.optJSONObject("window_chapters_next_cursor")
                        },
                    ),
                notice = noticeBar,
            )
        Screen.People ->
            CastScreen(
                Cast.build(
                    people = StateReader.people(snapshot, showAllCharacters, orphans = orphanCharacters),
                    lines = lines,
                    voices = currentBook?.let { StateReader.voices(it) }.orEmpty(),
                    storytellerVoiceId =
                        currentBook?.let { StateReader.storytellerVoiceId(it, snapshot) },
                    speakingNowId = line?.speakerId.takeIf { playing },
                    asks = samePersonAsks,
                    also = samePersonAlso,
                ),
                hasEarlier = windowed && auxiliaryCursor != null,
                hasMore = windowed && snapshot.optJSONObject("window_characters_next_cursor") != null,
                actions =
                    CastActions(
                        onBack = { nav.back() },
                        onChooseVoice = { voiceFor = it.id },
                        onHear = { row ->
                            passage(row.sampleLineId)
                                ?.optJSONObject("adopted_take")
                                ?.optJSONObject("audio")
                                ?.let { playSample(it) }
                        },
                        onSamePerson = { row ->
                            row.samePerson?.let { ask ->
                                samePersonPending = samePersonPending + ask.description
                                confirmSamePerson(
                                    ask.description,
                                    ask.named,
                                    onFailed = { samePersonPending = samePersonPending - ask.description },
                                ) {
                                    samePersonAnswers++
                                }
                            }
                        },
                        onNotSame = { row ->
                            row.samePerson?.let {
                                samePersonPending = samePersonPending + it.description
                                declineSamePerson(it.description)
                                samePersonAnswers++
                            }
                        },
                        onUndoSamePerson = { _, also ->
                            samePersonPending = samePersonPending + also.description
                            undoSamePerson(
                                also.description,
                                onFailed = { samePersonPending = samePersonPending - also.description },
                            ) {
                                samePersonAnswers++
                            }
                        },
                        onFirst = { auxiliaryCursor = null },
                        onMore = {
                            auxiliaryCursor = snapshot.optJSONObject("window_characters_next_cursor")
                        },
                    ),
                notice = noticeBar,
            )
        Screen.Settings ->
            SettingsScreen(
                SettingsModel(
                    look = ReadingLooks.current,
                    storyOpen = currentBook != null,
                    skipSilence = skipSilence,
                    offload =
                        nextImportRoute?.let {
                            OffloadNote(
                                chosenServer ?: stringResource(R.string.the_server),
                                Stage.CAST in it.remote,
                                Stage.VOICE in it.remote,
                            )
                        },
                ),
                SettingsActions(
                    onBack = { nav.back() },
                    onStorySettings = { nav.switchTo(Screen.Book) },
                    onModels = { nav.push(Screen.Models) },
                    onBenchmark = { nav.push(Screen.Benchmark) },
                    onCompanion = { companionPanel = true },
                    onKeepLocal = { nextImportRoute = null },
                    onLook = { ReadingLooks.save(this, it) },
                    onSkipSilence = { setSkipSilence(it) },
                ),
                noticeBar,
            )
        Screen.Library ->
            LibraryScreen(
                LibraryModel(
                    storage = android.text.format.Formatter.formatFileSize(this, storageBytes),
                    showArchived = showArchived,
                    books =
                        savedBooks.map {
                            LibraryBook(
                                id = it.getString("id"),
                                title = storyTitle(it.optString("name"), it.optString("title")),
                                author = storyAuthor(it.optString("name"), it.optString("title")),
                                archived = it.optBoolean("archived"),
                                current = it.optString("id") == bookId,
                                deleting = it.optString("id") == deletingId,
                            )
                        },
                ),
                LibraryActions(
                    onBack = { nav.back() },
                    onAddStory = { addStory = true },
                    onToggleArchived = { showArchived = !showArchived },
                    onOpenBook = { saved ->
                        if (saved.archived) composition.restoreBook(saved.id)
                        openLibraryBook(saved.id)
                    },
                    onDelete = { if (deletingId == null) deleteCandidate = it },
                ),
                noticeBar,
            )
        Screen.Benchmark ->
            BenchmarkScreen(
                BenchmarkModel(
                    phone = benchmarkPhone,
                    running = BenchmarkSession.module,
                    message = benchmarkNote ?: BenchmarkSession.message ?: EstimateSession.message,
                    rows = BenchmarkRows.build(benchmarkPlan, benchmarkLast, benchmarkEstimate),
                    best = benchmarkBest,
                    request =
                        NpuRequest.kind(CastRouting.deviceSocManufacturer())
                            .takeIf { NpuRequest.shown(CastRouting.deviceSoc()) },
                    noMailApp = benchmarkNoMail,
                    noAddress = BuildConfig.NPU_REQUEST_EMAIL.isBlank(),
                    estimating = EstimateSession.step,
                    voices = VoiceRows.build(benchmarkEstimate, benchmarkLast?.voiceRows().orEmpty()),
                    suggestions = benchmarkSuggestions,
                    estimateStale = benchmarkStale,
                    sizes = benchmarkSizes,
                ),
                BenchmarkActions(
                    onBack = { nav.back() },
                    onRun = {
                        benchmarkNote = null
                        runBenchmark(playing)
                    },
                    onCancel = { BenchmarkSession.cancel() },
                    onUse = { best ->
                        Benchmark.selectionFor(best).forEach { (module, on) -> modelPacks.select(module, on) }
                        packsChanged++
                        benchmarkNote = getString(R.string.benchmark_used, accelerator(best))
                    },
                    onRequest = {
                        val intent =
                            NpuRequest.intent(
                                BuildConfig.NPU_REQUEST_EMAIL,
                                DeviceFacts.read(),
                                benchmarkLast,
                                benchmarkEstimate,
                            )
                        try {
                            startActivity(intent)
                        } catch (_: android.content.ActivityNotFoundException) {
                            benchmarkNoMail = true
                        }
                    },
                    onCopy = {
                        getSystemService(android.content.ClipboardManager::class.java)
                            .setPrimaryClip(
                                android.content.ClipData.newPlainText(
                                    NpuRequest.subject(DeviceFacts.read()),
                                    NpuRequest.body(DeviceFacts.read(), benchmarkLast, benchmarkEstimate),
                                )
                            )
                        benchmarkNote = getString(R.string.benchmark_copied)
                    },
                    onEstimate = {
                        benchmarkNote = null
                        EstimateSession.start(this, playing)
                    },
                    onOpenPack = { module ->
                        openPack = module
                        nav.push(Screen.ModelPack)
                    },
                    onVoice = { module, neural ->
                        modelPacks.select(module, neural)
                        packsChanged++
                        benchmarkNote =
                            getString(
                                R.string.benchmark_voice_used,
                                getString(R.string.benchmark_language_en),
                                if (neural) getString(R.string.benchmark_voice_en)
                                else getString(R.string.benchmark_voice_system),
                            )
                    },
                ),
                noticeBar,
            )
        Screen.Models, Screen.ModelPack -> {
            val models = Packs.build(packFacts)
            val actions =
                ModelsActions(
                    onBack = { nav.back() },
                    onOpen = {
                        openPack = it
                        nav.push(Screen.ModelPack)
                    },
                    onDownload = { packId, accepted -> startModelSetup(packId, acceptLicense = accepted) },
                    onImport = ::importModel,
                    onSelect = { id, on ->
                        modelPacks.select(id, on)
                        packsChanged++
                    },
                    onCancelDownload = { cancelModelSetup() },
                    onUninstall = { module ->
                        uninstallModelPack(module) {
                            packsChanged++
                            say("Removed offline model pack.")
                        }
                    },
                    onAcceptPlugin = { pkg, sha ->
                        appGraph.acceptPlugin(pkg, sha)
                        say("Plugin enabled.")
                    },
                    onRevokePlugin = { pkg ->
                        appGraph.revokePlugin(pkg)
                        say("Plugin disabled.")
                    },
                    onManagePluginModels = { pkg ->
                        runCatching {
                            startActivity(appGraph.pluginDiscovery.manageModelsIntent(pkg))
                        }.onFailure {
                            say("Could not open plugin model manager.")
                        }
                    },
                    onSelectTarget = { modelsTarget = it },
                    onRefreshCompanion = { companionPacksRefresh++ },
                    onCompanionInstall = { packId, acceptLicense ->
                        scope.launch {
                            companionPacksState =
                                companionPacksState.copy(workingPackId = packId, error = null)
                            val outcome =
                                withContext(Dispatchers.IO) {
                                    runCatching { companionClient.installPack(packId, acceptLicense) }
                                }
                            companionPacksState = companionPacksState.copy(workingPackId = null)
                            outcome.fold(
                                onSuccess = {
                                    say("Installed model pack on Companion.")
                                    companionPacksRefresh++
                                },
                                onFailure = { err ->
                                    val msg = err.message ?: "Could not install pack on Companion."
                                    companionPacksState = companionPacksState.copy(error = msg)
                                    say(msg)
                                },
                            )
                        }
                    },
                    onCompanionRemove = { packId ->
                        scope.launch {
                            companionPacksState =
                                companionPacksState.copy(workingPackId = packId, error = null)
                            val outcome =
                                withContext(Dispatchers.IO) {
                                    runCatching { companionClient.removePack(packId) }
                                }
                            companionPacksState = companionPacksState.copy(workingPackId = null)
                            outcome.fold(
                                onSuccess = {
                                    say("Removed model pack from Companion.")
                                    companionPacksRefresh++
                                },
                                onFailure = { err ->
                                    val msg = err.message ?: "Could not remove pack from Companion."
                                    companionPacksState = companionPacksState.copy(error = msg)
                                    say(msg)
                                },
                            )
                        }
                    },
                    onOpenCompanion = { companionPanel = true },
                )
            val row = models.row(openPack)
            if (nav.current == Screen.Models)
                ModelsScreen(
                    model = models,
                    actions = actions,
                    notice = noticeBar,
                    plugins = plugins,
                    target = modelsTarget,
                    companion = companionPacksState,
                )
            else if (row != null) ModelPackScreen(row, models.busy, actions, noticeBar)
            // Until the packs' facts are read (after the app was restored on this page).
            else Box(Modifier.fillMaxSize().background(wb.bg))
        }
        Screen.Book ->
            currentBook?.let { open ->
                val readingView =
                    snapshot.optJSONObject("reading") ?: open.optJSONObject("reading")
                val storyRoute = StageRoute.parse(open.optJSONObject("route"))
                // A story with no route asks nothing; one with a route names the paired server.
                val storyServer by
                    produceState<ServerLine?>(null, storyRoute) {
                        value =
                            if (storyRoute.remote.isEmpty()) null
                            else
                                withContext(Dispatchers.IO) {
                                    ServerLine(composition.serverNameForRoute(), composition.serverKeepsCopies())
                                }
                    }
                StorySettings(
                    title = storyTitle(open.optString("name"), open.optString("title")),
                    author = storyAuthor(open.optString("name"), open.optString("title")),
                    french = open.optString("language") == "fr",
                    legacyWarning =
                        VoiceRouting.legacyFrenchWarning(
                            open.optString("language"),
                            snapshot.optJSONObject("profile")?.optString("profile_id")
                                .orEmpty(),
                        ),
                    preparationState = status.optString("state"),
                    preparationMessage = status.optString("message"),
                    progress = preparationProgress,
                    chapters =
                        chapters.map {
                            ChapterToggle(it.name.id, it.name.title, it.selected)
                        },
                    chaptersPaged = windowed,
                    chaptersHasMore =
                        snapshot.optJSONObject("window_chapters_next_cursor") != null,
                    corrections =
                        ReaderLibrary.objects(snapshot.optJSONArray("corrections"))
                            .asReversed()
                            .map { record ->
                                val correction = record.getJSONObject("correction")
                                val active = record.optBoolean("active", true)
                                CorrectionRow(
                                    id = correction.getString("correction_id"),
                                    kind = correction.getString("kind"),
                                    placement =
                                        if (!active) null
                                        else
                                            record
                                                .optJSONObject("placement")
                                                ?.optString("status", "unplaced")
                                                ?: "unplaced",
                                    quote =
                                        correction
                                            .getJSONObject("anchor")
                                            .getString("quote"),
                                    newText =
                                        correction.getString("value").takeIf {
                                            correction.getString("kind") == "text"
                                        },
                                    active = active,
                                )
                            },
                    correctionsPaged = windowed,
                    correctionsHasMore =
                        snapshot.optJSONObject("window_corrections_next_cursor") != null,
                    setAside =
                        ReaderLibrary.objects(readingView?.optJSONArray("blocks"))
                            .filter {
                                it.optString("role") !in
                                    setOf("narration", "dialogue", "heading")
                            }
                            .map { SetAside(it.optString("role"), it.getString("text")) },
                    longBook = windowed,
                    hasNextPart = nextPart != null,
                    allPeopleShown = showAllCharacters,
                    server = storyServer,
                    place = StoryPlace.of(storyRoute),
                    exportStatus = exportState.status,
                    exportBusy = exportState.busy,
                ).let { story ->
                    BookScreen(
                        story,
                        BookActions(
                            onBack = { nav.back() },
                            onAppSettings = { nav.switchTo(Screen.Settings) },
                            onPrepare = { prepare() },
                            onPause = { pausePreparation() },
                            onChapter = { chapter, included ->
                                setChapterIncluded(chapter.id, included, snapshot)
                            },
                            onFirstChapters = { chapterCursor = null },
                            onMoreChapters = {
                                chapterCursor = snapshot.optJSONObject("window_chapters_next_cursor")
                            },
                            onUndoCorrection = { row ->
                                undoCorrection(row.id) { say(correctionWasUndone) }
                            },
                            onFirstCorrections = { auxiliaryCursor = null },
                            onMoreCorrections = {
                                auxiliaryCursor = snapshot.optJSONObject("window_corrections_next_cursor")
                            },
                            onRevealPeople = { revealCharacters = true },
                            onRestartHere = { restartHere = storyServer?.server ?: "" },
                            onPartNarration = {
                                textChosen = false
                                windowCursor = null
                                nav.open(Screen.Reading)
                            },
                            onPartText = {
                                textChosen = true
                                textFailed = false
                                windowCursor = null
                                nav.open(Screen.Reading)
                            },
                            onPartNext = {
                                nextPart?.let { windowCursor = it }
                                nav.open(Screen.Reading)
                            },
                            onExportAudiobook = {
                                toolsVm.exportAudiobook(open.getString("id"))
                            },
                            onCompactStorage = {
                                toolsVm.compactBook(open.getString("id")) { msg ->
                                    libraryChanges++
                                    say(msg)
                                }
                            },
                            onScheduleOvernight = {
                                PipelineGovernor.scheduleOvernightPreparation(this, open.getString("id"))
                                say("Scheduled background preparation while charging.")
                            },
                        ),
                        noticeBar,
                    )
                }
            }
    }

    // "Who is speaking?", over the reading page.
    val picked = pickedLineId
    if (sleepSheet && nav.current == Screen.Reading) {
        fun span(minutes: Int) =
            if (minutes == SleepDial.HOUR_MINUTES) resources.getString(R.string.sleep_span_hour)
            else resources.getQuantityString(R.plurals.sleep_span, minutes, Numbers.words(minutes))
        fun refresh() {
            sleepMinutes = SleepTimer.minutesLeft()
            sleepMs = SleepTimer.remainingMs()
        }
        SleepSheet(
            sleepMs,
            SleepActions(
                onSet = { minutes ->
                    if (minutes == 0) {
                        SleepTimer.stop()
                        say(sleepStopped)
                    } else {
                        SleepTimer.start(minutes)
                        say(resources.getString(R.string.sleep_started, span(minutes)))
                    }
                    refresh()
                },
                onKeepReading = {
                    SleepTimer.stop()
                    say(sleepStopped)
                    refresh()
                    sleepSheet = false
                },
                onDismiss = { sleepSheet = false },
            ),
        )
    }
    if (picked != null && currentBook != null && nav.current == Screen.Reading) {
        val model =
            remember(picked, lines, snapshot.opt("characters"), showAllCharacters, orphanCharacters) {
                SpeakerSheet.build(
                    picked,
                    lines,
                    StateReader.people(snapshot, showAllCharacters, picked, orphanCharacters),
                )
            }
        val json = passage(picked)
        if (model == null || json == null) pickedLineId = null
        else
            SpeakerSheet(
                model,
                SpeakerActions(
                    onChoose = { choice ->
                        if (!choice.selected) {
                            val done =
                                when (choice.who) {
                                    Speaker.SomeoneElse -> someoneElseSaysNow
                                    Speaker.Storyteller -> saysLineNow.format(storyteller)
                                    is Speaker.Named -> saysLineNow.format(choice.who.name)
                                }
                            saveCorrection(
                                currentBook,
                                json,
                                "speaker",
                                choice.id,
                                {
                                    if (choice.id == SOMEONE_ELSE) prepare()
                                    else prepare(currentBook.optString("voice"))
                                },
                                outcome(done),
                            )
                        }
                        pickedLineId = null
                    },
                    onListenFromHere = {
                        val before = place()
                        play(loadPlaylist(picked, observed = snapshot), 0)
                        say(listeningFromLine, before?.let { { restore(it) } })
                        pickedLineId = null
                    },
                    onLeaveOut = {
                        saveCorrection(currentBook, json, "inclusion", "false", { prepare() }, outcome(lineIsLeftOut))
                        pickedLineId = null
                    },
                    onReadToo = {
                        saveCorrection(currentBook, json, "inclusion", "true", { prepare() }, outcome(lineIsReadAgain))
                        pickedLineId = null
                    },
                    onMore = {
                        toolsLineId = picked
                        pickedLineId = null
                    },
                    onDismiss = { pickedLineId = null },
                ),
            )
    }

    // "More for this line": the passage tools the speaker sheet does not show.
    val tools = toolsLineId
    if (tools != null && currentBook != null) {
        val json = passage(tools)
        if (json == null) toolsLineId = null
        else {
            var proposals by
                remember(tools, snapshot.optLong("revision"), showAllCharacters) {
                    mutableStateOf<Result<List<ReaderLibrary.CharacterProposal>>?>(null)
                }
            LaunchedEffect(tools, snapshot.optLong("revision"), showAllCharacters) {
                proposals =
                    withContext(Dispatchers.IO) {
                        runCatching {
                            ReaderLibrary.characterProposals(
                                composition,
                                currentBook,
                                snapshot,
                                tools,
                                showAllCharacters,
                            )
                        }
                    }
            }
            val unavailable = stringResource(R.string.new_names_unavailable)
            LineToolsSheet(
                LineToolsModel(
                    lineId = tools,
                    text = json.optString("text"),
                    newNames =
                        proposals?.getOrNull()?.map {
                            NewName(it.candidateId, it.label, it.chapter, it.evidence)
                        },
                    newNamesProblem =
                        proposals?.exceptionOrNull()?.let { it.message ?: unavailable },
                ),
                LineToolsActions(
                    onEditWords = {
                        editLine = json
                        editedText = json.getString("text")
                        toolsLineId = null
                    },
                    onSayAgain = {
                        saveCorrection(
                            currentBook,
                            json,
                            "regenerate",
                            "reader-${UUID.randomUUID()}",
                            { prepare() },
                            outcome(sayingAgain),
                        )
                        toolsLineId = null
                    },
                    onLineVoice = {
                        lineVoiceFor = tools
                        toolsLineId = null
                    },
                    onUseName = { name ->
                        useProposedName(name.candidateId, json, outcome(saysLineNow.format(name.name)))
                        toolsLineId = null
                    },
                    onDismiss = { toolsLineId = null },
                ),
            )
        }
    }

    // A voice for one line only.
    val lineVoice = lineVoiceFor
    if (lineVoice != null && currentBook != null) {
        val json = passage(lineVoice)
        if (json == null) lineVoiceFor = null
        else
            VoiceSheet(
                stringResource(R.string.line_voice),
                StateReader.voiceChoices(currentBook, json.optString("voice_id")),
                VoiceActions(
                    onChoose = { voice ->
                        saveCorrection(
                            currentBook,
                            json,
                            "voice",
                            voice.id,
                            { prepare(currentBook.optString("voice", voice.id)) },
                            outcome(lineVoiceChanged),
                        )
                        lineVoiceFor = null
                    },
                    onPrepare = {
                        prepare()
                        lineVoiceFor = null
                    },
                    onDismiss = { lineVoiceFor = null },
                    onPreview = { voice ->
                        val sampleText =
                            json.optString("text").take(140).ifBlank {
                                "Hello, this is how I will read your story."
                            }
                        toolsVm.auditionVoice(
                            currentBook,
                            voice.id,
                            sampleText,
                            onReady = { playPreviewFile(it) },
                            onError = { say(it) },
                        )
                    },
                ),
                previewingVoiceId = previewingVoiceId,
            )
    }

    // The voice a person of the story speaks in.
    val person = voiceFor
    if (person != null && currentBook != null) {
        val who = Speaker.of(person, names + StateReader.names(snapshot))
        VoiceSheet(
            stringResource(R.string.voice_of, Wording.possessive(who, capital = true)),
            StateReader.voiceChoices(currentBook, StateReader.voiceIdOf(person, currentBook, snapshot)),
            VoiceActions(
                onChoose = { voice ->
                    setVoice(person, voice.id)
                    voiceFor = null
                },
                onPrepare = {
                    prepare()
                    voiceFor = null
                },
                onDismiss = { voiceFor = null },
                onPreview = { voice ->
                    toolsVm.auditionVoice(
                        currentBook,
                        voice.id,
                        if (currentBook.optString("language") == "fr")
                            "Bonjour, voici comment je vais lire votre histoire."
                        else "Hello, this is how I will read your story.",
                        onReady = { playPreviewFile(it) },
                        onError = { say(it) },
                    )
                },
            ),
            previewingVoiceId = previewingVoiceId,
        )
    }

    if (bookmarksSheet && currentBook != null) {
        val currentPassage = passage(line?.id)
        BookmarksSheet(
            bookmarks = bookmarks,
            currentQuote = if (currentPassage != null) line?.text else null,
            onAdd = { note ->
                val target = currentPassage ?: return@BookmarksSheet
                toolsVm.addBookmark(currentBook, snapshot, target, note) { err ->
                    if (err != null) message = err else say("Saved bookmark.")
                }
            },
            onDelete = { bookmarkId ->
                toolsVm.removeBookmark(currentBook.getString("id"), bookmarkId)
                say("Removed bookmark.")
            },
            onDismiss = { bookmarksSheet = false },
        )
    }

    if (searchSheet && currentBook != null) {
        SearchSheet(
            query = searchQuery,
            onQueryChange = { q ->
                searchQuery = q
                toolsVm.searchBook(currentBook, snapshot, q)
            },
            results = searchResults,
            onSelect = { match ->
                searchSheet = false
                if (match.lineId != null) {
                    val queue = loadPlaylist(match.lineId, observed = snapshot)
                    if (queue.length() > 0) play(queue, 0)
                    else startFromChapter(match.chapterId, match.chapterTitle)
                } else {
                    startFromChapter(match.chapterId, match.chapterTitle)
                }
            },
            onDismiss = { searchSheet = false },
        )
    }

    if (!onboardingDone && nav.current == Screen.Home) {
        OnboardingSheet(
            onOpenModels = { nav.open(Screen.Models) },
            onDone = { appGraph.markOnboardingDone() },
        )
    }

    val editing = editLine
    if (editing != null && currentBook != null)
        FieldDialog(
            title = stringResource(R.string.edit_title),
            note = null,
            label = stringResource(R.string.edit_field),
            value = editedText,
            onValue = { editedText = it },
            confirm = stringResource(R.string.save_correction),
            confirmEnabled = editedText.isNotBlank(),
            fieldEnabled = true,
            singleLine = false,
            onConfirm = {
                saveCorrection(currentBook, editing, "text", editedText, { prepare() }, outcome(wordsChanged))
                editLine = null
            },
            onDismiss = { editLine = null },
        )

    // A route with Voice waits for the listener's acceptance of the use restrictions (this pairing,
    // this licence text); declining leaves Voice on the phone.
    var licenceAsk by remember { mutableStateOf<Pair<StageRoute, String>?>(null) }
    val chooseRoute: (StageRoute?, String) -> Unit = { route, server ->
        if (route == null) nextImportRoute = null
        else {
            val needs =
                runCatching {
                        VoiceLicence.needsAcceptance(
                            route,
                            route.pairingId.orEmpty(),
                            VoiceLicence.sha256(this),
                            VoiceLicenceAcceptances(this).all(),
                        )
                    }
                    .getOrDefault(true)
            if (needs) licenceAsk = route to server else nextImportRoute = route
        }
    }
    var licenceView by remember { mutableStateOf(false) }
    licenceAsk?.let { (asked, server) ->
        val licence = remember { runCatching { VoiceLicence.text(this) }.getOrDefault("") }
        val decline = {
            nextImportRoute = VoiceLicence.withoutVoice(asked)
            licenceAsk = null
        }
        ServerLicenceSheet(
            server = server,
            attachmentA = VoiceLicence.attachmentA(licence),
            onAccept = {
                // Without a readable licence, or a saved acceptance, nothing is accepted: Voice
                // stays on the phone.
                val saved =
                    licence.isNotEmpty() &&
                        runCatching {
                                VoiceLicenceAcceptances(this).accept(asked.pairingId.orEmpty(), VoiceLicence.sha256(this))
                            }
                            .isSuccess
                if (saved) {
                    nextImportRoute = asked
                    licenceAsk = null
                } else {
                    Toast.makeText(this, R.string.licence_save_failed, Toast.LENGTH_LONG).show()
                    decline()
                }
            },
            onDecline = decline,
            onOpenFull = { licenceView = true },
            // Back, the scrim and a swipe leave the route as it was.
            onDismiss = { licenceAsk = null },
        )
    }
    if (licenceView)
        ServerLicenceFullSheet(
            remember { runCatching { VoiceLicence.text(this) }.getOrDefault("") },
            onClose = { licenceView = false },
        )

    // Asked when the sheet opens or the language changes; the server is told no book.
    val offerState by
        produceState(ServerChoices.Asked(false, null), addStory, language) {
            value = ServerChoices.Asked(false, null)
            if (addStory)
                value =
                    ServerChoices.Asked(
                        true,
                        withContext(Dispatchers.IO) {
                            runCatching { composition.remoteOffer(language) }.getOrNull()
                        },
                    )
        }
    // The sheet offers the server only for what this phone cannot run; a route chosen in the
    // companion panel is still shown, and is kept while the server holds it.
    val serverOffer = offerState.offer?.forImport()
    val serverKeepsCopies by
        produceState(true, offerState) {
            value = withContext(Dispatchers.IO) { composition.serverKeepsCopies() }
        }
    // A route chosen earlier that the server no longer holds is dropped, not kept out of sight.
    LaunchedEffect(addStory, offerState, nextImportRoute) {
        if (addStory && ServerChoices.stale(nextImportRoute, offerState)) nextImportRoute = null
    }
    if (addStory)
        AddStorySheet(
            language = language,
            busy = importing,
            server = ServerChoices.choice(nextImportRoute, serverOffer, chosenServer, serverKeepsCopies),
            actions =
                AddStoryActions(
                    // The offer depends on the language: choose the server again after changing it.
                    onLanguage = {
                        if (it != language) nextImportRoute = null
                        language = it
                    },
                    onChooseFile = {
                        addStory = false
                        chooseDocument()
                    },
                    onFromLink = {
                        addStory = false
                        linkDialog = true
                    },
                    onSample =
                        if (BuildConfig.DEBUG) {
                            {
                                addStory = false
                                importSample()
                            }
                        } else null,
                    onServer = { on -> chooseRoute(if (on) serverOffer?.route else null, serverOffer?.server ?: chosenServer.orEmpty()) },
                    onDismiss = { addStory = false },
                ),
        )

    if (linkDialog)
        FieldDialog(
            title = stringResource(R.string.link_title),
            note =
                if (nextImportRoute == null) stringResource(R.string.link_note)
                else stringResource(R.string.link_note_server, chosenServer ?: stringResource(R.string.the_server)),
            label = stringResource(R.string.link_field),
            value = address,
            onValue = { address = it },
            confirm = stringResource(if (importing) R.string.link_opening else R.string.link_import),
            confirmEnabled = !importing && address.startsWith("https://"),
            fieldEnabled = !importing,
            singleLine = true,
            onConfirm = { importFromLink(address) { linkDialog = false } },
            onDismiss = { if (!importing) linkDialog = false },
        )

    val offered = sessionOffer
    if (
        sessionPrompt != null && offered != null && currentBook != null && nav.current == Screen.Reading &&
            pickedLineId == null && toolsLineId == null
    )
        SessionPrompt(
            currentBook,
            offered,
            sessionPrompt,
            onPrepare = {
                sessionOffer = null
                prepareNextSession(offered)
            },
            onNotNow = {
                dismissedPrompts = dismissSessionPrompt(ListeningSession.key(currentBook.getString("id"), offered, sessionPrompt))
            },
        )

    if (revealCharacters)
        ConfirmDialog(
            title = stringResource(R.string.reveal_title),
            text = stringResource(R.string.reveal_text),
            confirm = stringResource(R.string.reveal_confirm),
            dismiss = stringResource(R.string.reveal_keep),
            onConfirm = {
                showAllCharacters = true
                revealCharacters = false
            },
            onDismiss = { revealCharacters = false },
        )

    restartHere?.let { server ->
        book?.let { current ->
            ConfirmDialog(
                title = stringResource(R.string.restart_title),
                text = stringResource(R.string.restart_text, server.ifEmpty { stringResource(R.string.the_server) }),
                confirm = stringResource(R.string.restart_confirm),
                dismiss = stringResource(R.string.restart_keep),
                onConfirm = {
                    restartHere = null
                    restartStory(current.getString("id"), StageRoute.LOCAL)
                },
                onDismiss = { restartHere = null },
            )
        }
    }

    deleteCandidate?.let { saved ->
        DeleteBookDialog(
            saved.title,
            onConfirm = {
                deleteCandidate = null
                deletingId = saved.id
                deleteBook(saved.id) {
                    deletingId = null
                    libraryChanges++
                }
            },
            onDismiss = { deleteCandidate = null },
        )
    }

    if (companionPanel)
        CompanionPanel(
            remember { CompanionClient(this) },
            language = language,
            route = nextImportRoute,
            offer = { composition.remoteOffer(it) },
            sendOwed = { composition.sendOwedDeletions() },
            onRoute = { route, server -> chooseRoute(route, server) },
            onOpenLicence = { licenceView = true },
            licenceAccepted = { pairing ->
                runCatching { VoiceLicenceAcceptances(this).isAccepted(pairing, VoiceLicence.sha256(this)) }.getOrDefault(false)
            },
            initialPairUri = pendingPairUri,
            onDismiss = {
                pendingPairUri = null
                companionPanel = false
            },
        )
}

/** Screens that need an open story fall back to the shelf when there is none. */
@Composable
private fun SideEffectNav(nav: Nav, story: Boolean) {
    LaunchedEffect(story, nav.current) { nav.requireStory(story) }
}
