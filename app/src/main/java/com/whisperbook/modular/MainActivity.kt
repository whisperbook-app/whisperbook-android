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

    private fun loadPlaylist(): JSONArray =
        runCatching {
                val current = composition.current() ?: return JSONArray()
                val snapshot =
                    composition.observe(current.getString("id")).getJSONObject("snapshot")
                val utterances = snapshot.getJSONArray("utterances")
                val ready =
                    (0 until utterances.length())
                        .map { utterances.getJSONObject(it) }
                        .associateBy { it.getString("logical_utterance_id") }
                val entries = JSONArray(File(composition.home, "playlist.json").readText())
                JSONArray(
                    (0 until entries.length())
                        .map { entries.getJSONObject(it) }
                        .filter { entry ->
                            entry.optString("book_id") == current.getString("id") &&
                                ready[entry.optString("logical_id")]
                                    ?.optJSONObject("adopted_take")
                                    ?.optJSONObject("take")
                                    ?.optString("sha256") ==
                                    entry.getJSONObject("take").getString("sha256")
                        }
                )
            }
            .getOrDefault(JSONArray())

    private fun play(playlist: JSONArray, index: Int = 0) {
        val player = controller ?: return
        val items =
            (0 until playlist.length()).map { i ->
                val entry = playlist.getJSONObject(i)
                MediaItem.Builder()
                    .setMediaId(entry.getString("logical_id"))
                    .setUri(
                        android.net.Uri.fromFile(
                            composition.objectFile(entry.getJSONObject("audio"))
                        )
                    )
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle(book?.getString("name"))
                            .setArtist("Whisperbook")
                            .setExtras(
                                Bundle().apply {
                                    putInt("sample_rate", entry.getInt("sample_rate"))
                                    putLong("sample_frames", entry.getLong("sample_frames"))
                                    putString("take", entry.getJSONObject("take").toString())
                                }
                            )
                            .build()
                    )
                    .build()
            }
        player.setMediaItems(items, index.coerceIn(0, items.lastIndex), 0)
        player.prepare()
        player.play()
    }

    @OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
    @Composable
    private fun Reader() {
        var status by remember { mutableStateOf(JSONObject()) }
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
        LaunchedEffect(book?.optString("id")) {
            while (true) {
                withContext(Dispatchers.IO) {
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
                                .any { it.processName == "$packageName:preparation" }
                        if (!running)
                            status =
                                JSONObject(status.toString())
                                    .put("state", "error")
                                    .put(
                                        "message",
                                        "Preparation was interrupted. Your ready passages are saved; try again to continue.",
                                    )
                    }
                    playlist = loadPlaylist()
                    snapshot =
                        runCatching {
                                book?.getString("id")?.let {
                                    composition.observe(it).getJSONObject("snapshot")
                                } ?: JSONObject()
                            }
                            .getOrDefault(JSONObject())
                    composition
                        .current()
                        ?.takeIf { it.optString("id") == book?.optString("id") && it.has("script") }
                        ?.let { book = it }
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
        val passages =
            if (currentBook?.has("script") == true)
                currentBook.getJSONObject("script").getJSONArray("utterances")
            else currentBook?.getJSONObject("reading")?.getJSONArray("blocks") ?: JSONArray()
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
                                                controller?.playbackState != Player.STATE_ENDED
                                        )
                                            controller?.play()
                                        else if (playlist.length() > 0) play(playlist)
                                        else prepare()
                                    },
                                    enabled =
                                        status.optString("state") != "preparing" ||
                                            playlist.length() > 0 ||
                                            hasCurrentPlayback,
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
                    if (currentBook != null) {
                        HorizontalDivider(color = Hairline)
                        ListItem(
                            headlineContent = {
                                Text(
                                    currentBook.getString("name"),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            supportingContent = { Text("Continue reading") },
                            leadingContent = { Icon(Icons.Rounded.MenuBook, null) },
                            modifier = Modifier.clickable { library = false },
                            colors = ListItemDefaults.colors(containerColor = Paper),
                        )
                    }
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
                        Spacer(Modifier.height(24.dp))
                        HorizontalDivider(color = Hairline)
                    }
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
                        val entry =
                            (0 until playlist.length())
                                .map { playlist.getJSONObject(it) }
                                .firstOrNull {
                                    it.optString("utterance_id") ==
                                        passage.optString("utterance_id")
                                }
                        val active = entry?.optString("logical_id") == currentId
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
                                            if (entry != null)
                                                play(
                                                    playlist,
                                                    (0 until playlist.length()).first {
                                                        playlist.getJSONObject(it) == entry
                                                    },
                                                )
                                            else if (currentBook.has("script"))
                                                selectedPassage = passage
                                        },
                                        onLongClick = {
                                            if (currentBook.has("script")) selectedPassage = passage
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
                        if (selectedPassage != null) "Passage voice" else "Reading voices",
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    val characters = snapshot.optJSONObject("characters") ?: JSONObject()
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
                            characters
                                .keys()
                                .asSequence()
                                .filter { it != "narrator" && it != "unknown" }
                                .forEach { id ->
                                    val character = characters.getJSONObject(id)
                                    val aliases = character.optJSONArray("aliases")
                                    FilterChip(
                                        selected = selectedCharacter == id,
                                        onClick = { selectedCharacter = id },
                                        label = { Text(aliases?.optString(0, id) ?: id) },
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
                    Text("Offline voices installed on this device", fontSize = 14.sp, color = Muted)
                    val cachedVoices = currentBook?.optJSONArray("voices") ?: JSONArray()
                    val expectedEngine =
                        if (ModelPacks(this@MainActivity).selected("voice")) "Supertonic 3"
                        else "Android system"
                    val voices =
                        if (
                            cachedVoices.length() > 0 &&
                                cachedVoices
                                    .getJSONObject(0)
                                    .optString("engine", "Android system") == expectedEngine
                        )
                            cachedVoices
                        else JSONArray()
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
                                            selected = name == currentBook?.optString("voice"),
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
                                                                composition.command(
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
                            characters
                                .keys()
                                .asSequence()
                                .filter { it != "narrator" && it != "unknown" }
                                .forEach { id ->
                                    val aliases =
                                        characters.getJSONObject(id).optJSONArray("aliases")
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
                                        Text(aliases?.optString(0, id) ?: id)
                                    }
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
            runCatching {
                    withContext(Dispatchers.IO) {
                        val observation =
                            composition
                                .observe(book.getString("id"))
                                .getJSONObject("snapshot")
                                .getJSONArray("utterances")
                        val logical =
                            (0 until observation.length())
                                .map { observation.getJSONObject(it) }
                                .firstOrNull {
                                    it.optString("script_utterance_id") ==
                                        passage.optString("utterance_id")
                                } ?: error("Prepare narration before editing this passage.")
                        val readingBlocks = book.getJSONObject("reading").getJSONArray("blocks")
                        val block =
                            (0 until readingBlocks.length())
                                .map { readingBlocks.getJSONObject(it) }
                                .first { it.getString("block_id") == passage.getString("block_id") }
                        val sourceRange = block.getJSONArray("source_ranges").getJSONObject(0)
                        val local =
                            passage.optJSONObject("range")
                                ?: JSONObject()
                                    .put("start", 0)
                                    .put("end", passage.getString("text").toByteArray().size)
                        val range =
                            JSONObject()
                                .put("start", sourceRange.getLong("start") + local.getLong("start"))
                                .put("end", sourceRange.getLong("start") + local.getLong("end"))
                        val correction =
                            JSONObject()
                                .put("correction_id", UUID.randomUUID().toString())
                                .put("logical_target_id", logical.getString("logical_utterance_id"))
                                .put("kind", kind)
                                .put("value", value)
                                .put("made_at", Instant.now().toString())
                                .put(
                                    "anchor",
                                    JSONObject()
                                        .put("source_snapshot", book.getJSONObject("source"))
                                        .put("range", range)
                                        .put("quote", passage.getString("text"))
                                        .put("prefix", "")
                                        .put("suffix", ""),
                                )
                        composition.command(
                            book.getString("id"),
                            "correct",
                            JSONObject().put("correction", correction),
                        )
                    }
                }
                .onSuccess {
                    controller?.let { player ->
                        if (
                            player.currentMediaItemIndex >= 0 &&
                                player.currentMediaItemIndex + 1 < player.mediaItemCount
                        )
                            player.removeMediaItems(
                                player.currentMediaItemIndex + 1,
                                player.mediaItemCount,
                            )
                    }
                    afterSuccess()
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
