package com.whisperbook.modular

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.whisperbook.modular.ui.ReaderHost
import androidx.compose.foundation.isSystemInDarkTheme
import com.whisperbook.modular.ui.ReadingLooks
import com.whisperbook.modular.ui.WhisperbookTheme
import com.whisperbook.modular.ui.storyAuthor
import com.whisperbook.modular.ui.storyTitle
import java.io.File
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

/**
 * The activity holds what talks to the plumbing: imports, preparation, the playback queue,
 * corrections and the library. What is drawn lives in the `ui` package; [ReaderHost] joins the two.
 */
class MainActivity : ComponentActivity() {
    internal lateinit var composition: NativeComposition
    internal val activityScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    internal var book by mutableStateOf<JSONObject?>(null)
    internal var message by mutableStateOf<String?>(null)
    internal var importing by mutableStateOf(false)
    internal var language by mutableStateOf("en")
    internal var controller by mutableStateOf<MediaController?>(null)

    /** Counts the times a story was opened or brought in, so the interface can turn to it. */
    internal var storyOpened by mutableIntStateOf(0)
        private set

    /** Said once on the next page: the story left behind stopped getting ready. */
    internal var pausedNote by mutableStateOf<String?>(null)

    private var modelImportModule = "voice"
    private val importModelPack =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                runCatching {
                    contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION,
                    )
                }
                startModelSetup(modelImportModule, uri.toString())
            }
        }

    internal fun startModelSetup(module: String, uri: String? = null) {
        ContextCompat.startForegroundService(
            this,
            Intent(this, ModelSetupService::class.java).putExtra("module", module).apply {
                uri?.let { putExtra("uri", it) }
            },
        )
    }

    internal fun importModel(module: String) {
        modelImportModule = module
        importModelPack.launch(arrayOf("*/*"))
    }

    /** The server the listener chose for the next import, if any; only their tap sets it. */
    internal var nextImportRoute by mutableStateOf<StageRoute?>(null)

    private val importDocument =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null)
                activityScope.launch {
                    importing = true
                    askForNotices()
                    val route = nextImportRoute
                    message = null
                    stopService(Intent(this@MainActivity, PreparationService::class.java))
                    controller?.stop()
                    runCatching {
                            withContext(Dispatchers.IO) {
                                val name =
                                    contentResolver
                                        .query(
                                            uri,
                                            arrayOf(OpenableColumns.DISPLAY_NAME),
                                            null,
                                            null,
                                            null,
                                        )
                                        ?.use {
                                            if (it.moveToFirst()) it.getString(0)
                                            else "Imported text"
                                        } ?: "Imported text"
                                val bytes =
                                    contentResolver.openInputStream(uri)?.use { stream ->
                                        val output = java.io.ByteArrayOutputStream()
                                        val buffer = ByteArray(8192)
                                        while (true) {
                                            val n = stream.read(buffer)
                                            if (n < 0) break
                                            require(output.size() + n <= 20_000_000) {
                                                "Choose a book smaller than 20 MB."
                                            }
                                            output.write(buffer, 0, n)
                                        }
                                        output.toByteArray()
                                    } ?: error("This document could not be opened.")
                                val type =
                                    contentResolver.getType(uri)
                                        ?: if (name.endsWith(".epub", true)) "application/epub+zip"
                                        else if (name.endsWith(".pdf", true)) "application/pdf"
                                        else "text/plain"
                                check(!BenchmarkSession.running) { "Wait for the benchmark to finish." }
                                composition.importOnWorker(name, bytes, type, language, route)
                            }
                        }
                        .onSuccess {
                            book = it
                            storyOpened++
                            nextImportRoute = null
                            File(composition.home, "playlist.json").delete()
                            File(composition.home, "preparation.json").delete()
                        }
                        .onFailure {
                            message = it.message ?: "Import failed. Choose a UTF-8 text file."
                        }
                    importing = false
                }
        }

    /**
     * Restarts [bookId] with [route] (ADR 0021): the import worker rebuilds it from its own source
     * under the same id and replays the listener's decisions; its audio is made again.
     */
    internal fun restartStory(bookId: String, route: StageRoute) {
        if (importing) return
        importing = true
        // The story is rebuilt from nothing: the reader lets go of it until the rebuild ends.
        if (book?.optString("id") == bookId) book = null
        activityScope.launch {
            runCatching {
                    withContext(Dispatchers.IO) {
                        val saved = composition.savedBook(bookId)
                        val snapshot = composition.artifact(saved.getJSONObject("source"))
                        check(!BenchmarkSession.running) { "Wait for the benchmark to finish." }
                        composition.importOnWorker(
                            saved.getString("name"),
                            composition.objectFile(snapshot.getJSONObject("content")).readBytes(),
                            snapshot.getString("media_type"),
                            saved.getString("language"),
                            route,
                            restartOf = bookId,
                        )
                    }
                }
                .onSuccess {
                    book = it
                    storyOpened++
                    File(composition.home, "playlist.json").delete()
                    File(composition.home, "preparation.json").delete()
                }
                .onFailure { message = it.message ?: "The story could not be started again." }
            importing = false
        }
    }

    /** Opens the system file picker for a text, EPUB or text-based PDF. */
    internal fun chooseDocument() {
        importDocument.launch(arrayOf("text/plain", "application/epub+zip", "application/pdf"))
    }

    /** Imports the page behind an HTTPS link, as the earlier link dialog did. */
    internal fun importFromLink(address: String, onDone: () -> Unit) {
        importing = true
        askForNotices()
        val route = nextImportRoute
        message = null
        stopService(Intent(this@MainActivity, PreparationService::class.java))
        controller?.stop()
        activityScope.launch {
            runCatching {
                    withContext(Dispatchers.IO) {
                        val captured = UrlCapture.fetch(address)
                        check(!BenchmarkSession.running) { "Wait for the benchmark to finish." }
                        composition.importOnWorker(
                            captured.name,
                            captured.bytes,
                            captured.mediaType,
                            language,
                            route,
                        )
                    }
                }
                .onSuccess {
                    book = it
                    storyOpened++
                    nextImportRoute = null
                    File(composition.home, "playlist.json").delete()
                    File(composition.home, "preparation.json").delete()
                }
                .onFailure { message = it.message }
            onDone()
            importing = false
        }
    }

    /** Debug builds only: imports the short authored sample in the chosen language. */
    internal fun importSample() {
        activityScope.launch {
            importing = true
            stopService(Intent(this@MainActivity, PreparationService::class.java))
            controller?.stop()
            runCatching {
                    withContext(Dispatchers.IO) {
                        check(!BenchmarkSession.running) { "Wait for the benchmark to finish." }
                        composition.importOnWorker(
                            if (language == "fr") "La fenêtre ouverte" else "The open window",
                            (if (language == "fr") SAMPLE_FR else SAMPLE_EN).toByteArray(),
                            "text/plain",
                            language,
                        )
                    }
                }
                .onSuccess {
                    book = it
                    storyOpened++
                    File(composition.home, "playlist.json").delete()
                    File(composition.home, "preparation.json").delete()
                }
                .onFailure { message = it.message }
            importing = false
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        composition = NativeComposition(this)
        // A benchmark cut short may have left its sample open: recovery opens the right story.
        book =
            if (BenchmarkRunner.pending(this)) null
            else runCatching { composition.current() }.getOrNull()
        composition.bookSummaries()
        val future =
            MediaController.Builder(
                    this,
                    SessionToken(this, ComponentName(this, PlaybackService::class.java)),
                )
                .buildAsync()
        future.addListener(
            { runCatching { controller = future.get() } },
            ContextCompat.getMainExecutor(this),
        )
        ReadingLooks.load(this)
        setContent {
            WhisperbookTheme(night = ReadingLooks.current.night(isSystemInDarkTheme())) { ReaderHost() }
        }
        openFromNotice(intent)
        sweepIfPending()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openFromNotice(intent)
    }

    /** A tap on an import or preparation notice opens the book it names. */
    private fun openFromNotice(intent: Intent?) {
        val id = intent?.getStringExtra(EXTRA_BOOK_ID)?.takeIf { it.matches(Regex("[A-Za-z0-9_-]+")) } ?: return
        intent.removeExtra(EXTRA_BOOK_ID)
        if (book?.optString("id") == id) storyOpened++ else openLibraryBook(id)
    }

    /**
     * Imports and preparation say how far they are in a notice. From Android 13 that needs the
     * listener's permission; asked when the work starts, and never again once answered for good.
     */
    internal fun askForNotices() {
        if (android.os.Build.VERSION.SDK_INT >= 33 && !WorkNotification.allowed(this))
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 12)
    }

    /**
     * Starts (or restarts) the open story's preparation. Asked by the listener ([byListener]), it
     * also lifts the story's pause (GenerationPause): Resume, Prepare, a chapter to start from, a
     * correction or Play with nothing ready all ask for audio again. The automatic carry-on of a
     * story reopened after it was left while it got ready leaves a pause in place.
     */
    internal fun prepare(voice: String? = null, byListener: Boolean = true) {
        val bookId = book?.optString("id")?.ifEmpty { null } ?: composition.currentBookId()
        if (bookId != null && GenerationPause.paused(composition.home, bookId)) {
            if (!byListener) return
            GenerationPause.lift(composition.home, bookId)
        }
        askForNotices()
        ContextCompat.startForegroundService(
            this,
            Intent(this, PreparationService::class.java).apply {
                voice?.let { putExtra("voice", it) }
            },
        )
    }

    internal fun loadPlaylist(requestedId: String? = null, observed: JSONObject? = null): JSONArray =
        runCatching {
                val current = book ?: composition.current() ?: return JSONArray()
                val snapshot =
                    observed ?: composition.observeForUi(current.getString("id"), boundedBeforeScript = true).getJSONObject("snapshot")
                if (snapshot.optBoolean("window_refreshing")) return JSONArray()
                ReaderLibrary.playlist(current.getString("id"), snapshot, requestedId).also {
                    entries ->
                    ReaderLibrary.objects(entries).forEach {
                        composition.objectFile(it.getJSONObject("audio"))
                    }
                }
            }
            .getOrDefault(JSONArray())

    internal fun play(playlist: JSONArray, index: Int? = null) {
        val player = controller ?: return
        if (playlist.length() == 0) return
        val currentBook = book ?: return
        try {
            composition.cancelChapterRequest(currentBook.getString("id"))
        } catch (failure: Exception) {
            message = failure.message ?: "Could not save the new listening request."
            return
        }
        val snapshot = try {
            composition.windowHeadOrNull(currentBook.getString("id"))
                ?: composition.observeForUi(currentBook.getString("id"), boundedBeforeScript = true).getJSONObject("snapshot")
        } catch (failure: Exception) { message = failure.message; return }
        val (selected, positionMs) = ReaderLibrary.playbackStart(playlist, snapshot, index)
        val queueToken = UUID.randomUUID().toString()
        val items =
            ReaderLibrary.objects(playlist).mapIndexed { itemIndex, entry ->
                MediaItem.Builder()
                    .setMediaId(entry.getString("logical_id"))
                    .setUri(
                        android.net.Uri.fromFile(
                            composition.objectFile(entry.getJSONObject("audio"))
                        )
                    )
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle(
                                storyTitle(
                                    currentBook.getString("name"),
                                    currentBook.optString("title"),
                                )
                            )
                            .setArtist(
                                storyAuthor(currentBook.getString("name"), currentBook.optString("title"))
                                    ?: "Whisperbook"
                            )
                            .setExtras(
                                Bundle().apply {
                                    putString("book_id", currentBook.getString("id"))
                                    putString("queue_token", queueToken)
                                    putLong(
                                        "requested_start_frame",
                                        if (itemIndex == selected)
                                            positionMs * entry.getInt("sample_rate") / 1000
                                        else 0,
                                    )
                                    putInt("sample_rate", entry.getInt("sample_rate"))
                                    putLong("sample_frames", entry.getLong("sample_frames"))
                                    putString("take", entry.getJSONObject("take").toString())
                                    PassagePauseSources.putPause(this, entry, composition::objectFile)
                                }
                            )
                            .build()
                    )
                    .build()
            }
        player.setMediaItems(items, selected, positionMs)
        player.prepare()
        player.play()
    }

    internal fun openLibraryBook(id: String) {
        val leaving = book
        // The story already open is only shown again: nothing of its preparation is stopped.
        if (leaving?.optString("id") == id) {
            storyOpened++
            return
        }
        val leavingWasPreparing = leaving != null && preparing(leaving.getString("id"))
        stopService(Intent(this, PreparationService::class.java))
        ChapterPipeline.cancelImport(composition)
        controller?.stop()
        controller?.clearMediaItems()
        runCatching { composition.openBook(id) }
            .onSuccess {
                book = it
                storyOpened++
                message = null
                val paused = File(composition.home, PAUSED_PREPARATION)
                val resume =
                    runCatching { JSONObject(paused.readText()).getString("book_id") == id }
                        .getOrDefault(false)
                if (leavingWasPreparing && leaving != null) {
                    NativeComposition.atomic(
                        paused,
                        JSONObject().put("book_id", leaving.getString("id")).toString().toByteArray(),
                    )
                    pausedNote =
                        getString(
                            R.string.paused_preparation,
                            storyTitle(leaving.optString("name"), leaving.optString("title")),
                        )
                } else if (resume) paused.delete()
                // The story that was left while it got ready carries on where it stopped.
                if (resume) prepare(byListener = false)
            }
            .onFailure { message = it.message }
    }

    /**
     * Pauses the open story's preparation at once (GenerationPause): its chapter step and its
     * narration stop, the passage being recorded is dropped, and nothing starts again until the
     * listener asks for audio. Ready recordings stay playable.
     */
    internal fun pausePreparation() {
        val bookId = book?.optString("id")?.ifEmpty { null } ?: return
        // Shown at once; the workers stop off the main thread.
        GenerationPause.hold(composition.home, bookId)
        activityScope.launch {
            withContext(Dispatchers.IO) { runCatching { GenerationPause.pause(composition, bookId) } }
        }
    }

    /** Whether [bookId]'s narration or chapter understanding is being prepared now. */
    private fun preparing(bookId: String): Boolean {
        val status =
            runCatching { JSONObject(File(composition.home, "preparation.json").readText()) }
                .getOrNull() ?: return false
        return status.optString("state") == "preparing" &&
            status.optString("book_id") == bookId &&
            ChapterPipeline.running(this, status.optString("worker", "preparation"))
    }

    internal fun requestChapter(chapterId: String) {
        val bookId = book?.optString("id") ?: return
        controller?.pause()
        controller?.clearMediaItems()
        activityScope.launch {
            runCatching {
                    withContext(Dispatchers.IO) { composition.prioritizeChapter(bookId, chapterId) }
                }
                .onSuccess {
                    book = composition.current()
                    prepare()
                }
                .onFailure { message = it.message }
        }
    }

    internal fun cancelDocumentImport(attemptId: String) {
        activityScope.launch {
            withContext(Dispatchers.IO) {
                if (composition.cancelDocumentImport(attemptId)) {
                    // Document checks the attempt between pages. Bound the wait for other native stages.
                    withTimeoutOrNull(1500) { ChapterPipeline.awaitExit(this@MainActivity, "import") }
                    if (ChapterPipeline.running(this@MainActivity, "import"))
                        stopService(Intent(this@MainActivity, ImportService::class.java))
                }
            }
        }
    }

    internal fun retryDocumentImport(attemptId: String) {
        if (importing) return
        activityScope.launch {
            importing = true
            message = null
            runCatching {
                    withContext(Dispatchers.IO) { composition.retryDocumentImport(attemptId) }
                }
                .onSuccess {
                    book = it
                    storyOpened++
                    File(composition.home, "playlist.json").delete()
                    File(composition.home, "preparation.json").delete()
                }
                .onFailure { message = it.message }
            importing = false
        }
    }

    internal fun refreshAfterChange(bookId: String) {
        controller?.let { player ->
            if (
                player.currentMediaItemIndex >= 0 &&
                    player.currentMediaItemIndex + 1 < player.mediaItemCount
            )
                player.removeMediaItems(player.currentMediaItemIndex + 1, player.mediaItemCount)
        }
        if (book?.optString("id") == bookId) book = composition.current()
    }

    /** Leaves a chapter out of the narration, or reads it too, through the existing selection. */
    internal fun setChapterIncluded(
        chapterId: String,
        enabled: Boolean,
        snapshot: JSONObject,
        onDone: () -> Unit = {},
    ) {
        val currentBook = book ?: return
        activityScope.launch {
            runCatching {
                    withContext(Dispatchers.IO) {
                        if (WindowReader.isWindowView(snapshot)) {
                            composition.setWindowChapterIncluded(
                                currentBook.getString("id"),
                                chapterId,
                                enabled,
                            )
                            return@withContext
                        }
                        val reading =
                            snapshot.optJSONObject("reading") ?: currentBook.getJSONObject("reading")
                        val chapters = ReaderLibrary.objects(reading.optJSONArray("chapters"))
                        val fresh =
                            composition
                                .observeForUi(currentBook.getString("id"), boundedBeforeScript = true)
                                .getJSONObject("snapshot")
                        val prior = fresh.optJSONArray("chapter_selection")
                        val ids =
                            chapters
                                .map { it.getString("chapter_id") }
                                .filter {
                                    if (it == chapterId) enabled
                                    else
                                        prior == null ||
                                            (0 until prior.length()).any { n ->
                                                prior.getString(n) == it
                                            }
                                }
                        composition.commandForUi(
                            currentBook.getString("id"),
                            "set_chapter_selection",
                            JSONObject().put("chapter_ids", JSONArray(ids)),
                        )
                    }
                }
                .onSuccess {
                    refreshAfterChange(currentBook.getString("id"))
                    prepare()
                    onDone()
                }
                .onFailure { message = it.message }
        }
    }

    /** "Prepare" on a long book's prompt: adds the offered chapters to the selection, then prepares. */
    internal fun prepareNextSession(offer: ListeningSession.Offer) {
        val currentBook = book ?: return
        activityScope.launch {
            runCatching { withContext(Dispatchers.IO) { SessionPlanner.include(composition, currentBook, offer) } }
                .onSuccess {
                    refreshAfterChange(currentBook.getString("id"))
                    prepare()
                }
                .onFailure { message = it.message }
        }
    }

    private val sessionPrompts
        get() = getSharedPreferences("listening_sessions", MODE_PRIVATE)

    /** Prompts answered "Not now", by book, set and boundary. */
    internal fun dismissedSessionPrompts(): Set<String> =
        sessionPrompts.getStringSet("dismissed", emptySet()).orEmpty().toSet()

    internal fun dismissSessionPrompt(key: String): Set<String> {
        // Only the latest answers matter; a long history is not kept.
        val kept = (dismissedSessionPrompts().toList().takeLast(63) + key).toSet()
        sessionPrompts.edit { putStringSet("dismissed", kept) }
        return kept
    }

    /** Undoes one correction through the Conductor's own undo. */
    internal fun undoCorrection(correctionId: String, onDone: () -> Unit = {}) {
        val currentBook = book ?: return
        activityScope.launch {
            runCatching {
                    withContext(Dispatchers.IO) {
                        composition.commandForUi(
                            currentBook.getString("id"),
                            "undo_correction",
                            JSONObject().put("correction_id", correctionId),
                        )
                    }
                }
                .onSuccess {
                    refreshAfterChange(currentBook.getString("id"))
                    onDone()
                    prepare()
                }
                .onFailure { message = it.message }
        }
    }

    /** Gives a person of the story (or the storyteller) one of the book's voices. */
    internal fun setVoice(characterId: String, voiceName: String) {
        val currentBook = book ?: return
        activityScope.launch {
            runCatching {
                    withContext(Dispatchers.IO) {
                        composition.commandForUi(
                            currentBook.getString("id"),
                            "set_voice",
                            JSONObject()
                                .put("logical_character_id", characterId)
                                .put("voice_id", voiceName),
                        )
                    }
                }
                .onSuccess {
                    prepare(if (characterId == "narrator") voiceName else currentBook.optString("voice"))
                }
                .onFailure { message = it.message }
        }
    }

    /** Accepts an unconfirmed name as a person of the story, then makes them say this line. */
    internal fun useProposedName(
        candidateId: String,
        passage: JSONObject,
        onOutcome: (CorrectionOutcome) -> Unit,
    ) {
        val currentBook = book ?: return
        activityScope.launch {
            runCatching {
                    withContext(Dispatchers.IO) {
                        composition.acceptCharacterProposal(currentBook.getString("id"), candidateId)
                    }
                }
                .onSuccess { logicalId ->
                    saveCorrection(currentBook, passage, "speaker", logicalId, { prepare() }, onOutcome)
                }
                .onFailure { message = it.message }
        }
    }

    private val samePersonPrefs
        get() = getSharedPreferences("same_person", MODE_PRIVATE)

    /** The "Not the same" answers, kept in the app across a reload of the library. */
    internal val samePersonDeclines by lazy {
        SamePersonDeclines(
            { samePersonPrefs.getStringSet("declined", emptySet()).orEmpty().toSet() },
            { samePersonPrefs.edit { putStringSet("declined", it) } },
        )
    }

    /** The descriptions confirmed onto a named one, kept so "Not the same person" can undo them. */
    internal val samePersonConfirmed by lazy {
        SamePersonConfirmed(
            { samePersonPrefs.getStringSet("confirmed", emptySet()).orEmpty().toSet() },
            { samePersonPrefs.edit { putStringSet("confirmed", it) } },
        )
    }

    private fun candidatesSha(book: JSONObject) = book.getJSONObject("candidates").getString("sha256")

    /**
     * "Same person": the described person [description] is the named [named] (candidate ids).
     * [onDone] runs after the change, [onFailed] when it could not be made.
     */
    internal fun confirmSamePerson(
        description: String,
        named: String,
        onFailed: () -> Unit = {},
        onDone: () -> Unit = {},
    ) {
        val currentBook = book ?: return
        activityScope.launch {
            runCatching {
                    withContext(Dispatchers.IO) {
                        composition.rebindDescription(currentBook.getString("id"), description) {
                            (it[named] ?: throw IllegalArgumentException("This character is not accepted yet.")).logical
                        }
                    }
                }
                .onSuccess { own ->
                    samePersonConfirmed.confirm(
                        currentBook.getString("id"),
                        candidatesSha(currentBook),
                        description,
                        own,
                    )
                    refreshAfterChange(currentBook.getString("id"))
                    onDone()
                    prepare()
                }
                .onFailure {
                    message = it.message
                    onFailed()
                }
        }
    }

    /** "Not the same": the question about [description] is not asked again for this analysis. */
    internal fun declineSamePerson(description: String) {
        val currentBook = book ?: return
        samePersonDeclines.decline(currentBook.getString("id"), candidatesSha(currentBook), description)
    }

    /**
     * "Not the same person": binds the confirmed [description] back to the character it had, and
     * records a decline so the question is not asked again.
     */
    internal fun undoSamePerson(description: String, onFailed: () -> Unit = {}, onDone: () -> Unit = {}) {
        val currentBook = book ?: return
        val id = currentBook.getString("id")
        val sha = candidatesSha(currentBook)
        val own = samePersonConfirmed.confirmed(id, sha)[description] ?: return
        activityScope.launch {
            runCatching {
                    withContext(Dispatchers.IO) { composition.rebindDescription(id, description) { own } }
                }
                .onSuccess {
                    samePersonConfirmed.forget(id, sha, description)
                    samePersonDeclines.decline(id, sha, description)
                    refreshAfterChange(id)
                    onDone()
                    prepare()
                }
                .onFailure {
                    message = it.message
                    onFailed()
                }
        }
    }

    /**
     * Deletes a book for good after its confirmation, and gives its storage back. The open book's
     * player stops here; its preparation is stopped, and awaited, before anything is removed.
     * [onDone] runs on the main thread, after the deletion or its failure.
     */
    internal fun deleteBook(id: String, onDone: () -> Unit) {
        if (book?.optString("id") == id) {
            controller?.stop()
            controller?.clearMediaItems()
        }
        activityScope.launch {
            runCatching { withContext(Dispatchers.IO) { composition.deleteBook(id) } }
                .onSuccess { message = null }
                .onFailure { message = it.message ?: getString(R.string.delete_failed) }
            book = withContext(Dispatchers.IO) { composition.current() }
            onDone()
        }
    }

    /**
     * Runs the benchmark ([BenchmarkSession]). The open story's player is emptied first: the story
     * is closed and reopened, and its playlist is not kept.
     */
    internal fun runBenchmark(playing: Boolean) {
        BenchmarkSession.start(this, playing) {
            controller?.stop()
            controller?.clearMediaItems()
        }
    }

    /** Finishes a deletion cut short, and a store sweep put off while a worker ran. */
    internal fun sweepIfPending() {
        activityScope.launch(Dispatchers.IO) { runCatching { composition.sweepIfPending() } }
    }

    private var samplePlayer: MediaPlayer? = null

    /**
     * Plays one accepted recording as a sample of a voice. It is played beside the story's own
     * player, which is paused first, so the listening place and what counts as heard do not move.
     */
    internal fun playSample(audio: JSONObject) {
        controller?.pause()
        activityScope.launch {
            runCatching {
                    val file = withContext(Dispatchers.IO) { composition.objectFile(audio) }
                    samplePlayer?.release()
                    samplePlayer =
                        MediaPlayer().apply {
                            setAudioAttributes(
                                AudioAttributes.Builder()
                                    .setUsage(AudioAttributes.USAGE_MEDIA)
                                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                    .build()
                            )
                            setDataSource(file.path)
                            setOnCompletionListener {
                                it.release()
                                if (samplePlayer === it) samplePlayer = null
                            }
                            prepare()
                            start()
                        }
                }
                .onFailure { message = it.message }
        }
    }

    /** How a correction ended: whether the Conductor placed it, and how to undo it. */
    internal class CorrectionOutcome(
        val correctionId: String,
        /** True when the correction is attached and changed something. */
        val placed: Boolean,
        val placement: String,
        val affected: Int,
        /** True for a long book, where the count of affected passages is not reported. */
        val bounded: Boolean,
    )

    internal fun saveCorrection(
        book: JSONObject,
        passage: JSONObject,
        kind: String,
        value: String,
        afterSuccess: () -> Unit = {},
        onOutcome: (CorrectionOutcome) -> Unit = {},
    ) {
        activityScope.launch {
            val correctionId = UUID.randomUUID().toString()
            runCatching {
                    withContext(Dispatchers.IO) {
                        val observation =
                            composition
                                .observeForUi(book.getString("id"), boundedBeforeScript = true)
                                .getJSONObject("snapshot")
                                .getJSONArray("utterances")
                        val logical = if (passage.has("logical_utterance_id") &&
                            composition.windowHeadOrNull(book.getString("id"))?.optString("script_mode") == "windowed") passage else
                            (0 until observation.length())
                                .map { observation.getJSONObject(it) }
                                .firstOrNull {
                                    it.optString("script_utterance_id") ==
                                        passage.optString("utterance_id")
                                } ?: error("Prepare narration before editing this passage.")
                        val snapshot =
                            composition.observeForUi(book.getString("id"), boundedBeforeScript = true).getJSONObject("snapshot")
                        val correction =
                            JSONObject()
                                .put("correction_id", correctionId)
                                .put("logical_target_id", logical.getString("logical_utterance_id"))
                                .put("kind", kind)
                                .put("value", value)
                                .put("made_at", Instant.now().toString())
                                .put(
                                    "anchor",
                                    ReaderLibrary.anchor(composition, book, snapshot, logical),
                                )
                        composition.commandForUi(
                            book.getString("id"),
                            "correct",
                            JSONObject().put("correction", correction),
                        ).also { receipt ->
                            if (receipt.optString("view_type") == "conductor.receipt_ref")
                                receipt.put("android_correction_record", composition.windowCorrection(book.getString("id"), correctionId))
                        }
                    }
                }
                .onSuccess { receipt ->
                    refreshAfterChange(book.getString("id"))
                    val bounded = receipt.optString("view_type") == "conductor.receipt_ref"
                    val result = if (bounded) receipt.optJSONObject("android_correction_record") ?: JSONObject() else receipt.getJSONObject("result")
                    val placement =
                        result.optJSONObject("placement")?.optString("status", "unplaced")
                            ?: "unplaced"
                    val affected = result.optJSONArray("affected_utterance_ids")?.length() ?: 0
                    val placed = !(placement != "attached" || (!bounded && affected == 0))
                    if (placed) afterSuccess()
                    onOutcome(CorrectionOutcome(correctionId, placed, placement, affected, bounded))
                }
                .onFailure { message = it.message }
        }
    }

    override fun onDestroy() {
        samplePlayer?.release()
        controller?.release()
        activityScope.cancel()
        super.onDestroy()
    }

    companion object {
        /** A worker's notice names the book it works on; tapping it opens that book. */
        const val EXTRA_BOOK_ID = "book_id"
        /** The story whose preparation stopped when another was opened; it resumes on its return. */
        const val PAUSED_PREPARATION = "paused-preparation.json"
        const val SAMPLE_EN =
            "Chapter 1\n\nThe window stood open to the garden. Morning light moved across the table.\n\nAlice set down her cup. ‘Shall we walk to the sea?’ she asked.\n\nChapter 2\n\nThe path was quiet, and the day had only just begun."
        const val SAMPLE_FR =
            "Chapitre 1\n\nLa fenêtre était ouverte sur le jardin. La lumière du matin traversait la table.\n\nAlice posa sa tasse. « Allons-nous jusqu’à la mer ? » demanda-t-elle.\n\nChapitre 2\n\nLe chemin était calme, et la journée commençait à peine."
    }
}
