package com.whisperbook.modular

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.media3.common.*
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import java.io.File
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

private val Paper = Color(0xFFFAF7F0)
private val Ink = Color(0xFF272E2B)
private val Muted = Color(0xFF5F6861)
private val Accent = Color(0xFF34665B)
private val Tint = Color(0xFFE1ECE5)
private val Hairline = Color(0xFFD8DCD3)

class MainActivity : ComponentActivity() {
    private lateinit var composition: NativeComposition
    private val activityScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var book by mutableStateOf<JSONObject?>(null)
    private var message by mutableStateOf<String?>(null)
    private var importing by mutableStateOf(false)
    private var language by mutableStateOf("en")
    private var controller by mutableStateOf<MediaController?>(null)
    private var library by mutableStateOf(false)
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

    private fun startModelSetup(module: String, uri: String? = null) {
        ContextCompat.startForegroundService(
            this,
            Intent(this, ModelSetupService::class.java).putExtra("module", module).apply {
                uri?.let { putExtra("uri", it) }
            },
        )
    }

    private var nextImportOffload by mutableStateOf<OffloadTarget?>(null)
    private val importDocument =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null)
                activityScope.launch {
                    importing = true
                    val offload = nextImportOffload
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
                                composition.importOnWorker(name, bytes, type, language, offload)
                            }
                        }
                        .onSuccess {
                            book = it
                            library = false
                            nextImportOffload = null
                            File(composition.home, "playlist.json").delete()
                            File(composition.home, "preparation.json").delete()
                        }
                        .onFailure {
                            message = it.message ?: "Import failed. Choose a UTF-8 text file."
                        }
                    importing = false
                }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        composition = NativeComposition(this)
        book = runCatching { composition.current() }.getOrNull()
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
        setContent {
            MaterialTheme(
                colorScheme =
                    lightColorScheme(
                        primary = Accent,
                        onPrimary = Paper,
                        background = Paper,
                        onBackground = Ink,
                        surface = Paper,
                        onSurface = Ink,
                        surfaceVariant = Tint,
                        onSurfaceVariant = Muted,
                        outline = Hairline,
                    ),
                typography =
                    Typography(
                        bodyLarge =
                            MaterialTheme.typography.bodyLarge.copy(
                                fontSize = 19.sp,
                                lineHeight = 31.sp,
                            )
                    ),
            ) {
                Reader()
            }
        }
    }

    private fun prepare(voice: String? = null) {
        if (android.os.Build.VERSION.SDK_INT >= 33)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 12)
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

    private fun play(playlist: JSONArray, index: Int? = null) {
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
                            .setTitle(currentBook.getString("name"))
                            .setArtist("Whisperbook")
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

    private fun openLibraryBook(id: String) {
        stopService(Intent(this, PreparationService::class.java))
        ChapterPipeline.cancelImport(composition)
        controller?.stop()
        controller?.clearMediaItems()
        runCatching { composition.openBook(id) }
            .onSuccess {
                book = it
                library = false
                message = null
            }
            .onFailure { message = it.message }
    }

    private fun requestChapter(chapterId: String) {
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

    private fun cancelDocumentImport(attemptId: String) {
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

    private fun retryDocumentImport(attemptId: String) {
        if (importing) return
        activityScope.launch {
            importing = true
            message = null
            runCatching {
                    withContext(Dispatchers.IO) { composition.retryDocumentImport(attemptId) }
                }
                .onSuccess {
                    book = it
                    library = false
                    File(composition.home, "playlist.json").delete()
                    File(composition.home, "preparation.json").delete()
                }
                .onFailure { message = it.message }
            importing = false
        }
    }

    @Composable
    private fun DocumentImportProgress(status: JSONObject) {
        val state = status.optString("state")
        if (state !in setOf("queued", "preparing", "error", "cancelled")) return
        val active = state in setOf("queued", "preparing")
        val attempt = status.getString("attempt_id")
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                status.optString("name"),
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                status.optString("message", "Starting local import"),
                fontSize = 14.sp,
                color = Muted,
            )
            if (active) {
                val pages =
                    status.optString("phase") == "document.extract" &&
                        status.optString("media_type") == "application/pdf" && status.optLong("total") > 0
                if (pages) {
                    val total = status.getLong("total")
                    val done = status.optLong("done").coerceIn(0, total)
                    Text("Pages $done of $total", fontSize = 14.sp, color = Muted)
                    LinearProgressIndicator(
                        progress = { done.toFloat() / total },
                        modifier = Modifier.fillMaxWidth(),
                        color = Accent,
                        trackColor = Tint,
                    )
                } else
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth(),
                        color = Accent,
                        trackColor = Tint,
                    )
                Text(
                    "Reading and narration become available after the complete text is prepared.",
                    fontSize = 13.sp,
                    color = Muted,
                )
                TextButton(onClick = { cancelDocumentImport(attempt) }) { Text("Cancel import") }
            } else if (status.optBoolean("retry_available"))
                TextButton(onClick = { retryDocumentImport(attempt) }, enabled = !importing) {
                    Text("Retry import")
                }
        }
    }

    private fun refreshAfterChange(bookId: String) {
        controller?.let { player ->
            if (
                player.currentMediaItemIndex >= 0 &&
                    player.currentMediaItemIndex + 1 < player.mediaItemCount
            )
                player.removeMediaItems(player.currentMediaItemIndex + 1, player.mediaItemCount)
        }
        if (book?.optString("id") == bookId) book = composition.current()
    }

    @OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
    @Composable
    private fun Reader() {
        val readerList = rememberLazyListState()
        var status by remember { mutableStateOf(JSONObject()) }
        var documentImport by remember { mutableStateOf(JSONObject()) }
        var playlist by remember { mutableStateOf(JSONArray()) }
        var playing by remember { mutableStateOf(false) }
        var currentId by remember { mutableStateOf("") }
        var selectedPassage by remember { mutableStateOf<JSONObject?>(null) }
        var voiceMenu by remember { mutableStateOf(false) }
        var modelsPanel by remember { mutableStateOf(false) }
        var companionPanel by remember { mutableStateOf(false) }
        var linkDialog by remember { mutableStateOf(false) }
        var address by remember { mutableStateOf("") }
        var snapshot by remember { mutableStateOf(JSONObject()) }
        var selectedCharacter by remember { mutableStateOf("narrator") }
        var savedBooks by remember { mutableStateOf(emptyList<JSONObject>()) }
        var showArchived by remember { mutableStateOf(false) }
        var storageBytes by remember { mutableLongStateOf(0) }
        var contents by remember { mutableStateOf(false) }
        var windowCursor by remember(book?.optString("id")) { mutableStateOf<JSONObject?>(null) }
        var windowCollection by remember(book?.optString("id")) { mutableStateOf("utterances") }
        var chapterCursor by remember(book?.optString("id")) { mutableStateOf<JSONObject?>(null) }
        var auxiliaryCursor by remember(book?.optString("id")) { mutableStateOf<JSONObject?>(null) }
        var correctionHistory by remember { mutableStateOf(false) }
        var editPassage by remember { mutableStateOf<JSONObject?>(null) }
        var editedText by remember { mutableStateOf("") }
        var showAllCharacters by remember(book?.optString("id")) { mutableStateOf(false) }
        var revealCharacters by remember { mutableStateOf(false) }
        var archiveCandidate by remember { mutableStateOf<JSONObject?>(null) }
        LaunchedEffect(library, book?.optString("id"), showArchived) {
            withContext(Dispatchers.IO) {
                savedBooks = composition.bookSummaries(showArchived)
                storageBytes = composition.storageBytes()
            }
        }
        LaunchedEffect(book?.optString("id")) {
            var metadataStamp = composition.bookFile.lastModified()
            val readerPolling = UiReaderPolling(composition)
            while (true) {
                withContext(Dispatchers.IO) {
                    documentImport = composition.latestDocumentImport() ?: JSONObject()
                    status =
                        runCatching {
                                JSONObject(File(composition.home, "preparation.json").readText())
                            }
                            .getOrDefault(JSONObject())
                    if (
                        status.optString("state") == "preparing" &&
                            System.currentTimeMillis() - status.optLong("updated_at") > 4000
                    ) {
                        val running =
                            getSystemService(android.app.ActivityManager::class.java)
                                .runningAppProcesses
                                .orEmpty()
                                .any {
                                    it.processName ==
                                        "$packageName:${status.optString("worker", "preparation")}"
                                }
                        if (!running)
                            status =
                                JSONObject(status.toString())
                                    .put("state", "error")
                                    .put(
                                        "message",
                                        "Preparation was interrupted. Your ready passages are saved; try again to continue.",
                                    )
                    }
                    val observed =
                        runCatching {
                                book?.getString("id")?.let {
                                    readerPolling.read(it, snapshot, windowCursor = windowCursor, windowCollection = windowCollection,
                                        chapterCursor = chapterCursor, auxiliaryCursor = auxiliaryCursor,
                                        auxiliaryCollection = if (voiceMenu || selectedPassage != null) "characters" else if (correctionHistory) "corrections" else null,
                                        preparation = status, sounding = playing, readingRef = book?.optJSONObject("reading_ref"))
                                } ?: JSONObject()
                            }
                            .onFailure {
                                if (it !is WindowReader.RevisionChanged) {
                                    message = it.message ?: "This part could not be opened. Try again."
                                    if (windowCollection == "reading_blocks") { windowCollection = "utterances"; windowCursor = null }
                                }
                            }
                            .getOrElse { failure ->
                                if (failure is WindowReader.RevisionChanged && WindowReader.isWindowView(snapshot) &&
                                    snapshot.getJSONObject("window_head").getString("book_id") == book?.optString("id"))
                                    JSONObject().apply { snapshot.keys().forEach { put(it, snapshot.get(it)) } }.put("window_refreshing", true)
                                else JSONObject()
                            }
                    playlist = loadPlaylist(observed = observed)
                    snapshot = observed
                    if (observed.optBoolean("window_characters_reset")) auxiliaryCursor = null
                    val updatedStamp = composition.bookFile.lastModified()
                    if (updatedStamp != metadataStamp) {
                        metadataStamp = updatedStamp
                        composition.current()
                            ?.takeIf { it.optString("id") == book?.optString("id") }
                            ?.let { book = it }
                    }
                }
                playing = controller?.isPlaying == true
                currentId = controller?.currentMediaItem?.mediaId.orEmpty()
                delay(500)
            }
        }
        val currentBook = book
        val acceptedUtterances = snapshot.optJSONArray("utterances") ?: JSONArray()
        val hasCurrentPlayback =
            (0 until acceptedUtterances.length()).any {
                acceptedUtterances.getJSONObject(it).getString("logical_utterance_id") == currentId
            } && (controller?.mediaItemCount ?: 0) > 0
        val passages = remember(currentBook?.optJSONObject("reading_ref")?.optString("sha256"), snapshot.optLong("revision"),
            snapshot.optString("window_collection"), snapshot.optLong("window_offset"), snapshot.optLong("window_text_offset")) {
            if (currentBook == null) JSONArray()
            else ReaderLibrary.readingPassages(currentBook, snapshot)
        }
        LaunchedEffect(currentId, playing) {
            if (playing && !library) {
                val at =
                    ReaderLibrary.objects(passages).indexOfFirst {
                        it.optString("logical_utterance_id") == currentId
                    }
                val headers =
                    1 +
                        (if (status.optString("state") in setOf("preparing", "error")) 1 else 0) +
                        (if (message != null) 1 else 0)
                if (at >= 0) readerList.animateScrollToItem(at + headers)
            }
        }
        Scaffold(
            containerColor = Paper,
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            if (currentBook == null || library) "Whisperbook" else "Reader",
                            fontSize = 20.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    },
                    navigationIcon = {
                        if (currentBook != null && !library)
                            IconButton(onClick = { library = true }) {
                                Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Open library")
                            }
                    },
                    actions = {
                        IconButton(onClick = { modelsPanel = true }) {
                            Icon(Icons.Rounded.DownloadForOffline, "Offline model setup")
                        }
                        if (currentBook != null && !library) {
                            IconButton(onClick = { contents = true }) {
                                Icon(Icons.Rounded.List, "Contents and cleanup")
                            }
                        }
                        if (currentBook != null && !library)
                            IconButton(onClick = { voiceMenu = true }) {
                                Icon(Icons.Rounded.RecordVoiceOver, "Choose reading voice")
                            }
                        else
                            IconButton(onClick = { companionPanel = true }) {
                                Icon(Icons.Rounded.Computer, "Companion preparation settings")
                            }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Paper),
                )
            },
            bottomBar = {
                if (currentBook != null && !library) {
                    Surface(color = Paper, tonalElevation = 0.dp) {
                        Column(Modifier.navigationBarsPadding()) {
                            HorizontalDivider(color = Hairline)
                            Row(
                                Modifier.fillMaxWidth()
                                    .padding(horizontal = 24.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        if (playing) "Listening"
                                        else if (
                                            controller?.playWhenReady == true &&
                                                status.optString("state") == "preparing"
                                        )
                                            "Waiting for the next passage"
                                        else if (playlist.length() > 0) "Ready to listen"
                                        else "Read at your own pace",
                                        fontWeight = FontWeight.SemiBold,
                                        fontSize = 15.sp,
                                    )
                                    Text(
                                        if (status.optString("state") == "preparing")
                                            status.optString("message")
                                        else if (playlist.length() > 0)
                                            "${snapshot.optInt("contiguous_ready_utterances",playlist.length())} passages ready ahead"
                                        else "Prepare audio when you’re ready",
                                        fontSize = 13.sp,
                                        color = Muted,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                FilledIconButton(
                                    onClick = {
                                        if (playing) controller?.pause()
                                        else if (
                                            hasCurrentPlayback &&
                                                (controller?.playbackState != Player.STATE_ENDED ||
                                                    status.optString("state") == "preparing")
                                        )
                                            controller?.play()
                                        else if (playlist.length() > 0) play(playlist)
                                        else prepare()
                                    },
                                    enabled = playing || (!snapshot.optBoolean("window_refreshing") && (
                                        status.optString("state") != "preparing" ||
                                            playlist.length() > 0 ||
                                            hasCurrentPlayback)),
                                    modifier = Modifier.size(56.dp),
                                    shape = RoundedCornerShape(18.dp),
                                ) {
                                    Icon(
                                        if (playing) Icons.Rounded.Pause
                                        else if (playlist.length() > 0 || hasCurrentPlayback)
                                            Icons.Rounded.PlayArrow
                                        else Icons.Rounded.Headphones,
                                        if (playing) "Pause narration"
                                        else if (playlist.length() > 0 || hasCurrentPlayback)
                                            "Play narration"
                                        else "Prepare narration",
                                        modifier = Modifier.size(28.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            },
        ) { padding ->
            if (currentBook == null || library) {
                Column(
                    Modifier.fillMaxSize()
                        .padding(padding)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 28.dp, vertical = 32.dp),
                    verticalArrangement = Arrangement.spacedBy(24.dp),
                ) {
                    Text(
                        "A quiet place\nfor your books.",
                        fontSize = 36.sp,
                        lineHeight = 43.sp,
                        fontWeight = FontWeight.Medium,
                        letterSpacing = (-1).sp,
                    )
                    Text(
                        "Bring a text. Read it, then listen in your own time.",
                        fontSize = 18.sp,
                        lineHeight = 28.sp,
                        color = Muted,
                    )
                    TextButton(onClick = { showArchived = !showArchived }) {
                        Text(if (showArchived) "Hide archived books" else "Show archived books")
                    }
                    if (savedBooks.isNotEmpty()) {
                        HorizontalDivider(color = Hairline)
                        savedBooks.forEach { saved ->
                            ListItem(
                                headlineContent = {
                                    Text(
                                        saved.getString("name"),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                supportingContent = {
                                    Text(
                                        if (saved.optBoolean("archived"))
                                            "Archived · tap to restore"
                                        else if (
                                            saved.optString("id") == currentBook?.optString("id")
                                        )
                                            "Continue reading"
                                        else "Open saved book"
                                    )
                                },
                                leadingContent = { Icon(Icons.Rounded.MenuBook, null) },
                                trailingContent = {
                                    if (!saved.optBoolean("archived"))
                                        IconButton(onClick = { archiveCandidate = saved }) {
                                            Icon(
                                                Icons.Rounded.Archive,
                                                "Archive ${saved.getString("name")}",
                                            )
                                        }
                                },
                                modifier =
                                    Modifier.clickable {
                                        if (saved.optBoolean("archived"))
                                            composition.restoreBook(saved.getString("id"))
                                        openLibraryBook(saved.getString("id"))
                                    },
                                colors = ListItemDefaults.colors(containerColor = Paper),
                            )
                        }
                    }
                    Text(
                        "Local storage: ${android.text.format.Formatter.formatFileSize(this@MainActivity, storageBytes)} · books, recordings and model packs",
                        fontSize = 13.sp,
                        color = Muted,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("en" to "English", "fr" to "Français").forEach { (code, label) ->
                            FilterChip(
                                selected = language == code,
                                onClick = { language = code },
                                label = { Text(label) },
                            )
                        }
                    }
                    Button(
                        onClick = {
                            importDocument.launch(
                                arrayOf("text/plain", "application/epub+zip", "application/pdf")
                            )
                        },
                        enabled = !importing,
                        modifier = Modifier.fillMaxWidth().height(56.dp),
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        if (importing) {
                            CircularProgressIndicator(
                                Modifier.size(20.dp),
                                color = Paper,
                                strokeWidth = 2.dp,
                            )
                            Spacer(Modifier.width(12.dp))
                        }
                        Text(
                            if (importing) "Opening your book…" else "Import a book",
                            fontSize = 16.sp,
                        )
                    }
                    DocumentImportProgress(documentImport)
                    nextImportOffload?.let { target ->
                        Text(
                            if (ModelPacks(this@MainActivity).selected("cast"))
                                "Next import: document cleanup goes to ${target.endpoint} · book ${target.remoteBookId}. Neural character understanding and narration stay on this phone."
                            else
                                "Next import: document cleanup and structural speaker proposals go to ${target.endpoint} · book ${target.remoteBookId}. Narration stays on this phone.",
                            fontSize = 14.sp,
                            lineHeight = 22.sp,
                            color = Muted,
                        )
                        TextButton(onClick = { nextImportOffload = null }) {
                            Text("Keep this import on the phone")
                        }
                    }
                    TextButton(onClick = { linkDialog = true }, enabled = !importing) {
                        Text("Import from a link")
                    }
                    Text(
                        "Text, EPUB & text-based PDF · English & French\nYour books stay on this device.",
                        fontSize = 14.sp,
                        lineHeight = 22.sp,
                        color = Muted,
                    )
                    if (BuildConfig.DEBUG)
                        TextButton(
                            onClick = {
                                activityScope.launch {
                                    importing = true
                                    stopService(
                                        Intent(this@MainActivity, PreparationService::class.java)
                                    )
                                    controller?.stop()
                                    runCatching {
                                            withContext(Dispatchers.IO) {
                                                composition.importOnWorker(
                                                    if (language == "fr") "La fenêtre ouverte"
                                                    else "The open window",
                                                    (if (language == "fr") SAMPLE_FR else SAMPLE_EN)
                                                        .toByteArray(),
                                                    "text/plain",
                                                    language,
                                                )
                                            }
                                        }
                                        .onSuccess {
                                            book = it
                                            library = false
                                            File(composition.home, "playlist.json").delete()
                                            File(composition.home, "preparation.json").delete()
                                        }
                                        .onFailure { message = it.message }
                                    importing = false
                                }
                            },
                            enabled = !importing,
                        ) {
                            Text("Open a short sample")
                        }
                    message?.let { ErrorNote(it) }
                }
            } else {
                LazyColumn(
                    Modifier.fillMaxSize().padding(padding),
                    state = readerList,
                    contentPadding =
                        PaddingValues(start = 28.dp, end = 28.dp, top = 24.dp, bottom = 40.dp),
                    verticalArrangement = Arrangement.spacedBy(24.dp),
                ) {
                    item {
                        Text(
                            currentBook.getString("name").removeSuffix(".txt"),
                            fontSize = 30.sp,
                            lineHeight = 37.sp,
                            fontWeight = FontWeight.Medium,
                            letterSpacing = (-0.5).sp,
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            if (currentBook.optString("language") == "fr") "French · On this device"
                            else "English · On this device",
                            fontSize = 13.sp,
                            color = Muted,
                        )
                        VoiceRouting.legacyFrenchWarning(
                                currentBook.getString("language"),
                                snapshot.optJSONObject("profile")?.optString("profile_id").orEmpty(),
                            )
                            ?.let {
                                Spacer(Modifier.height(16.dp))
                                ErrorNote(it)
                            }
                        Spacer(Modifier.height(24.dp))
                        HorizontalDivider(color = Hairline)
                        if (WindowReader.isWindowView(snapshot)) {
                            Spacer(Modifier.height(12.dp))
                            Text("Long books open one part at a time. Ready audio stays saved as preparation continues.", fontSize = 13.sp, color = Muted)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = { windowCollection = "utterances"; windowCursor = null }) { Text("Current narration") }
                                TextButton(onClick = { windowCollection = "reading_blocks"; windowCursor = null }) { Text("Reading text") }
                                val next = snapshot.optJSONObject(if (windowCollection == "reading_blocks") "window_text_next_cursor" else "window_next_cursor")
                                if (next != null) TextButton(onClick = { windowCursor = next }) { Text("Next part") }
                            }
                        }
                    }
                    if (documentImport.optString("state") in setOf("queued", "preparing", "error", "cancelled"))
                        item { DocumentImportProgress(documentImport) }
                    if (status.optString("state") == "preparing")
                        item {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(status.optString("message"), fontSize = 14.sp, color = Muted)
                                LinearProgressIndicator(
                                    progress = {
                                        if (status.optInt("total") > 0)
                                            status.optInt("ready").toFloat() /
                                                status.optInt("total")
                                        else 0f
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                    color = Accent,
                                    trackColor = Tint,
                                )
                            }
                        }
                    if (status.optString("state") == "error")
                        item {
                            ErrorNote(status.optString("message"))
                            TextButton(onClick = { prepare() }) { Text("Try preparing again") }
                        }
                    message?.let { item { ErrorNote(it) } }
                    itemsIndexed(
                        (0 until passages.length()).map { passages.getJSONObject(it) },
                        key = { _, passage ->
                            passage.optString("utterance_id", passage.optString("block_id"))
                        },
                    ) { index, passage ->
                        val text = passage.getString("text")
                        val logicalId = passage.optString("logical_utterance_id")
                        val ready =
                            !snapshot.optBoolean("window_refreshing") && passage.optJSONObject("adopted_take") != null &&
                                passage.optBoolean("included", true)
                        val active = logicalId.isNotEmpty() && logicalId == currentId
                        if (passage.optBoolean("analysis_pending"))
                            Text(
                                "Preparation pending · tap to start this chapter",
                                fontSize = 13.sp,
                                color = Muted,
                            )
                        if (passage.has("included") && !passage.optBoolean("included", true))
                            Text(
                                "Skipped for narration · hold to read this passage",
                                fontSize = 13.sp,
                                color = Muted,
                            )
                        Text(
                            text,
                            fontSize = 21.sp,
                            lineHeight = 34.sp,
                            fontFamily = FontFamily.Serif,
                            color = Ink,
                            modifier =
                                Modifier.fillMaxWidth()
                                    .background(
                                        if (active) Tint else Color.Transparent,
                                        RoundedCornerShape(8.dp),
                                    )
                                    .combinedClickable(
                                        onClick = {
                                            if (passage.optBoolean("analysis_pending"))
                                                requestChapter(passage.getString("chapter_id"))
                                            else if (ready) play(loadPlaylist(logicalId, observed = snapshot), 0)
                                            else if (logicalId.isEmpty())
                                                message =
                                                    "This preserved text has no narration span in this book’s pinned analysis. It remains readable here."
                                            else if (currentBook.has("script"))
                                                selectedPassage = passage
                                        },
                                        onLongClick = {
                                            if (passage.optBoolean("analysis_pending"))
                                                requestChapter(passage.getString("chapter_id"))
                                            else if (logicalId.isNotEmpty())
                                                selectedPassage = passage
                                            else voiceMenu = true
                                        },
                                    )
                                    .padding(vertical = 4.dp),
                        )
                    }
                }
            }
        }
        if (linkDialog)
            AlertDialog(
                onDismissRequest = { if (!importing) linkDialog = false },
                containerColor = Paper,
                title = { Text("Import from a link") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            "The page is downloaded once. Reading and narration stay on this device."
                        )
                        OutlinedTextField(
                            value = address,
                            onValueChange = { address = it },
                            label = { Text("HTTPS link") },
                            singleLine = true,
                            enabled = !importing,
                        )
                    }
                },
                confirmButton = {
                    TextButton(
                        enabled = !importing && address.startsWith("https://"),
                        onClick = {
                            importing = true
                            val offload = nextImportOffload
                            message = null
                            stopService(Intent(this@MainActivity, PreparationService::class.java))
                            controller?.stop()
                            activityScope.launch {
                                runCatching {
                                        withContext(Dispatchers.IO) {
                                            val captured = UrlCapture.fetch(address)
                                            composition.importOnWorker(
                                                captured.name,
                                                captured.bytes,
                                                captured.mediaType,
                                                language,
                                                offload,
                                            )
                                        }
                                    }
                                    .onSuccess {
                                        book = it
                                        library = false
                                        nextImportOffload = null
                                        linkDialog = false
                                        File(composition.home, "playlist.json").delete()
                                        File(composition.home, "preparation.json").delete()
                                    }
                                    .onFailure {
                                        message = it.message
                                        linkDialog = false
                                    }
                                importing = false
                            }
                        },
                    ) {
                        Text(if (importing) "Opening page…" else "Import page")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { linkDialog = false }, enabled = !importing) {
                        Text("Cancel")
                    }
                },
            )
        if (contents && currentBook != null) {
            val reading = snapshot.optJSONObject("reading") ?: currentBook.getJSONObject("reading")
            val chapters = ReaderLibrary.objects(reading.optJSONArray("chapters"))
            val selected = snapshot.optJSONArray("chapter_selection")
            AlertDialog(
                onDismissRequest = { contents = false },
                containerColor = Paper,
                title = { Text("Contents and cleanup") },
                text = {
                    Column(
                        Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            "Choose chapters for narration. Your reading text stays available.",
                            color = Muted,
                        )
                        chapters.forEach { chapter ->
                            val id = chapter.getString("chapter_id")
                            val included =
                                selected == null ||
                                    (0 until selected.length()).any { selected.getString(it) == id }
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(
                                    checked = included,
                                    onCheckedChange = { enabled ->
                                        activityScope.launch {
                                            runCatching {
                                                    withContext(Dispatchers.IO) {
                                                        if (WindowReader.isWindowView(snapshot)) {
                                                            composition.setWindowChapterIncluded(currentBook.getString("id"), id, enabled)
                                                            return@withContext
                                                        }
                                                        val fresh =
                                                            composition
                                                                .observeForUi(
                                                                    currentBook.getString("id"), boundedBeforeScript = true
                                                                )
                                                                .getJSONObject("snapshot")
                                                        val prior =
                                                            fresh.optJSONArray("chapter_selection")
                                                        val ids =
                                                            chapters
                                                                .map { it.getString("chapter_id") }
                                                                .filter {
                                                                    if (it == id) enabled
                                                                    else
                                                                        prior == null ||
                                                                            (0 until prior.length())
                                                                                .any { n ->
                                                                                    prior.getString(
                                                                                        n
                                                                                    ) == it
                                                                                }
                                                                }
                                                        composition.commandForUi(
                                                            currentBook.getString("id"),
                                                            "set_chapter_selection",
                                                            JSONObject()
                                                                .put("chapter_ids", JSONArray(ids)),
                                                        )
                                                    }
                                                }
                                                .onSuccess {
                                                    refreshAfterChange(currentBook.getString("id"))
                                                    prepare()
                                                }
                                                .onFailure { message = it.message }
                                        }
                                    },
                                )
                                Text(chapter.optString("title", id), Modifier.weight(1f))
                                TextButton(
                                    onClick = {
                                        requestChapter(id)
                                        contents = false
                                    }
                                ) {
                                    Text("Start here")
                                }
                            }
                        }
                        if (WindowReader.isWindowView(snapshot)) {
                            Row {
                                TextButton(onClick = { chapterCursor = null }) { Text("First chapters") }
                                snapshot.optJSONObject("window_chapters_next_cursor")?.let { next ->
                                    TextButton(onClick = { chapterCursor = next }) { Text("More chapters") }
                                }
                            }
                        }
                        HorizontalDivider(color = Hairline)
                        TextButton(
                            onClick = {
                                contents = false
                                correctionHistory = true
                            }
                        ) {
                            Text("Review corrections and undo")
                        }
                        Text("Original cleanup review", fontWeight = FontWeight.SemiBold)
                        Text(
                            "Original text remains preserved. Touch and hold a skipped passage in the reader to read it aloud or edit it. Excluded page furniture is shown below for review.",
                            fontSize = 14.sp,
                            color = Muted,
                        )
                        val originalBlocks =
                            ReaderLibrary.objects(
                                (snapshot.optJSONObject("reading") ?: currentBook.getJSONObject("reading")).optJSONArray("blocks")
                            )
                        originalBlocks
                            .filter {
                                it.optString("role") !in setOf("narration", "dialogue", "heading")
                            }
                            .forEach { block ->
                                Text(
                                    block.optString("role").replace('_', ' '),
                                    fontSize = 12.sp,
                                    color = Muted,
                                )
                                Text(block.getString("text"), fontSize = 15.sp)
                            }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { contents = false }) { Text("Close contents") }
                },
            )
        }
        if (correctionHistory && currentBook != null)
            AlertDialog(
                onDismissRequest = { correctionHistory = false },
                containerColor = Paper,
                title = { Text("Corrections") },
                text = {
                    Column(
                        Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        val records =
                            ReaderLibrary.objects(snapshot.optJSONArray("corrections")).asReversed()
                        if (WindowReader.isWindowView(snapshot)) Row {
                            TextButton(onClick = { auxiliaryCursor = null }) { Text("First corrections") }
                            snapshot.optJSONObject("window_corrections_next_cursor")?.let { next ->
                                TextButton(onClick = { auxiliaryCursor = next }) { Text("More corrections") }
                            }
                        }
                        if (records.isEmpty())
                            Text("No corrections yet. Touch and hold a passage to edit it.")
                        records.forEach { record ->
                            val correction = record.getJSONObject("correction")
                            val active = record.optBoolean("active", true)
                            val placement =
                                record.optJSONObject("placement")?.optString("status", "unplaced")
                                    ?: "unplaced"
                            Text(
                                "${correction.getString("kind").replaceFirstChar { it.uppercase() }} · ${if (!active) "undone" else placement}",
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                correction.getJSONObject("anchor").getString("quote"),
                                fontSize = 14.sp,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (correction.getString("kind") == "text")
                                Text("→ ${correction.getString("value")}", fontSize = 14.sp)
                            if (active)
                                TextButton(
                                    onClick = {
                                        activityScope.launch {
                                            runCatching {
                                                    withContext(Dispatchers.IO) {
                                                        composition.commandForUi(
                                                            currentBook.getString("id"),
                                                            "undo_correction",
                                                            JSONObject()
                                                                .put(
                                                                    "correction_id",
                                                                    correction.getString(
                                                                        "correction_id"
                                                                    ),
                                                                ),
                                                        )
                                                    }
                                                }
                                                .onSuccess {
                                                    refreshAfterChange(currentBook.getString("id"))
                                                    message = "Correction undone."
                                                    prepare()
                                                }
                                                .onFailure { message = it.message }
                                        }
                                    }
                                ) {
                                    Text("Undo correction")
                                }
                            HorizontalDivider(color = Hairline)
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { correctionHistory = false }) {
                        Text("Close corrections")
                    }
                },
            )
        if (editPassage != null && currentBook != null)
            AlertDialog(
                onDismissRequest = { editPassage = null },
                containerColor = Paper,
                title = { Text("Edit reading text") },
                text = {
                    OutlinedTextField(
                        value = editedText,
                        onValueChange = { editedText = it },
                        label = { Text("Text for this passage") },
                        minLines = 3,
                        maxLines = 8,
                    )
                },
                confirmButton = {
                    TextButton(
                        enabled = editedText.isNotBlank(),
                        onClick = {
                            saveCorrection(currentBook, editPassage!!, "text", editedText) {
                                prepare()
                            }
                            editPassage = null
                        },
                    ) {
                        Text("Save correction")
                    }
                },
                dismissButton = { TextButton(onClick = { editPassage = null }) { Text("Cancel") } },
            )
        if (revealCharacters)
            AlertDialog(
                onDismissRequest = { revealCharacters = false },
                containerColor = Paper,
                title = { Text("Reveal all proposed characters?") },
                text = {
                    Text(
                        "This includes names from chapters you have not reached. Speaker proposals may need correction."
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            showAllCharacters = true
                            revealCharacters = false
                        }
                    ) {
                        Text("Reveal characters")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { revealCharacters = false }) { Text("Keep names hidden") }
                },
            )
        archiveCandidate?.let { saved ->
            AlertDialog(
                onDismissRequest = { archiveCandidate = null },
                containerColor = Paper,
                title = { Text("Archive this book?") },
                text = {
                    Text(
                        "It will leave your library. Sources, recordings and corrections remain on this device; archiving does not reclaim storage."
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            if (book?.optString("id") == saved.getString("id")) {
                                stopService(
                                    Intent(this@MainActivity, PreparationService::class.java)
                                )
                                controller?.stop()
                                controller?.clearMediaItems()
                            }
                            composition.archiveBook(saved.getString("id"))
                            book = composition.current()
                            savedBooks = composition.bookSummaries(showArchived)
                            archiveCandidate = null
                            library = true
                        }
                    ) {
                        Text("Archive book")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { archiveCandidate = null }) { Text("Keep book") }
                },
            )
        }
        if (modelsPanel)
            ModelPanel(
                ModelPacks(this),
                onDismiss = { modelsPanel = false },
                onDownload = { startModelSetup(it) },
                onImport = { module ->
                    modelImportModule = module
                    importModelPack.launch(arrayOf("*/*"))
                },
            )
        if (companionPanel)
            CompanionPanel(
                CompanionClient(this),
                localNeuralCast = ModelPacks(this).selected("cast"),
                onDismiss = { companionPanel = false },
                onSelect = { nextImportOffload = it },
            )
        if (voiceMenu || selectedPassage != null)
            ModalBottomSheet(
                onDismissRequest = {
                    voiceMenu = false
                    selectedPassage = null
                },
                containerColor = Paper,
            ) {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 28.dp).padding(bottom = 32.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Text(
                        if (selectedPassage != null) "Edit passage" else "Reading voices",
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    val characters =
                        ReaderLibrary.visibleCharacters(
                            snapshot,
                            showAllCharacters,
                            selectedPassage?.optString("logical_utterance_id"),
                        )
                    if (WindowReader.isWindowView(snapshot)) Row {
                        TextButton(onClick = { auxiliaryCursor = null }) { Text("First characters") }
                        snapshot.optJSONObject("window_characters_next_cursor")?.let { next ->
                            TextButton(onClick = { auxiliaryCursor = next }) { Text("More characters") }
                        }
                    }
                    if (selectedPassage == null) {
                        Text("Choose a character, then a voice", fontSize = 14.sp, color = Muted)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            FilterChip(
                                selected = selectedCharacter == "narrator",
                                onClick = { selectedCharacter = "narrator" },
                                label = { Text("Narrator") },
                            )
                            characters.forEach { (id, character) ->
                                FilterChip(
                                    selected = selectedCharacter == id,
                                    onClick = { selectedCharacter = id },
                                    label = {
                                        Text(ReaderLibrary.characterLabel(snapshot, id, character))
                                    },
                                )
                            }
                        }
                    }
                    selectedPassage?.let {
                        Text(
                            it.getString("text"),
                            fontSize = 16.sp,
                            lineHeight = 24.sp,
                            color = Muted,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (!showAllCharacters)
                        TextButton(onClick = { revealCharacters = true }) {
                            Text(if (WindowReader.isWindowView(snapshot)) "Show characters in this part…" else "Show all proposed characters…")
                        }
                    selectedPassage?.let { passage ->
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            TextButton(
                                onClick = {
                                    editPassage = passage
                                    editedText = passage.getString("text")
                                    selectedPassage = null
                                    voiceMenu = false
                                }
                            ) {
                                Text("Edit text")
                            }
                            TextButton(
                                onClick = {
                                    saveCorrection(
                                        currentBook!!,
                                        passage,
                                        "inclusion",
                                        if (passage.optBoolean("included", true)) "false"
                                        else "true",
                                    ) {
                                        prepare()
                                    }
                                    selectedPassage = null
                                }
                            ) {
                                Text(
                                    if (passage.optBoolean("included", true)) "Skip passage"
                                    else "Read passage"
                                )
                            }
                            TextButton(
                                onClick = {
                                    saveCorrection(
                                        currentBook!!,
                                        passage,
                                        "regenerate",
                                        "reader-${UUID.randomUUID()}",
                                    ) {
                                        prepare()
                                    }
                                    selectedPassage = null
                                }
                            ) {
                                Text("Say it again")
                            }
                        }
                    }
                    Text("Offline voices pinned to this book", fontSize = 14.sp, color = Muted)
                    val cachedVoices = currentBook?.optJSONArray("voices") ?: JSONArray()
                    val voices = cachedVoices
                    if (voices.length() == 0) {
                        Text(
                            "Prepare the first passage to find voices for this book.",
                            fontSize = 16.sp,
                        )
                        Button(
                            onClick = {
                                prepare()
                                voiceMenu = false
                                selectedPassage = null
                            }
                        ) {
                            Text("Prepare narration")
                        }
                    } else
                        Column(
                            Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())
                        ) {
                            (0 until voices.length()).forEach { i ->
                                val voice = voices.getJSONObject(i)
                                val name = voice.getString("name")
                                ListItem(
                                    headlineContent = {
                                        Text(
                                            voice.optString(
                                                "label",
                                                java.util.Locale.forLanguageTag(
                                                        voice.getString("language")
                                                    )
                                                    .displayName,
                                            ),
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                    supportingContent = {
                                        Text(
                                            "${voice.optString("engine", "Voice ${i+1}")} · Offline"
                                        )
                                    },
                                    leadingContent = {
                                        RadioButton(
                                            selected =
                                                name ==
                                                    (if (selectedPassage != null)
                                                        selectedPassage?.optString("voice_id")
                                                    else
                                                        snapshot
                                                            .optJSONObject("characters")
                                                            ?.optJSONObject(selectedCharacter)
                                                            ?.optString("voice_id")
                                                            ?.takeIf { it.isNotEmpty() }
                                                            ?: if (selectedCharacter == "narrator")
                                                                currentBook?.optString("voice")
                                                            else
                                                                ReaderLibrary.objects(
                                                                        snapshot.optJSONArray(
                                                                            "utterances"
                                                                        )
                                                                    )
                                                                    .firstOrNull {
                                                                        it.optString(
                                                                            "logical_character_id"
                                                                        ) == selectedCharacter
                                                                    }
                                                                    ?.optString("voice_id")),
                                            onClick = null,
                                        )
                                    },
                                    modifier =
                                        Modifier.clickable {
                                            if (selectedPassage != null)
                                                saveCorrection(
                                                    currentBook!!,
                                                    selectedPassage!!,
                                                    "voice",
                                                    name,
                                                ) {
                                                    prepare(currentBook.optString("voice", name))
                                                }
                                            else
                                                activityScope.launch {
                                                    runCatching {
                                                            withContext(Dispatchers.IO) {
                                                                composition.commandForUi(
                                                                    currentBook!!.getString("id"),
                                                                    "set_voice",
                                                                    JSONObject()
                                                                        .put(
                                                                            "logical_character_id",
                                                                            selectedCharacter,
                                                                        )
                                                                        .put("voice_id", name),
                                                                )
                                                            }
                                                        }
                                                        .onSuccess {
                                                            prepare(
                                                                if (selectedCharacter == "narrator")
                                                                    name
                                                                else currentBook?.optString("voice")
                                                            )
                                                        }
                                                        .onFailure { message = it.message }
                                                }
                                            voiceMenu = false
                                            selectedPassage = null
                                        },
                                    colors = ListItemDefaults.colors(containerColor = Paper),
                                )
                            }
                        }
                    if (selectedPassage != null) {
                        Text("Speaker", fontWeight = FontWeight.SemiBold)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            TextButton(
                                onClick = {
                                    saveCorrection(
                                        currentBook!!,
                                        selectedPassage!!,
                                        "speaker",
                                        "narrator",
                                    ) {
                                        prepare(currentBook.optString("voice"))
                                    }
                                    selectedPassage = null
                                }
                            ) {
                                Text("Narrator")
                            }
                            TextButton(
                                onClick = {
                                    saveCorrection(
                                        currentBook!!,
                                        selectedPassage!!,
                                        "speaker",
                                        "unknown",
                                    ) {
                                        prepare()
                                    }
                                    selectedPassage = null
                                }
                            ) {
                                Text("Unknown speaker")
                            }
                            characters.forEach { (id, character) ->
                                TextButton(
                                    onClick = {
                                        saveCorrection(
                                            currentBook!!,
                                            selectedPassage!!,
                                            "speaker",
                                            id,
                                        ) {
                                            prepare(currentBook.optString("voice"))
                                        }
                                        selectedPassage = null
                                    }
                                ) {
                                    Text(ReaderLibrary.characterLabel(snapshot, id, character))
                                }
                            }
                        }
                    }
                    selectedPassage?.let { passage ->
                        val proposals =
                            remember(
                                snapshot.optLong("revision"),
                                passage.optString("logical_utterance_id"),
                                showAllCharacters,
                            ) {
                                runCatching {
                                    ReaderLibrary.characterProposals(
                                        composition,
                                        currentBook!!,
                                        snapshot,
                                        passage.optString("logical_utterance_id"),
                                        showAllCharacters,
                                    )
                                }
                            }
                        proposals.exceptionOrNull()?.let {
                            Text(
                                it.message ?: "Character proposals are unavailable.",
                                color = Muted,
                                fontSize = 13.sp,
                            )
                        }
                        val unconfirmed = proposals.getOrDefault(emptyList())
                        if (unconfirmed.isNotEmpty()) {
                            Text("Unconfirmed name proposals", fontWeight = FontWeight.SemiBold)
                            Text(
                                "Accept a source name only if it is this speaker. Names are separate proposals, including when their labels match.",
                                fontSize = 13.sp,
                                color = Muted,
                            )
                            unconfirmed.forEach { proposal ->
                                ListItem(
                                    headlineContent = { Text("${proposal.label} · Unconfirmed") },
                                    supportingContent = {
                                        Text(
                                            "${proposal.chapter} · ${proposal.evidence}",
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                    trailingContent = {
                                        Text("Use speaker", color = Accent, fontSize = 13.sp)
                                    },
                                    modifier =
                                        Modifier.clickable {
                                            activityScope.launch {
                                                runCatching {
                                                        withContext(Dispatchers.IO) {
                                                            composition.acceptCharacterProposal(
                                                                currentBook!!.getString("id"),
                                                                proposal.candidateId,
                                                            )
                                                        }
                                                    }
                                                    .onSuccess { logicalId ->
                                                        saveCorrection(
                                                            currentBook!!,
                                                            passage,
                                                            "speaker",
                                                            logicalId,
                                                        ) {
                                                            prepare()
                                                        }
                                                        selectedPassage = null
                                                    }
                                                    .onFailure {
                                                        message = it.message
                                                        selectedPassage = null
                                                    }
                                            }
                                        },
                                    colors = ListItemDefaults.colors(containerColor = Paper),
                                )
                            }
                        }
                    }
                    Text(
                        "Changing a voice prepares a fresh recording.",
                        fontSize = 13.sp,
                        color = Muted,
                    )
                }
            }
    }

    private fun saveCorrection(
        book: JSONObject,
        passage: JSONObject,
        kind: String,
        value: String,
        afterSuccess: () -> Unit = {},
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
                    if (placement != "attached" || (!bounded && affected == 0))
                        message =
                            if (bounded) "Correction saved for review: $placement. Open Contents → Corrections to review or undo."
                            else "Correction saved for review: $placement, $affected passages affected. Open Contents → Corrections to review or undo."
                    else {
                        message = "Correction saved. You can undo it in Contents → Corrections."
                        afterSuccess()
                    }
                }
                .onFailure { message = it.message }
        }
    }

    @Composable
    private fun ErrorNote(text: String) {
        Surface(color = Color(0xFFF3E7DE), shape = RoundedCornerShape(12.dp)) {
            Text(
                text,
                Modifier.padding(16.dp),
                color = Color(0xFF743D2C),
                fontSize = 15.sp,
                lineHeight = 23.sp,
            )
        }
    }

    override fun onDestroy() {
        controller?.release()
        activityScope.cancel()
        super.onDestroy()
    }

    companion object {
        const val SAMPLE_EN =
            "Chapter 1\n\nThe window stood open to the garden. Morning light moved across the table.\n\nAlice set down her cup. ‘Shall we walk to the sea?’ she asked.\n\nChapter 2\n\nThe path was quiet, and the day had only just begun."
        const val SAMPLE_FR =
            "Chapitre 1\n\nLa fenêtre était ouverte sur le jardin. La lumière du matin traversait la table.\n\nAlice posa sa tasse. « Allons-nous jusqu’à la mer ? » demanda-t-elle.\n\nChapitre 2\n\nLe chemin était calme, et la journée commençait à peine."
    }
}
