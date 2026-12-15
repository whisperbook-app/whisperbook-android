package com.whisperbook.modular

import android.app.*
import android.content.Intent
import android.os.*
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

/** Platform inference is isolated from the reader and playback processes. No network fallback. */
class PreparationService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var composition: NativeComposition
    private var tts: TextToSpeech? = null

    /**
     * This preparation's synthesis time and the audio it made, for the full benchmark's voice step
     * (benchmark part 2): written into `preparation.json` with each status. No text, no ids.
     */
    private val synthesisMs = java.util.concurrent.atomic.AtomicLong()
    private val audioMs = java.util.concurrent.atomic.AtomicLong()

    private inline fun <T> timedSynthesis(block: () -> T): T {
        val started = System.nanoTime()
        try {
            return block()
        } finally {
            synthesisMs.addAndGet((System.nanoTime() - started) / 1_000_000)
        }
    }

    private fun madeAudio(info: WavInfo) {
        if (info.sampleRate > 0) audioMs.addAndGet(info.frames * 1000 / info.sampleRate)
    }
    private val pending = ConcurrentHashMap<String, kotlin.coroutines.Continuation<Unit>>()
    private var job: Job? = null
    private var preparingBookId: String? = null
    @Volatile private var restartRequested = false
    private var nextVoice: String? = null
    private var restartBookId: String? = null
    private var handedOff = false
    private val notice by lazy {
        WorkNotification(this, 10, "preparation", android.R.drawable.ic_media_play, "Preparing your book")
    }
    /** The chapter being prepared, among the chosen ones: the notice counts in it. */
    @Volatile private var noticePlace: Pair<Int, Int>? = null
    /** The share of that chapter already planned, for a long chapter planned part by part. */
    @Volatile private var noticeWithin: Double? = null
    private var placeSelection: SessionPlanner.Selection? = null
    /** Held while a run prepares, so that it goes on with the screen off. */
    private val keepAwake by lazy { KeepAwake.of(this, "whisperbook:preparation") }
    /** Started beside a chapter's import; they outlive the run that started them, as the caches they fill do. */
    private val warmUps = WarmUps(scope)

    /** Where [chapterId] stands among the chosen chapters; the selection is read once a run. */
    private fun placeOf(book: JSONObject, chapterId: String?): Pair<Int, Int>? {
        if (chapterId.isNullOrEmpty()) return null
        return runCatching {
                val selection = placeSelection ?: SessionPlanner.selection(composition, book.getString("id")).also { placeSelection = it }
                ListeningSession.place(SessionPlanner.order(book), selection.selected, chapterId)
            }
            .getOrNull()
    }

    private val statusChannel by lazy {
        WorkerStatusChannel("preparation") { bookId ->
            if (bookId.isNotEmpty()) GenerationPause.hold(composition.home, bookId)
            job?.cancel()
            stopSelf()
        }
    }

    override fun onBind(intent: Intent?): IBinder = statusChannel.binder

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15/16 dataSync FGS timeout compliance (ADR 0027): checkpoint, schedule overnight, stop cleanly.
        val bookId = preparingBookId
        status("paused", "Preparation paused due to Android background limit. Ready passages are saved.")
        if (bookId != null) runCatching { PipelineGovernor.scheduleOvernightPreparation(this, bookId) }
        job?.cancel()
        runCatching { NativeBridge.releaseModels("voice") }
        keepAwake.release()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        val shouldTrim =
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                level >= TRIM_MEMORY_UI_HIDDEN
            } else {
                @Suppress("DEPRECATION")
                level >= TRIM_MEMORY_RUNNING_LOW
            }
        if (shouldTrim) {
            runCatching { NativeBridge.releaseModels("voice") }
        }
    }

    override fun onCreate() {
        super.onCreate()
        composition = NativeComposition(this)
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                "preparation",
                "Book preparation",
                NotificationManager.IMPORTANCE_LOW,
            )
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val first = WorkProgress.step("You can keep reading while audio is prepared.")
        notice.bookId = intent?.getStringExtra("book_id") ?: composition.currentBookId()
        notice.action = notice.bookId?.let { GenerationPause.noticeAction(this, 10, it) }
        startForeground(10, notice.build(first))
        notice.started(first)
        val waitForImport = intent?.getIntExtra("wait_for_import_pid", 0) ?: 0
        val chapterAttempt = intent?.getStringExtra("chapter_attempt")
        val expectedBook = intent?.getStringExtra("book_id")
        if (
            (expectedBook != null && composition.currentBookId() != expectedBook) ||
                (chapterAttempt != null && !composition.importAttemptActive(chapterAttempt))
        ) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        // A paused story starts again only when the listener lifts the pause (GenerationPause).
        if (GenerationPause.paused(composition.home, expectedBook ?: composition.currentBookId())) {
            if (job == null || job?.isCompleted == true) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
            }
            return START_NOT_STICKY
        }
        if (waitForImport == 0 && ChapterPipeline.running(this, "import")) {
            if (job == null || job?.isCompleted == true) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf(startId)
            }
            return START_NOT_STICKY
        }
        val voice = intent?.getStringExtra("voice")
        if (job != null && job?.isCompleted != true) {
            nextVoice = voice
            restartBookId = expectedBook ?: composition.currentBookId()
            restartRequested = true
            job?.cancel()
            return START_NOT_STICKY
        }
        begin(voice, waitForImport, chapterAttempt, expectedBook ?: composition.currentBookId())
        return START_NOT_STICKY
    }

    private fun begin(voice: String?, waitForImport: Int = 0, chapterAttempt: String? = null, expectedBook: String? = null) {
        // A restart for the next chapter does not outlast the listener's pause.
        if (GenerationPause.paused(composition.home, expectedBook ?: composition.currentBookId())) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        handedOff = false
        noticePlace = null
        noticeWithin = null
        placeSelection = null
        preparingBookId = expectedBook ?: composition.currentBookId()
        notice.bookId = preparingBookId
        notice.action = preparingBookId?.let { GenerationPause.noticeAction(this, 10, it) }
        keepAwake.hold()
        // A step that needs a server which cannot be reached waits and tries again until this stops.
        var waitRecorded = false
        composition.serverWait =
            ServerWait(
                active = { scope.isActive && job?.isActive != false },
                waiting = { server ->
                    // Once per wait, not per try: the server is away and the story is paused.
                    if (!waitRecorded) {
                        waitRecorded = true
                        PhoneTelemetry.record(this, TelemetryName.SERVER_UNREACHABLE, severity = TelemetrySeverity.WARN)
                        PhoneTelemetry.record(this, TelemetryName.PREPARATION_PAUSED, severity = TelemetrySeverity.WARN)
                    }
                    val progress = runCatching { JSONObject(File(composition.home, "preparation.json").readText()) }.getOrDefault(JSONObject())
                    status("waiting", getString(R.string.waiting_for_server, server), progress.optInt("ready"), progress.optInt("total"), server = server)
                },
                refresh = { composition.refreshServerCapabilities() },
                resumed = {
                    waitRecorded = false
                    val progress = runCatching { JSONObject(File(composition.home, "preparation.json").readText()) }.getOrDefault(JSONObject())
                    status("preparing", "Preparing the next passage", progress.optInt("ready"), progress.optInt("total"))
                },
            )
        job =
            scope.launch {
                try {
                    if (waitForImport > 0)
                        ChapterPipeline.awaitExit(this@PreparationService, "import", waitForImport)
                    check(
                        chapterAttempt == null || composition.importAttemptActive(chapterAttempt)
                    ) {
                        "This chapter request ended."
                    }
                    check(composition.currentBookId() == preparingBookId) {
                        "A different book is now open."
                    }
                    prepare(voice)
                } catch (e: CancellationException) {
                    if (!restartRequested)
                        status(
                            "error",
                            "Preparation was interrupted. Your ready passages are saved.",
                        )
                } catch (e: Exception) {
                    status("error", e.message ?: "Preparation stopped. Try again.")
                } finally {
                    tts?.stop()
                    tts?.shutdown()
                    tts = null
                    pending.clear()
                    withContext(NonCancellable + Dispatchers.Main) {
                        // A restart holds it again in begin.
                        keepAwake.release()
                        if (!(restartRequested && !handedOff)) notice.stop()
                        if (restartRequested && !handedOff) {
                            restartRequested = false
                            val expectedRestart = restartBookId
                            restartBookId = null
                            if (expectedRestart != null && composition.currentBookId() == expectedRestart)
                                begin(nextVoice, expectedBook = expectedRestart)
                            else {
                                stopForeground(STOP_FOREGROUND_REMOVE)
                                stopSelf()
                            }
                        } else {
                            stopForeground(STOP_FOREGROUND_REMOVE)
                            stopSelf()
                        }
                    }
                }
            }
    }

    private fun status(state: String, message: String, ready: Int = 0, total: Int = 0,
        operation: String? = null, chapterIndex: Int? = null, chapterCount: Int? = null, grantsCount: Int? = null,
        server: String? = null) {
        if (preparingBookId != null && composition.currentBookId() != preparingBookId)
            return
        // Paused: the pause writes the status, and a run that is ending says nothing after it.
        if (GenerationPause.paused(composition.home, preparingBookId)) return
        val file = File(composition.home, "preparation.json")
        val statusPayload =
            JSONObject()
                .put("state", state)
                .put("book_id", preparingBookId)
                .put("worker", "preparation")
                .put("phase", "voice")
                .put("message", message)
                .put("ready", ready)
                .put("total", total)
                .put("operation", operation)
                .put("chapter_index", chapterIndex)
                .put("chapter_count", chapterCount)
                .put("grants_count", grantsCount)
                .put("synthesis_ms", synthesisMs.get())
                .put("audio_ms", audioMs.get())
                .put("server", server)
                .apply {
                    if (state == "preparing")
                        ChapterPipeline.putCount(
                            this,
                            ChapterPipeline.previousCount(file, preparingBookId),
                            noticePlace,
                            noticeWithin,
                        )
                }
                .put("updated_at", System.currentTimeMillis())
        NativeComposition.atomic(file, statusPayload.toString().toByteArray())
        statusChannel.publish(statusPayload)
        if (state == "preparing") keepAwake.renew()
        if (state == "waiting") notice.update(WorkProgress.step(message))
        if (state == "preparing")
            notice.update(noticePlace?.let { WorkProgress.chapter(it.first, it.second, message, noticeWithin) } ?: WorkProgress.step(message))
    }

    private fun nextPreparationChapter(book: JSONObject, snapshot: JSONObject): String? {
        val order = ReaderLibrary.objects(book.getJSONObject("reading").getJSONArray("chapters")).map { it.getString("chapter_id") }
        val selected = snapshot.optJSONArray("chapter_selection")?.let { array -> (0 until array.length()).map { array.getString(it) }.toSet() }
        val current = ReaderLibrary.objects(snapshot.getJSONArray("utterances")).firstOrNull {
            it.getString("logical_utterance_id") == snapshot.getJSONObject("playback").optString("logical_utterance_id")
        }?.getString("chapter_id")
        val attributed = ReaderLibrary.objects(book.getJSONArray("chapter_plans")).map { it.getString("chapter_id") }.toSet()
        val scripted = snapshot.getJSONObject("script_refs").keys().asSequence().toSet()
        val pendingCast = book.optJSONArray("pending_chapters")?.let { array -> (0 until array.length()).map { array.getString(it) }.toSet() }.orEmpty()
        return ChapterOrder.nextUnscripted(order, attributed + pendingCast, scripted, selected,
            book.optString("requested_chapter_id"), current)
    }

    private fun nextUnscripted(book: JSONObject, snapshot: JSONObject): String? =
        nextPreparationChapter(book, snapshot)?.takeIf { next ->
            ReaderLibrary.objects(book.getJSONArray("chapter_plans")).any { it.getString("chapter_id") == next }
        }

    private suspend fun continuePreparation() = withContext(Dispatchers.Main) {
        if (!restartRequested) { nextVoice = null; restartBookId = preparingBookId; restartRequested = true }
    }

    private fun hasUrgentMissingAudio(book: JSONObject, snapshot: JSONObject): Boolean {
        val order = ReaderLibrary.objects(book.getJSONObject("reading").getJSONArray("chapters")).map { it.getString("chapter_id") }
        val utterances = ReaderLibrary.objects(snapshot.getJSONArray("utterances"))
        val current = utterances.firstOrNull { it.getString("logical_utterance_id") == snapshot.getJSONObject("playback").optString("logical_utterance_id") }
        val candidate = nextPreparationChapter(book, snapshot)
        val missing = ReaderLibrary.objects(snapshot.getJSONArray("readiness")).filter { it.optString("status") == "missing_audio" }
            .map { it.getString("logical_utterance_id") }.toSet()
        return ChapterOrder.workPrecedesPlan(order, current?.optString("chapter_id"), candidate,
            utterances.filter { it.getString("logical_utterance_id") in missing }.map { it.getString("chapter_id") }.toSet())
    }

    private suspend fun engine(): TextToSpeech =
        withContext(Dispatchers.Main) {
            suspendCoroutine { continuation ->
                val created =
                    TextToSpeech(this@PreparationService) { result ->
                        if (result == TextToSpeech.SUCCESS) continuation.resume(tts!!)
                        else
                            continuation.resumeWithException(
                                IllegalStateException(
                                    "The installed speech engine could not start."
                                )
                            )
                    }
                tts = created
            }
        }

    private suspend fun synthesize(engine: TextToSpeech, text: String, file: File) {
        val id = UUID.randomUUID().toString()
        suspendCancellableCoroutine<Unit> { continuation ->
            pending[id] = continuation
            continuation.invokeOnCancellation {
                pending.remove(id)
                engine.stop()
            }
            val params =
                Bundle().apply {
                    @Suppress("DEPRECATION")
                    putString(TextToSpeech.Engine.KEY_FEATURE_NETWORK_SYNTHESIS, "false")
                }
            val result = engine.synthesizeToFile(text, params, file, id)
            if (result != TextToSpeech.SUCCESS)
                pending
                    .remove(id)
                    ?.resumeWithException(
                        IllegalStateException(
                            "The selected offline voice could not prepare this passage."
                        )
                    )
        }
    }

    private suspend fun prepare(requestedVoice: String?) {
        synthesisMs.set(0)
        audioMs.set(0)
        composition.requireStorage(8L * 1024 * 1024)
        val packs = ModelPacks(this)
        val book = composition.current() ?: error("Import a book first.")
        check(book.getString("id") == preparingBookId) { "A different book is now open." }
        SessionPlanner.clearOffer(composition, preparingBookId!!)
        // A long book imported before listening sessions gets its default once, from the listener's place.
        if (!book.has("listening_session")) {
            status("preparing", "Choosing about an hour of chapters to prepare")
            // Without it the whole book stays chosen, as before; it is tried again next time.
            runCatching { SessionPlanner.applyDefault(composition, book) }
            if (book.has("listening_session")) composition.persist(book, activate = false)
            placeSelection = null
        }
        val boundedHead = composition.windowHeadOrNull(preparingBookId!!)
        val windowPath = boundedHead?.optString("script_mode") == "windowed" ||
            ReaderLibrary.objects(book.getJSONArray("chapter_plans")).any {
                WindowPlanningInputs.hasMoreThanSpans(composition.objectFile(it.getJSONObject("segmentation")).bufferedReader(), 64)
            }
        if (windowPath) check(boundedHead != null) { "This large chapter needs a newer installed library." }
        val initialSnapshot = if (windowPath) JSONObject().put("view_type", "android.preparation_head.v1")
                .put("profile", boundedHead!!.getJSONObject("profile")).put("script_refs", JSONObject())
            else composition.observeForUi(preparingBookId!!).getJSONObject("snapshot")
        val priority = book.optString("requested_chapter_id")
        val nextStage = if (windowPath) null else nextPreparationChapter(book, initialSnapshot)
        val pendingCast = if (windowPath) null else composition.pendingChapter(book, initialSnapshot)
        val requestedScriptReady = priority.isNotEmpty() && initialSnapshot.getJSONObject("script_refs").has(priority)
        if (pendingCast != null && (pendingCast == priority ||
                (!requestedScriptReady && nextStage == pendingCast && !hasUrgentMissingAudio(book, initialSnapshot)))) {
            handedOff = ChapterPipeline.startNext(composition, preparingBookId!!)
            restartRequested = false
            return
        }
        val pinned = initialSnapshot.getJSONObject("profile")
        val pinnedProfileId = pinned.getString("profile_id")
        val pluginVoiceProfiles =
            runCatching {
                    PluginDiscovery(this)
                        .discover()
                        .filter { it.usable && it.operations.any { op -> op.startsWith("voice.") } }
                        .flatMap { it.profileIds }
                        .toSet()
                }
                .getOrDefault(emptySet())
        val voiceTarget =
            VoiceRouting.resolveProfile(pinnedProfileId, packs.modelCatalog, pluginVoiceProfiles)
        if (voiceTarget is VoiceTarget.Unknown) {
            error("This book’s narration profile ($pinnedProfileId) requires a newer app or plugin.")
        }
        val neural = voiceTarget !is VoiceTarget.SystemTts
        val voicePack = (voiceTarget as? VoiceTarget.CorePack)?.pack
        val voiceCatalog = voicePack?.raw
        val voiceModule =
            when (voiceTarget) {
                VoiceTarget.SystemTts -> null
                is VoiceTarget.CorePack -> voiceTarget.pack.packId
                is VoiceTarget.ExternalPlugin ->
                    if (voiceTarget.profileId == VoiceRouting.PIPER_PLUGIN_PROFILE) "voice-plugin-piper"
                    else "voice-plugin:${voiceTarget.profileId}"
                is VoiceTarget.Unknown -> null
            }
        val voiceEngineLabel =
            when (voiceTarget) {
                VoiceTarget.SystemTts -> "Android system"
                is VoiceTarget.CorePack ->
                    when (voiceTarget.pack.engineId) {
                        "supertonic3" -> "Supertonic 3"
                        "phonon" -> "Phonon"
                        else -> voiceTarget.pack.title
                    }
                is VoiceTarget.ExternalPlugin ->
                    if (voiceTarget.profileId == VoiceRouting.PIPER_PLUGIN_PROFILE) "Piper"
                    else voiceTarget.profileId
                is VoiceTarget.Unknown -> "Unknown"
            }
        status(
            "preparing",
            if (neural) "Loading neural voices…" else "Finding an offline system voice…",
        )
        val language = book.getString("language")
        val engine = if (neural) null else engine()
        data class Choice(
            val name: String,
            val language: String,
            val label: String,
            val license: String = "",
            /** What the app knows of the voice's gender (VoiceGenders). */
            val gender: String = "unknown",
        )
        val voices: List<Choice>
        val settings: JSONObject
        val remoteVoice = Stage.VOICE in StageRoute.parse(book.optJSONObject("route")).remote
        if (neural) {
            val isPluginVoice = voiceTarget is VoiceTarget.ExternalPlugin
            // A server or external plugin renders this book's voice: its pack is not in Core catalogs.
            check(remoteVoice || isPluginVoice || (voicePack != null && packs.installed(voicePack.packId))) {
                "This story needs ${voicePack?.title ?: pinnedProfileId} before more of it can be read aloud. You will find it in Settings, under Offline models. Choosing other voices there changes only the stories you add later."
            }
            voices =
                if (voicePack != null && voicePack.engineId != "supertonic3" && voicePack.presetIds.isNotEmpty()) {
                    voicePack.presetIds.map { presetId ->
                        Choice(
                            presetId,
                            language,
                            voicePack.voiceLabels[presetId] ?: presetId,
                            voicePack.license,
                            voicePack.voiceGenders[presetId] ?: "unknown",
                        )
                    }
                } else {
                    (0..9).map {
                        Choice(
                            it.toString(),
                            language,
                            if (it < 5) "Supertonic F${it + 1}" else "Supertonic M${it - 4}",
                            voiceCatalog?.optString("license").orEmpty(),
                            VoiceGenders.supertonic(it.toString()),
                        )
                    }
                }
            if (!isPluginVoice && voicePack != null) {
                val availableProfile =
                    if (remoteVoice && !packs.installed(voicePack.packId))
                        packs.pinnedProfile(voicePack.packId, JSONObject())
                    else packs.profile(voicePack.packId, JSONObject())
                check(
                    NativeComposition.canonical(availableProfile.getJSONArray("model_assets")) ==
                        NativeComposition.canonical(pinned.getJSONArray("model_assets"))
                ) {
                    "This book uses a different pinned neural voice pack. Restore that pack before preparing more audio."
                }
            }
            val pinnedSem =
                pinned.optJSONObject("semantic_settings")
                    ?: pinned.optJSONObject("settings")
                    ?: JSONObject()
            settings = JSONObject(pinnedSem.toString())
        } else {
            check(
                engine!!.setSpeechRate(1.0f) == TextToSpeech.SUCCESS &&
                    engine.setPitch(1.0f) == TextToSpeech.SUCCESS
            ) {
                "The installed speech engine could not apply the reading voice settings."
            }
            engine.setOnUtteranceProgressListener(
                object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}

                    override fun onDone(utteranceId: String?) {
                        pending.remove(utteranceId)?.resume(Unit)
                    }

                    @Deprecated("Android compatibility")
                    override fun onError(utteranceId: String?) {
                        pending
                            .remove(utteranceId)
                            ?.resumeWithException(
                                IllegalStateException("Offline speech preparation failed.")
                            )
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        onError(utteranceId)
                    }
                }
            )
            val installed =
                engine.voices
                    .orEmpty()
                    .filter { !it.isNetworkConnectionRequired && it.locale.language == language }
                    .sortedBy { it.name }
            voices =
                installed.map {
                    Choice(it.name, it.locale.toLanguageTag(), it.locale.displayName, gender = VoiceGenders.system(it.name))
                }
            val packageInfo = packageManager.getPackageInfo(engine.defaultEngine, 0)
            val engineVersion =
                androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(packageInfo)
            val fingerprint =
                "${engine.defaultEngine}:${engineVersion}:rate=1.0:pitch=1.0:${PlatformAudio.NORMALIZATION_VERSION}:" +
                    NativeComposition.digest(
                        installed
                            .joinToString("\n") {
                                "${it.name}:${it.locale.toLanguageTag()}:${it.features.sorted()}"
                            }
                            .toByteArray()
                    )
            val discoveredSettings =
                JSONObject()
                    .put(
                        "sample_rate",
                        book.optInt("sample_rate", PlatformAudio.DEFAULT_SAMPLE_RATE),
                    )
                    .put("rate_wpm", 175)
                    .put("voice_binding_version", "android-${PlatformAudio.NORMALIZATION_VERSION}")
                    .put("platform_voice_fingerprint", fingerprint)
                    .put("system_engine_version", "${engine.defaultEngine}:${engineVersion}")
            val pinnedSettings =
                pinned.optJSONObject("semantic_settings")
                    ?: pinned.optJSONObject("settings")
                    ?: JSONObject()
            check(
                !pinnedSettings.has("platform_voice_fingerprint") ||
                    pinnedSettings.getString("platform_voice_fingerprint") == fingerprint
            ) {
                "The system voice engine changed since this book was prepared. Restore its original offline engine or import a new copy with the current voice settings."
            }
            settings =
                if (pinnedSettings.has("platform_voice_fingerprint"))
                    JSONObject(pinnedSettings.toString())
                else
                    JSONObject(pinnedSettings.toString()).apply {
                        discoveredSettings.keys().forEach { put(it, discoveredSettings.get(it)) }
                    }
        }
        // An unprepared legacy/system book binds its exact installed engine once.
        val executionProfile =
            JSONObject(pinned.toString()).apply {
                remove("settings")
                put("semantic_settings", JSONObject(settings.toString()))
            }
        if (NativeComposition.canonical(executionProfile) != NativeComposition.canonical(pinned))
            composition.command(
                book.getString("id"),
                "set_profile",
                JSONObject().put("profile", executionProfile),
            )
        val narratorOverride =
            (if (windowPath) initialSnapshot else composition.observeForUi(book.getString("id")).getJSONObject("snapshot"))
                .optJSONObject("characters")
                ?.optJSONObject("narrator")
                ?.optString("voice_id")
                ?.takeIf { it.isNotBlank() && it != "null" }
        val wantedVoice =
            requestedVoice ?: narratorOverride ?: book.optString("voice").takeIf { it.isNotEmpty() }
        // Until Voice suggests one, the first voice; the listener's own choice always wins.
        var selected =
            (if (wantedVoice == null) voices.firstOrNull()
            else voices.firstOrNull { it.name == wantedVoice })
                ?: error(
                    "The book’s assigned offline voice is unavailable. Restore it before preparing this book."
                )
        val bookRoute = StageRoute.parse(book.optJSONObject("route"))
        val unheld = composition.unheldModels(book)
        val grants = book.getJSONArray("grants")
        val all = (0 until grants.length()).map { grants.getJSONObject(it) }.toMutableList()
        // Version 2 states each voice's gender, so Voice can suggest by gender.
        val library =
            NativeComposition.envelope("voice_library")
                .put("schema_version", 2)
                .put(
                    "voices",
                    JSONArray(
                        voices.map {
                            JSONObject()
                                .put("voice_id", it.name)
                                .put(
                                    "engine_id",
                                    if (neural) voiceCatalog?.optString("engine_id")?.ifEmpty { "supertonic3" } ?: "supertonic3"
                                    else "android-system-tts",
                                )
                                .put("preset_id", it.name)
                                .put("language", it.language)
                                .put(
                                    "license",
                                    if (neural) it.license
                                    else
                                        "Installed Android system voice; platform engine license; not redistributed",
                                )
                                .put(
                                    "model_assets",
                                    if (neural) pinned.getJSONArray("model_assets") else JSONArray(),
                                )
                                .put("gender", it.gender)
                        }
                    ),
                )
        val libraryRef = composition.putJson(library)
        all.add(libraryRef)
        if (neural) all.addAll(ReaderLibrary.objects(pinned.getJSONArray("model_assets")))
        fun run(module: String, operation: String, payload: JSONObject, voiceSettings: JSONObject = settings,
                place: PassagePlace? = null): List<JSONObject> {
            val message = when (operation) {
                "voice.prepare" -> "Preparing the next passage"
                "voice.synthesize", "voice.render" -> "Creating the next recording"
                "voice.timing" -> "Finishing the next recording"
                else -> null
            }
            if (message != null) {
                val progress = runCatching { JSONObject(File(composition.home, "preparation.json").readText()) }.getOrDefault(JSONObject())
                status("preparing", message, progress.optInt("ready"), progress.optInt("total"), operation,
                    progress.optInt("chapter_index").takeIf { it > 0 }, progress.optInt("chapter_count").takeIf { it > 0 })
            }
            val progress = runCatching { JSONObject(File(composition.home, "preparation.json").readText()) }.getOrDefault(JSONObject())
            fun operationStatus(label: String, stage: String, grantCount: Int? = null) = status("preparing", label, progress.optInt("ready"), progress.optInt("total"), stage,
                progress.optInt("chapter_index").takeIf { it > 0 }, progress.optInt("chapter_count").takeIf { it > 0 }, grantCount)
            val directWindowGrants = module == "conductor" && operation == "conductor.plan_window" &&
                composition.supportsConductorOperationFeature(operation, "grants.dereferenced.v1", composition.profile("conductor", JSONObject()))
            // grants.dereferenced.v1 is an advertised capability, never a required feature.
            val features = PlanSemantics.requiredFeatures(operation)
            if (windowPath) operationStatus("Checking saved inputs", "host.grants.$operation")
            val inputs =
                if (directWindowGrants) {
                    listOf("reading_book", "segmentation", "attribution", "voice_assignment")
                        .map { payload.getJSONObject(it) }
                } else if (windowPath) {
                    composition.operationGrants(operation, payload, unheld)
                } else {
                    DereferencedGrants.resolve(operation, payload, composition::artifact) { all }
                }
            val output =
                composition.invoke(
                    module,
                    operation,
                    payload,
                    inputs,
                    if (module == "voice") voiceSettings else JSONObject(),
                    pinnedProfile = if (module == "voice") executionProfile else null,
                    route = bookRoute,
                    localScope = book.getString("id"),
                    requiredFeatures = features,
                    onNativeStart = if (windowPath) ({ grantCount -> operationStatus(message ?: "Preparing the next part", "native.$operation", grantCount) }) else null,
                    place = place,
                )
            if (!windowPath) all.addAll(output)
            return output
        }
        fun prepareVoice(operation: String, payload: JSONObject, voiceSettings: JSONObject = settings): () -> List<JSONObject> =
            composition.preparedInvocation("voice", operation, payload, composition.operationGrants(operation, payload, unheld), voiceSettings, executionProfile, bookRoute, book.getString("id"))
        if (windowPath) {
            book.put("voices", JSONArray(voices.map {
                JSONObject().put("name", it.name).put("language", it.language).put("label", it.label)
                    .put("engine", voiceEngineLabel)
            }))
            prepareWindows(book, libraryRef, selected.name, wantedVoice != null, requestedVoice, settings,
                neural, engine, voiceModule, voices.map { it.name }, ::run, ::prepareVoice,
                { composition.stageWhere("voice", bookRoute, executionProfile) })
            return
        }
        val chapterPlans = book.getJSONArray("chapter_plans")
        val existingSnapshot = composition.observeForUi(book.getString("id")).getJSONObject("snapshot")
        val readingOrder = ReaderLibrary.objects(book.getJSONObject("reading").getJSONArray("chapters")).map { it.getString("chapter_id") }
        val candidateChapter = nextUnscripted(book, existingSnapshot)
        val acceptedMissingAudio = hasUrgentMissingAudio(book, existingSnapshot)
        val hasPreparedRequest = book.optString("requested_chapter_id").let { it.isNotEmpty() && existingSnapshot.getJSONObject("script_refs").has(it) }
        val planChapter = candidateChapter?.takeIf { !hasPreparedRequest && (!acceptedMissingAudio || it == book.optString("requested_chapter_id")) }
        val newPlans = ReaderLibrary.objects(chapterPlans).filter { it.getString("chapter_id") == planChapter }
        val chapterIndex = planChapter?.let { readingOrder.indexOf(it) + 1 }
        placeOf(book, planChapter)?.let { noticePlace = it }
        fun planningStatus(message: String, operation: String) = status("preparing", message,
            operation = operation, chapterIndex = chapterIndex, chapterCount = readingOrder.size)
        if (newPlans.isNotEmpty()) {
            val assignmentRef =
                book.optJSONObject("voice_assignment")
                    ?: run {
                        planningStatus("Choosing character voices", "voice.suggest")
                        val proposal =
                            run(
                                    "voice",
                                    "voice.suggest",
                                    JSONObject()
                                        .put("cast_candidates", book.getJSONObject("candidates"))
                                        .put("voice_library", libraryRef),
                                )
                                .first()
                        val suggested = composition.artifact(proposal)
                        VoiceGenders.narrator(wantedVoice, suggested.optString("narrator_voice_id").takeIf { it.isNotEmpty() },
                            voices.map { it.name })?.let { narrator -> selected = voices.first { it.name == narrator } }
                        composition.putJson(suggested.put("narrator_voice_id", selected.name))
                    }
            planningStatus("Checking saved voice information", "host.closure.assignment")
            all.addAll(composition.closure(assignmentRef))
            val plannedScripts =
                newPlans.map { chapter ->
                    planningStatus("Preparing chapter $chapterIndex of ${readingOrder.size}", "conductor.plan")
                    run(
                            "conductor",
                            "conductor.plan",
                            JSONObject()
                                .put("reading_book", book.getJSONObject("reading_ref"))
                                .put("segmentation", chapter.getJSONObject("segmentation"))
                                .put("attribution", chapter.getJSONObject("attribution"))
                                .put("voice_assignment", assignmentRef),
                        )
                        .first()
                }
            val usedCandidates =
                newPlans
                    .flatMap { chapter ->
                        ReaderLibrary.objects(
                            composition
                                .artifact(chapter.getJSONObject("attribution"))
                                .getJSONArray("decisions")
                        )
                    }
                    // Every candidate speaker, evidence or not: the ranker names one with none.
                    .filter { it.optString("speaker_kind") == "candidate" }
                    .map { it.getString("candidate_id") }
                    .toSet()
            if (existingSnapshot.optLong("cast_revision") == 0L) {
                planningStatus("Saving character proposals", "conductor.accept_candidates")
                composition.command(
                    book.getString("id"),
                    "accept_artifacts",
                    JSONObject()
                        .put("artifacts", JSONArray().put(book.getJSONObject("candidates")))
                        .put("input_artifacts", JSONArray(all)),
                )
                val freshCast = composition.observeForUi(book.getString("id")).getJSONObject("snapshot")
                planningStatus("Reading character choices", "host.read_candidates")
                val candidates =
                    ReaderLibrary.objects(
                        composition
                            .artifact(book.getJSONObject("candidates"))
                            .getJSONArray("candidates")
                    )
                planningStatus("Saving character choices", "conductor.accept_cast")
                composition.command(
                    book.getString("id"),
                    "accept_cast",
                    JSONObject()
                        .put("proposal", book.getJSONObject("candidates"))
                        .put("base_revision", freshCast.getLong("revision"))
                        .put(
                            "characters",
                            JSONArray(
                                candidates
                                    .filter { it.getString("candidate_id") in usedCandidates }
                                    .map { candidate ->
                                        JSONObject()
                                            .put(
                                                "candidate_id",
                                                candidate.getString("candidate_id"),
                                            )
                                            .put(
                                                "logical_character_id",
                                                "character-${candidate.getString("candidate_id")}",
                                            )
                                            .put("aliases", candidate.getJSONArray("labels"))
                                    }
                            ),
                        ),
                )
            } else {
                planningStatus("Keeping character choices", "conductor.accept_characters")
                usedCandidates
                    .filter { !existingSnapshot.getJSONObject("candidate_bindings").has(it) }
                    .takeIf { it.isNotEmpty() }
                    ?.let { composition.acceptCharacterProposals(book.getString("id"), it) }
            }
            planningStatus("Preparing chapter $chapterIndex of ${readingOrder.size}", "conductor.accept_scripts")
            composition.command(
                book.getString("id"),
                "accept_artifacts",
                JSONObject()
                    .put("artifacts", JSONArray(plannedScripts))
                    .put("input_artifacts", JSONArray(all)),
            )
            book
                .put("voice_library", book.optJSONObject("voice_library") ?: libraryRef)
                .put("voice_assignment", assignmentRef)
        }
        if (requestedVoice != null && requestedVoice != book.optString("voice")) {
            composition.command(
                book.getString("id"),
                "set_voice",
                JSONObject().put("logical_character_id", "narrator").put("voice_id", selected.name),
            )
        }
        // A restarted story (ADR 0021): its people's voices and the listener's place come back now.
        StoryRestart(composition).afterPlanning(book.getString("id"))
        var snapshot = composition.observeForUi(book.getString("id")).getJSONObject("snapshot")
        book
            .optString("requested_chapter_id")
            .takeIf { it.isNotEmpty() }
            ?.let { chapterId ->
                ReaderLibrary.objects(snapshot.getJSONArray("utterances"))
                    .firstOrNull {
                        it.getString("chapter_id") == chapterId && it.optBoolean("included", true)
                    }
                    ?.let { target ->
                        val consumed =
                            composition.consumeChapterRequest(
                                book.getString("id"),
                                chapterId,
                                book.optString("requested_chapter_token").takeIf {
                                    it.isNotEmpty() && it != "null"
                                },
                                target.getString("logical_utterance_id"),
                            )
                        if (consumed) {
                            book.remove("requested_chapter_id")
                            book.remove("requested_chapter_token")
                            snapshot =
                                composition.observeForUi(book.getString("id")).getJSONObject("snapshot")
                        }
                    }
            }
        val effectiveScripts = snapshot.getJSONObject("script_refs")
        val utterancePairs = mutableListOf<Pair<JSONObject, JSONObject>>()
        for (n in 0 until chapterPlans.length()) {
            val chapterId = chapterPlans.getJSONObject(n).getString("chapter_id")
            val ref = effectiveScripts.optJSONObject(chapterId) ?: continue
            status("preparing", "Checking chapter ${readingOrder.indexOf(chapterId) + 1} of ${readingOrder.size}",
                operation = "host.closure.script", chapterIndex = readingOrder.indexOf(chapterId) + 1, chapterCount = readingOrder.size)
            for (dependency in composition.closure(ref, unheld)) if (
                all.none { it.optString("sha256") == dependency.getString("sha256") }
            )
                all.add(dependency)
            val utterances = composition.artifact(ref).getJSONArray("utterances")
            for (i in 0 until utterances.length()) utterancePairs.add(
                utterances.getJSONObject(i) to ref
            )
        }
        val utterances = JSONArray(utterancePairs.map { it.first })
        fun publishPlaylist(): JSONArray {
            val view = composition.observeForUi(book.getString("id")).getJSONObject("snapshot")
            val entries = ReaderLibrary.playlist(book.getString("id"), view)
            NativeComposition.atomic(
                File(composition.home, "playlist.json"),
                entries.toString().toByteArray(),
            )
            return entries
        }
        publishPlaylist()
        book
            .put("script_refs", effectiveScripts)
            .put("script", JSONObject().put("utterances", utterances))
            .put("script_revision", snapshot.getLong("revision"))
            .put("voice", selected.name)
            .put(
                "voices",
                JSONArray(
                    voices.map {
                        JSONObject()
                            .put("name", it.name)
                            .put("language", it.language)
                            .put("label", it.label)
                            .put("engine", voiceEngineLabel)
                    }
                ),
            )
        composition.persist(book, activate = false)
        book
            .put("sample_rate", settings.getInt("sample_rate"))
            .put("pcm_normalization", PlatformAudio.NORMALIZATION_VERSION)
        composition.persist(book, activate = false)
        val sourceRates = JSONArray()
        val qualityRetried = mutableSetOf<String>()
        val leftOut = mutableSetOf<String>()
        var metadataStamp = Long.MIN_VALUE
        preparation@ while (true) {
            currentCoroutineContext().ensureActive()
            composition.requireStorage(8L * 1024 * 1024)
            check(composition.currentBookId() == preparingBookId) {
                "A different book is now open."
            }
            val changedStamp = composition.bookFile.lastModified()
            if (changedStamp != metadataStamp) {
                metadataStamp = changedStamp
                val fresh = composition.current()?.takeIf { it.optString("id") == preparingBookId }
                    ?: error("A different book is now open.")
                val view = composition.observeForUi(book.getString("id")).getJSONObject("snapshot")
                val requested = fresh.optString("requested_chapter_id")
                val needsRequestedPlan = requested.isNotEmpty() &&
                    !view.getJSONObject("script_refs").has(requested) &&
                    (nextUnscripted(fresh, view) == requested || composition.pendingChapter(fresh, view) == requested)
                if (needsRequestedPlan) {
                    // This boundary follows adoption of the current completed WAV; retain its work.
                    book.put("grants", JSONArray(all)).put("source_sample_rates", sourceRates)
                    composition.persist(book, activate = false)
                    status("preparing", "Preparing your selected chapter", operation = "host.requested_chapter")
                    continuePreparation()
                    return
                }
            }
            val desired = composition.work(book.getString("id"))
            check(desired.optBoolean("runnable")) {
                "Preparation is paused by your device’s background or temperature conditions."
            }
            val work = desired.getJSONArray("work")
            val currentSnapshot =
                composition.observeForUi(book.getString("id")).getJSONObject("snapshot")
            val nextChapterStage = nextPreparationChapter(book, currentSnapshot)
            if (!hasUrgentMissingAudio(book, currentSnapshot) && nextChapterStage != null) {
                book.put("grants", JSONArray(all)).put("source_sample_rates", sourceRates)
                composition.persist(book, activate = false)
                status("preparing", "Preparing the next selected chapter", operation = "host.next_chapter")
                if (composition.pendingChapter(book, currentSnapshot) == nextChapterStage) {
                    handedOff = ChapterPipeline.startNext(composition, book.getString("id"))
                    restartRequested = false
                } else continuePreparation()
                return
            }
            if (work.length() == 0) {
                val readiness = currentSnapshot.getJSONArray("readiness")
                val missing =
                    (0 until readiness.length()).any {
                        readiness.getJSONObject(it).getString("status") == "missing_audio"
                    }
                if (missing) {
                    status(
                        "preparing",
                        "Waiting for the current passage to finish",
                        publishPlaylist().length(),
                        utterances.length(),
                    )
                    delay(300)
                    continue
                }
                break
            }
            val requested = work.getJSONObject(0)
            val logical = currentSnapshot.getJSONArray("utterances")
            val target =
                (0 until logical.length())
                    .map { logical.getJSONObject(it) }
                    .first {
                        it.getString("logical_utterance_id") ==
                            requested.getString("logical_utterance_id")
                    }
            val scriptRef =
                requested.getJSONObject("payload").optJSONObject("script")
                    ?: currentSnapshot
                        .getJSONObject("script_refs")
                        .getJSONObject(target.getString("chapter_id"))
            for (dependency in composition.closure(scriptRef, unheld)) if (
                all.none { it.getString("sha256") == dependency.getString("sha256") }
            )
                all.add(dependency)
            val scriptItems = composition.artifact(scriptRef).getJSONArray("utterances")
            val utterance =
                (0 until scriptItems.length())
                    .map { scriptItems.getJSONObject(it) }
                    .first {
                        it.getString("utterance_id") == requested.getString("script_utterance_id")
                    }
            if (!UnspeakablePassages.hasSomethingToSay(utterance.getString("text"))) {
                check(leftOut.add(target.getString("logical_utterance_id"))) { UnspeakablePassages.NOT_LEFT_OUT }
                UnspeakablePassages.leaveOut(composition, book, currentSnapshot, target)
                continue@preparation
            }
            val requestedProfile = requested.getJSONObject("execution_profile")
            val requestedSettings =
                requestedProfile.optJSONObject("semantic_settings")
                    ?: requestedProfile.optJSONObject("settings")
                    ?: JSONObject()
            if (requestedSettings.has("seed")) settings.put("seed", requestedSettings.get("seed"))
            if (requestedSettings.has("variant_id"))
                settings.put("variant_id", requestedSettings.getString("variant_id"))
            else settings.remove("variant_id")
            val id = utterance.getString("utterance_id")
            status(
                "preparing",
                "Preparing the next passage",
                publishPlaylist().length(),
                utterances.length(),
                operation = if (neural) "voice.render" else "voice.prepare",
                chapterIndex = readingOrder.indexOf(target.getString("chapter_id")) + 1,
                chapterCount = readingOrder.size,
            )
            val renderRef: JSONObject
            val takeRef: JSONObject
            var precomputedTimingRef: JSONObject? = null
            try {
                if (neural) {
                    val outputs =
                        PassagePlace.voiced(onMoved = { moved ->
                            android.util.Log.i("WhisperbookPreparation", "Re-rendering passage moved from ${moved.madeAt} to ${moved.now}")
                        }) { place ->
                            timedSynthesis {
                                run(
                                    "voice",
                                    "voice.render",
                                    JSONObject()
                                        .put("script", scriptRef)
                                        .put("utterance_id", id)
                                        .put("return_timing", true),
                                    settings,
                                    place,
                                )
                            }
                        }
                    renderRef = outputs.first { it.getString("schema_id") == "whisperbook.render_request" }
                    takeRef = outputs.first { it.getString("schema_id") == "whisperbook.take" }
                    precomputedTimingRef = outputs.firstOrNull { it.getString("schema_id") == "whisperbook.timing" }
                    val render = composition.artifact(renderRef)
                    val take = composition.artifact(takeRef)
                    val audioBytes = composition.objectFile(take.getJSONObject("audio")).readBytes()
                    verifyAndRecordTakeAudio(audioBytes, settings, render, sourceRates)
                } else {
                    val ref =
                        run("voice", "voice.prepare", JSONObject().put("script", scriptRef).put("utterance_id", id), settings, null)
                            .first { it.getString("schema_id") == "whisperbook.render_request" }
                    renderRef = ref
                    val render = composition.artifact(renderRef)
                    val wav = File(composition.cacheDir(), "${UUID.randomUUID()}.wav")
                    val effectiveVoice =
                        engine!!.voices.firstOrNull { it.name == render.getString("preset_id") }
                            ?: error("The voice assigned to this passage is no longer installed.")
                    check(engine.setVoice(effectiveVoice) == TextToSpeech.SUCCESS) {
                        "The assigned offline voice is unavailable."
                    }
                    timedSynthesis { withTimeout(90_000) { synthesize(engine, render.getString("engine_text"), wav) } }
                    val rawBytes = wav.readBytes()
                    sourceRates.put(WavInfo.parse(rawBytes).sampleRate)
                    val synthesisJob = currentCoroutineContext()[Job]
                    val bytes =
                        PlatformAudio.normalizeWav(rawBytes, settings.getInt("sample_rate")) {
                            synthesisJob?.isActive == false
                        }
                    val info = WavInfo.parse(bytes)
                    madeAudio(info)
                    AudioScreening.requireAcceptable(
                        bytes,
                        render.getString("engine_text"),
                        null,
                        AudioScreening.DurationRule.SYSTEM_SPEECH,
                    )
                    currentCoroutineContext().ensureActive()
                    val audio = composition.put(bytes, "whisperbook.audio_bytes", "audio/wav")
                    all.add(audio)
                    val take =
                        NativeComposition.envelope("take")
                            .put("render_request", renderRef)
                            .put("audio", audio)
                            .put("take_id", UUID.randomUUID().toString())
                            .put("sample_rate", info.sampleRate)
                            .put("channels", info.channels)
                            .put("sample_frames", info.frames)
                            .put("encoding", "wav")
                            .put("variant_id", render.getString("variant_id"))
                    takeRef = composition.putJson(take)
                    all.add(takeRef)
                    wav.delete()
                }
            } catch (failure: IllegalStateException) {
                if (failure.message?.contains("audio_quality:") != true) throw failure
                val logicalId = target.getString("logical_utterance_id")
                check(qualityRetried.add(logicalId)) {
                    "Audio screening flagged this passage twice. Its recording was not adopted. Open the passage and choose Say it again to try another recording."
                }
                val correction =
                    JSONObject()
                        .put("correction_id", UUID.randomUUID().toString())
                        .put("logical_target_id", logicalId)
                        .put("kind", "regenerate")
                        .put("value", "quality-retry-${UUID.randomUUID()}")
                        .put("made_at", java.time.Instant.now().toString())
                        .put(
                            "anchor",
                            ReaderLibrary.anchor(composition, book, currentSnapshot, target),
                        )
                val receipt =
                    composition.command(
                        book.getString("id"),
                        "correct",
                        JSONObject().put("correction", correction),
                    )
                check(
                    receipt
                        .getJSONObject("result")
                        .getJSONArray("affected_utterance_ids")
                        .length() > 0
                ) {
                    "Audio screening flagged this passage, but its retry could not be placed. Review the passage before retrying."
                }
                status(
                    "preparing",
                    "Audio screening flagged a recording; trying one new variant",
                    publishPlaylist().length(),
                    utterances.length(),
                )
                continue@preparation
            }
            currentCoroutineContext().ensureActive()
            composition.command(
                book.getString("id"),
                "accept_artifacts",
                JSONObject()
                    .put("artifacts", JSONArray().put(renderRef))
                    .put("input_artifacts", JSONArray(all)),
            )
            val timingRef =
                precomputedTimingRef
                    ?: run(
                            "voice",
                            "voice.timing",
                            JSONObject().put("take", takeRef).put("render_request", renderRef),
                        )
                        .first()
            val currentLogical =
                composition
                    .observeForUi(book.getString("id"))
                    .getJSONObject("snapshot")
                    .getJSONArray("utterances")
            val accepted =
                (0 until currentLogical.length())
                    .map { currentLogical.getJSONObject(it) }
                    .first { it.getString("script_utterance_id") == id }
            status("preparing", "Saving the next recording", operation = "conductor.adopt_take",
                chapterIndex = readingOrder.indexOf(target.getString("chapter_id")) + 1, chapterCount = readingOrder.size)
            composition.command(
                book.getString("id"),
                "adopt_take",
                JSONObject()
                    .put("logical_utterance_id", accepted.getString("logical_utterance_id"))
                    .put("take", takeRef)
                    .put("derivation_key", accepted.getString("wanted_key"))
                    .put("input_artifacts", JSONArray(all))
                    .put("timing", timingRef)
                    .put(
                        "quality",
                        JSONObject()
                            .put("accepted", true)
                            .put("diagnostic", false)
                            .put(
                                "reason",
                                if (neural)
                                    "Actual offline $voiceEngineLabel neural speech; app speech quality not reviewed"
                                else
                                    "Actual offline Android system voice; speech quality not reviewed",
                            ),
                    ),
            )
            val available = publishPlaylist()
            status(
                "preparing",
                WorkProgress.passagesReady(available.length()),
                available.length(),
                utterances.length(),
            )
        }
        book.put("grants", JSONArray(all)).put("source_sample_rates", sourceRates)
        composition.persist(book, activate = false)
        val ready = publishPlaylist().length()
        val freshBook = composition.current()?.takeIf { it.optString("id") == preparingBookId }
            ?: error("A different book is now open.")
        val freshSnapshot = composition.observeForUi(book.getString("id")).getJSONObject("snapshot")
        val nextChapter = nextPreparationChapter(freshBook, freshSnapshot)
        if (nextChapter != null && nextUnscripted(freshBook, freshSnapshot) == nextChapter) {
            status("preparing", "Preparing the next selected chapter", ready, utterances.length(), operation = "host.next_chapter")
            continuePreparation()
        } else if (ChapterPipeline.startNext(composition, book.getString("id"))) {
            handedOff = true
            restartRequested = false
        } else {
            offerNextSession(freshBook)
            status("ready", "Ready to listen", ready, utterances.length())
        }
    }

    /** The chosen chapters are ready: the reader may offer the next set of a long book. */
    private fun offerNextSession(book: JSONObject) {
        runCatching { SessionPlanner.writeOffer(composition, book) }
    }

    /** Window mode keeps only one Script and one work item live, including after process restart. */
    private suspend fun prepareWindows(
        book: JSONObject, libraryRef: JSONObject, selectedVoice: String, voiceWanted: Boolean, requestedVoice: String?,
        settings: JSONObject, neural: Boolean, engine: TextToSpeech?,
        voiceModule: String?, available: List<String>, run: (String, String, JSONObject, JSONObject, PassagePlace?) -> List<JSONObject>,
        prepareVoice: (String, JSONObject, JSONObject) -> (() -> List<JSONObject>),
        voiceWhere: () -> Where,
    ) {
        // The storyteller's voice: the listener's, else the one Voice suggests below.
        var voice = selectedVoice
        val unheld = composition.unheldModels(book)
        val id = book.getString("id")
        val order = ReaderLibrary.objects(book.getJSONObject("reading").getJSONArray("chapters")).map { it.getString("chapter_id") }
        // An explicitly completed step in this invocation's DAG, never an authority cache.
        var completedCandidateRegistration = false
        val assignment = book.optJSONObject("voice_assignment") ?: run {
            status("preparing", "Checking character inputs and choosing voices", operation = "host.parallel.voice_suggest_and_candidates")
            val suggest = prepareVoice("voice.suggest", JSONObject().put("cast_candidates", book.getJSONObject("candidates"))
                .put("voice_library", libraryRef), settings)
            val head = composition.windowHead(id)
            val outputs = if (head.getLong("cast_revision") == 0L) {
                val registration = JSONObject().put("artifacts", JSONArray().put(book.getJSONObject("candidates")))
                    .put("input_artifacts", JSONArray(composition.closure(book.getJSONObject("candidates")))).toString()
                currentCoroutineContext().ensureActive()
                check(composition.currentBookId() == id) { "A different book is now open." }
                val result = PreparationBarrier.joinScoped({
                    check(composition.currentBookId() == id) { "A different book is now open." }
                }, suggest) {
                    check(composition.currentBookId() == id) { "A different book is now open." }
                    composition.commandBounded(id, "accept_artifacts", JSONObject(registration))
                }
                completedCandidateRegistration = true
                result.first
            } else suggest()
            currentCoroutineContext().ensureActive()
            check(composition.currentBookId() == id) { "A different book is now open." }
            val proposal = outputs.first()
            val suggested = composition.artifact(proposal)
            VoiceGenders.narrator(if (voiceWanted) voice else null,
                suggested.optString("narrator_voice_id").takeIf { it.isNotEmpty() }, available)?.let { voice = it }
            composition.putJson(suggested.put("narrator_voice_id", voice))
        }
        // The immutable basis must survive a death between fragment adoption and the first take.
        book.put("voice_assignment", assignment).put("voice_library", book.optJSONObject("voice_library") ?: libraryRef)
            .put("voice", voice).put("sample_rate", settings.getInt("sample_rate"))
            .put("pcm_normalization", PlatformAudio.NORMALIZATION_VERSION)
        composition.persist(book, activate = false)
        if (requestedVoice != null) composition.commandBounded(id, "set_voice",
            JSONObject().put("logical_character_id", "narrator").put("voice_id", voice))
        // A restarted story (ADR 0021): its people's voices and the listener's place come back now.
        StoryRestart(composition).afterPlanning(id)
        var retriedLogical: String? = null
        val leftOut = mutableSetOf<String>()

        fun publish(knownHead: JSONObject): Pair<Int, Int> {
            val state = try { WindowReader(composition).read(knownHead) }
                catch (_: WindowReader.RevisionChanged) { return 0 to knownHead.getJSONObject("counts").getInt("utterances") }
            val entries = ReaderLibrary.playlist(id, state)
            NativeComposition.atomic(File(composition.home, "playlist.json"), entries.toString().toByteArray())
            return entries.length() to state.getJSONObject("window_head").getJSONObject("counts").getInt("utterances")
        }

        /** Waits, in this process, until the import worker has saved [chapterId]'s plan. */
        suspend fun awaitChapter(attempt: String, chapterId: String) {
            var goneSince: Long? = null
            while (true) {
                currentCoroutineContext().ensureActive()
                check(composition.currentBookId() == id) { "A different book is now open." }
                keepAwake.renew()
                val planned = composition.current()?.takeIf { it.optString("id") == id }
                    ?.let { saved -> ReaderLibrary.objects(saved.getJSONArray("chapter_plans")).any { it.getString("chapter_id") == chapterId } }
                    ?: false
                val reported = runCatching { JSONObject(File(composition.home, "imports/$attempt/status.json").readText()) }.getOrNull()
                val running = ChapterPipeline.running(this@PreparationService, "import")
                val now = android.os.SystemClock.elapsedRealtime()
                goneSince = if (running) null else goneSince ?: now
                when (val next = ChapterHandover.next(planned, reported?.optString("state"), reported?.optString("message"),
                    File(composition.home, "imports/$attempt/terminal").exists(), running, goneSince?.let { now - it } ?: 0)) {
                    ChapterHandover.Continue -> return
                    is ChapterHandover.Fail -> error(next.message)
                    ChapterHandover.Wait -> delay(1_000)
                }
            }
        }

        /**
         * One passage's Voice work: its render request, its take and the take's checks, then its timing.
         * Its synthesis runs where its render request was made ([place]).
         */
        suspend fun voicePassage(work: JSONObject, scriptRef: JSONObject, utterance: JSONObject, itemSettings: JSONObject,
                                 place: PassagePlace): Voiced {
            fun prepare(at: PassagePlace) =
                run("voice", "voice.prepare", JSONObject().put("script", scriptRef).put("utterance_id", utterance.getString("utterance_id")), itemSettings, at)
                    .first { it.getString("schema_id") == "whisperbook.render_request" }
            fun synthesizeNeural(ref: JSONObject, at: PassagePlace) =
                timedSynthesis { run("voice", "voice.synthesize", JSONObject().put("render_request", ref), itemSettings, at) }
                    .first { it.getString("schema_id") == "whisperbook.take" }
            val held = if (work.getString("operation_id") == "voice.synthesize") work.getJSONObject("payload").getJSONObject("render_request") else null
            if (neural && held == null) {
                // Single-trip voice.render (prepare + synthesize + timing in 1 IPC/HTTP call, ADR 0025).
                val outputs =
                    timedSynthesis {
                        run(
                            "voice",
                            "voice.render",
                            JSONObject()
                                .put("script", scriptRef)
                                .put("utterance_id", utterance.getString("utterance_id"))
                                .put("return_timing", true),
                            itemSettings,
                            place,
                        )
                    }
                val renderRef = outputs.first { it.getString("schema_id") == "whisperbook.render_request" }
                val takeRef = outputs.first { it.getString("schema_id") == "whisperbook.take" }
                val timingRef =
                    outputs.firstOrNull { it.getString("schema_id") == "whisperbook.timing" }
                        ?: prepareVoice("voice.timing", JSONObject().put("take", takeRef).put("render_request", renderRef), itemSettings)().first()
                val render = composition.artifact(renderRef)
                val audioBytes = composition.objectFile(composition.artifact(takeRef).getJSONObject("audio")).readBytes()
                verifyAndRecordTakeAudio(audioBytes, itemSettings, render, null)
                return Voiced(renderRef, takeRef, timingRef)
            }
            val (renderRef, neuralTake) =
                if (!neural) (held ?: prepare(place)) to null
                else PassagePlace.voiceHeld(place, held!!, ::prepare, ::synthesizeNeural)
            val render = composition.artifact(renderRef)
            val takeRef = if (neural) {
                val take = neuralTake!!
                val audio = composition.objectFile(composition.artifact(take).getJSONObject("audio")).readBytes()
                verifyAndRecordTakeAudio(audio, itemSettings, render, null)
                take
            } else {
                val wav = File(composition.cacheDir(), "${UUID.randomUUID()}.wav")
                try {
                    val systemVoice = engine!!.voices.firstOrNull { it.name == render.getString("preset_id") }
                        ?: error("The voice assigned to this passage is no longer installed.")
                    check(engine.setVoice(systemVoice) == TextToSpeech.SUCCESS) { "The assigned offline voice is unavailable." }
                    timedSynthesis { withTimeout(90_000) { synthesize(engine, render.getString("engine_text"), wav) } }
                    val synthesisJob = currentCoroutineContext()[Job]
                    val bytes = PlatformAudio.normalizeWav(wav.readBytes(), itemSettings.getInt("sample_rate")) { synthesisJob?.isActive == false }
                    val info = WavInfo.parse(bytes)
                    madeAudio(info)
                    AudioScreening.requireAcceptable(bytes, render.getString("engine_text"), null, AudioScreening.DurationRule.SYSTEM_SPEECH)
                    currentCoroutineContext().ensureActive()
                    val audio = composition.put(bytes, "whisperbook.audio_bytes", "audio/wav")
                    composition.putJson(NativeComposition.envelope("take").put("render_request", renderRef).put("audio", audio)
                        .put("take_id", UUID.randomUUID().toString()).put("sample_rate", info.sampleRate).put("channels", info.channels)
                        .put("sample_frames", info.frames).put("encoding", "wav").put("variant_id", render.getString("variant_id")))
                } finally { wav.delete() }
            }
            currentCoroutineContext().ensureActive()
            val timing = prepareVoice("voice.timing", JSONObject().put("take", takeRef).put("render_request", renderRef), itemSettings)().first()
            return Voiced(renderRef, takeRef, timing)
        }

        /**
         * [voicePassage], where it can finish: a passage the server prepared that must now be voiced on
         * this phone is prepared again here first ([PassagePlace.voiced]).
         */
        suspend fun voiceWork(work: JSONObject, scriptRef: JSONObject, utterance: JSONObject, itemSettings: JSONObject): Voiced =
            PassagePlace.voiced(onMoved = { moved ->
                android.util.Log.i("WhisperbookPreparation", "Preparing a passage again: it was prepared at ${moved.madeAt} and is voiced at ${moved.now}")
            }) { place -> voicePassage(work, scriptRef, utterance, itemSettings, place) }

        // One long-lived thread for the Voice work, so that the next passage is voiced while this one's
        // Conductor commands run on the loop's (whisperbook-speaker-model, phase 4, step 3).
        val laneThreads = java.util.concurrent.Executors.newSingleThreadExecutor { Thread(it, "whisperbook-voice-lane") }
        val lane = laneThreads.asCoroutineDispatcher()
        var aheadKey: String? = null
        var settingsBeforeAhead: JSONObject? = null
        // Preparation makes audio faster than it is heard: it waits while the phone is hot.
        val heat = HeatPace.of(this@PreparationService)
        var counted: Lookahead<Voiced>? = null
        try {
            Lookahead.scoped<Voiced>(lane) lanes@{ lookahead ->
                counted = lookahead
                preparation@ while (true) {
                    currentCoroutineContext().ensureActive()
                    check(composition.currentBookId() == preparingBookId) { "A different book is now open." }
                    composition.requireStorage(8L * 1024 * 1024)
                    val fresh = composition.current()?.takeIf { it.optString("id") == id } ?: error("A different book is now open.")
                    val head = composition.windowHead(id)
                    try {
                        val requestedChapter = fresh.optString("requested_chapter_id").takeIf { it.isNotEmpty() }
                        var requestedStartCovered = false
                        if (requestedChapter != null) {
                            val through = composition.windowItems(head, "chapters").firstOrNull { it.getString("chapter_id") == requestedChapter }
                                ?.getJSONObject("coverage")?.getLong("accepted_through") ?: 0L
                            val first = composition.windowItems(head, "utterances", requestedChapter)
                                .firstOrNull { it.getJSONObject("utterance").optBoolean("included", true) }
                            requestedStartCovered = first != null && first.getLong("ordinal") < through
                            if (requestedStartCovered) {
                                composition.consumeChapterRequest(id, requestedChapter,
                                    fresh.optString("requested_chapter_token").takeIf { it.isNotEmpty() && it != "null" },
                                    first!!.getJSONObject("utterance").getString("logical_utterance_id"))
                                // Success consumed it; failure means the token/book changed. In both cases
                                // refresh authority and metadata before choosing any further work.
                                continue@preparation
                            }
                        }
                        // The second item, if any, is voiced while the first one's commands run.
                        val workPage = composition.windowPage(head, "work", maxItems = 2)
                        if (workPage.optBoolean("reset_required")) continue@preparation
                        check(workPage.optBoolean("runnable")) { "Preparation is paused by your device’s background or temperature conditions." }
                        val work = workPage.getJSONArray("items").optJSONObject(0)
                        val playbackLocator = head.optJSONObject("playback_locator")
                        val planningLocator = head.optJSONObject("planning_locator")
                        val currentChapter = (planningLocator ?: playbackLocator)?.optString("chapter_id")
                        if (noticePlace == null) placeOf(fresh, currentChapter)?.let { noticePlace = it }
                        fun nextGap(row: JSONObject, from: Long?): WindowGapOrder.Gap? {
                            val coverage = row.getJSONObject("coverage")
                            val total = coverage.opt("total_utterances").let { (it as? Number)?.toLong() }
                            val ranges = composition.windowItems(head, "fragments", row.getString("chapter_id")).map {
                                val manifest = composition.artifact(it)
                                WindowGapOrder.Range(manifest.getLong("start_ordinal"), manifest.getLong("end_ordinal"))
                            }
                            return WindowGapOrder.nextGap(coverage.getLong("accepted_through"), total, from, ranges)
                        }
                        var forwardExhausted = false
                        if (work == null && requestedChapter == null && planningLocator == null && playbackLocator != null) {
                            val current = composition.windowItems(head, "chapters").firstOrNull { it.getString("chapter_id") == currentChapter }
                            if (current != null) forwardExhausted = nextGap(current, playbackLocator.getLong("ordinal")) == null
                        }
                        val rank = WindowGapOrder.chapterOrder(order, currentChapter, forwardExhausted)
                        var nextChapter: JSONObject? = null
                        if (WindowGapOrder.planBeforeWork(work != null, requestedChapter != null, planningLocator != null)) {
                            for (chapter in composition.windowItems(head, "chapters")) {
                                if (!chapter.getBoolean("selected") || chapter.getJSONObject("coverage").getBoolean("complete")) continue
                                val old = nextChapter
                                if (chapter.getString("chapter_id") == requestedChapter || old == null ||
                                    (old.getString("chapter_id") != requestedChapter && rank.indexOf(chapter.getString("chapter_id")) < rank.indexOf(old.getString("chapter_id"))))
                                    nextChapter = chapter
                            }
                        }
                        val needsRequested = !requestedStartCovered && requestedChapter != null && nextChapter?.getString("chapter_id") == requestedChapter
                        val waitingGap = planningLocator != null && nextChapter?.getString("chapter_id") == planningLocator.getString("chapter_id")
                        if (nextChapter != null && WindowGapOrder.planBeforeWork(work != null, needsRequested, waitingGap)) {
                            val chapterId = nextChapter.getString("chapter_id")
                            val chapter = ReaderLibrary.objects(fresh.getJSONArray("chapter_plans")).firstOrNull { it.getString("chapter_id") == chapterId }
                            if (chapter == null) {
                                val allowParallel = PipelineGovernor.of(this@PreparationService).allowParallelLocal()
                                val attempt =
                                    if (allowParallel) ChapterPipeline.attemptNext(composition, id, preparationStays = true)
                                    else null
                                if (attempt != null) {
                                    placeOf(fresh, chapterId)?.let { noticePlace = it }
                                    status("preparing", "Understanding who speaks in the next chosen chapter", operation = "host.chapter_import")
                                    // Meanwhile this worker checks the files the chapter's first acceptance reads, and has
                                    // Cast read what its reconciliation will, each of which it would otherwise do only once
                                    // the import is done. Both leave warm caches only, side by side; a failure here is the
                                    // acceptance's to report. They run at background priority: on a 4-core emulator, at
                                    // normal priority, they made the import itself 7–9 s slower. The worker does not wait
                                    // for them once the chapter is attributed, only before it accepts new characters
                                    // (WarmUps; whisperbook-speaker-model, phase 4, step 5, and the merge queue's P5).
                                    val roots = ChapterHandover.warmRoots(fresh.optJSONObject("candidates"),
                                        head.optLong("cast_revision"), head.optJSONObject("cast_snapshot_ref"))
                                    val warming = warmUps.start(
                                        {
                                            val started = SystemClock.elapsedRealtime()
                                            val checked = runCatching { atBackgroundPriority { composition.closure(roots).size } }
                                            val ms = SystemClock.elapsedRealtime() - started
                                            android.util.Log.i("WhisperbookPreparation", checked.fold(
                                                { "Checked $it files for the chapter's characters in $ms ms, while it was attributed" },
                                                { "Could not check the chapter's character files ahead (${it.javaClass.simpleName}, $ms ms)" }))
                                        },
                                        {
                                            val started = SystemClock.elapsedRealtime()
                                            val warmed = runCatching { atBackgroundPriority { composition.warmCastReconcile(id) } }
                                            val ms = SystemClock.elapsedRealtime() - started
                                            android.util.Log.i("WhisperbookPreparation", warmed.fold(
                                                { answer -> if (answer.optBoolean("ok"))
                                                    "Warmed Cast for the chapter's characters: ${answer.optInt("mention_sets")} mention sets in $ms ms, while it was attributed"
                                                    else "Could not warm Cast ahead (${answer.optJSONObject("error")?.optString("code")}, $ms ms)" },
                                                { "Could not warm Cast ahead (${it.javaClass.simpleName}, $ms ms)" }))
                                        },
                                    )
                                    if (!warming) android.util.Log.i("WhisperbookPreparation", "The last chapter's warm-ups still run; none started for this one")
                                    awaitChapter(attempt, chapterId)
                                    // The import no longer needs the cores: what is left of the warm-ups is in this
                                    // worker's way now, so it runs at normal priority (the merge queue's P5).
                                    val hurried = warmUps.hurry()
                                    android.util.Log.i("WhisperbookPreparation", "Chapter $chapterId attributed; preparation goes on in this process" +
                                        if (hurried > 0) "; $hurried warm-ups still running, now at normal priority" else "")
                                    restartBookId = id
                                    nextVoice = requestedVoice
                                    restartRequested = true
                                    return@lanes
                                }
                                handedOff = ChapterPipeline.startNext(composition, id)
                                check(handedOff) { "This chapter’s character analysis is not available. Retry preparation." }
                                restartRequested = false
                                return@lanes
                            }
                            val index = order.indexOf(chapterId) + 1
                            placeOf(fresh, chapterId)?.let { noticePlace = it }
                            val coverage = nextChapter.getJSONObject("coverage")
                            noticeWithin = coverage.optLong("total_utterances").takeIf { it > 0 }
                                ?.let { coverage.optLong("accepted_through").toDouble() / it }
                            status("preparing", "Keeping character choices", operation = "host.window_cast", chapterIndex = index, chapterCount = order.size)
                            val used = WindowPlanningInputs.usedCandidateIds(composition.objectFile(chapter.getJSONObject("attribution")).bufferedReader())
                            if (head.getLong("cast_revision") == 0L) {
                                if (!completedCandidateRegistration) {
                                    composition.commandBounded(id, "accept_artifacts", JSONObject().put("artifacts", JSONArray().put(book.getJSONObject("candidates")))
                                        .put("input_artifacts", JSONArray(composition.closure(book.getJSONObject("candidates")))))
                                    completedCandidateRegistration = true
                                }
                                val labels = WindowPlanningInputs.candidateLabels(composition.objectFile(book.getJSONObject("candidates")).bufferedReader(), used)
                                status("preparing", "Saving character choices", operation = "conductor.accept_cast", chapterIndex = index, chapterCount = order.size)
                                composition.commandBounded(id, "accept_cast", JSONObject().put("proposal", book.getJSONObject("candidates"))
                                    .put("base_revision", composition.windowHead(id).getLong("revision"))
                                    .put("characters", JSONArray(labels.map { candidate -> JSONObject().put("candidate_id", candidate.candidateId)
                                        .put("logical_character_id", "character-${candidate.candidateId}").put("aliases", JSONArray(candidate.labels)) })))
                                continue@preparation
                            }
                            val unbound = used.toMutableSet()
                            for (binding in composition.windowItems(head, "candidate_bindings"))
                                unbound.remove(binding.getString("candidate_id"))
                            if (unbound.isNotEmpty()) {
                                // One reconciliation for every new character of the chapter, not one each. It reads what
                                // the warm-ups started beside the import read, so it waits for those still running.
                                val waited = warmUps.await()
                                if (waited > 0) android.util.Log.i("WhisperbookPreparation", "Waited $waited ms for the warm-ups before accepting the chapter's characters")
                                currentCoroutineContext().ensureActive()
                                composition.acceptCharacterProposals(id, unbound.toList())
                                continue@preparation
                            }
                            val inputs = JSONObject().put("reading_book", book.getJSONObject("reading_ref"))
                                .put("segmentation", chapter.getJSONObject("segmentation")).put("attribution", chapter.getJSONObject("attribution"))
                                .put("voice_assignment", assignment)
                            val from = when {
                                chapterId == requestedChapter -> null
                                planningLocator?.optString("chapter_id") == chapterId -> planningLocator.getLong("ordinal")
                                !forwardExhausted && playbackLocator?.optString("chapter_id") == chapterId -> playbackLocator.getLong("ordinal")
                                else -> null
                            }
                            val gap = nextGap(nextChapter, from) ?: continue@preparation
                            status("preparing", "Preparing the next part of chapter $index", operation = "conductor.plan_window", chapterIndex = index, chapterCount = order.size)
                            val outputs = run("conductor", "conductor.plan_window", JSONObject(inputs.toString())
                                .put("start_ordinal", gap.start).put("max_utterances", gap.maximumUtterances).put("max_script_bytes", WindowReader.MAX_BYTES), settings, null)
                            val fragment = outputs.single { it.getString("schema_id") == "whisperbook.script_fragment" }
                            val manifest = composition.artifact(fragment)
                            val scriptRef = manifest.getJSONObject("script")
                            check(scriptRef.getLong("byte_length") <= WindowReader.MAX_BYTES)
                            check(composition.artifact(scriptRef).getJSONArray("utterances").length() <= 64)
                            status("preparing", "Checking the next part’s saved inputs", operation = "host.grants.fragment", chapterIndex = index, chapterCount = order.size)
                            val grants = composition.closure(fragment, unheld)
                            val registrationHead = composition.windowHead(id)
                            val registrationPage = composition.windowPage(registrationHead, "chapters", chapter = chapterId, maxItems = 1)
                            if (registrationPage.optBoolean("reset_required")) continue@preparation
                            val registeredChapter = registrationPage.getJSONArray("items").optJSONObject(0)
                                ?: error("This chapter is no longer available.")
                            val roots = WindowInputRegistration.requiredRoots(registrationHead, registeredChapter, manifest, inputs)
                            if (roots.isNotEmpty()) {
                                status("preparing", "Saving the chapter’s inputs", operation = "native.accept_window_inputs", chapterIndex = index, chapterCount = order.size, grantsCount = grants.size)
                                composition.commandBounded(id, "accept_artifacts", JSONObject().put("artifacts", JSONArray(roots))
                                    .put("input_artifacts", JSONArray(grants)))
                            }
                            currentCoroutineContext().ensureActive()
                            check(composition.currentBookId() == id) { "A different book is now open." }
                            status("preparing", "Saving the next part of chapter $index", operation = "conductor.adopt_script_fragment", chapterIndex = index, chapterCount = order.size)
                            composition.commandBounded(id, "adopt_script_fragment", JSONObject().put("fragment", fragment).put("input_artifacts", JSONArray(grants)))
                            continue@preparation
                        }
                        if (work == null) {
                            val (ready, total) = publish(head)
                            offerNextSession(fresh)
                            status("ready", "Ready to listen", ready, total)
                            return@lanes
                        }
                        val scriptRef = work.getJSONObject("payload").optJSONObject("script")
                            ?: work.getJSONObject("payload").optJSONObject("render_request")?.let { composition.artifact(it).getJSONObject("script") }
                            ?: error("The library did not identify this passage’s exact Script.")
                        val utterance = WindowPlanningInputs.scriptUtterance(composition.objectFile(scriptRef).bufferedReader(), work.getString("script_utterance_id"))
                            ?: error("This passage is missing from its exact Script.")
                        if (!UnspeakablePassages.hasSomethingToSay(utterance.getString("text"))) {
                            val logicalId = work.getString("logical_utterance_id")
                            val page = composition.windowPage(composition.windowHead(id), "utterances", maxItems = 1, anchorLogicalId = logicalId)
                            if (page.optBoolean("reset_required")) continue@preparation
                            val target = page.getJSONArray("items").getJSONObject(0).getJSONObject("utterance")
                            check(target.getString("logical_utterance_id") == logicalId) { "This passage is missing from the book." }
                            check(leftOut.add(logicalId)) { UnspeakablePassages.NOT_LEFT_OUT }
                            UnspeakablePassages.leaveOut(composition, book, composition.observeForUi(id).getJSONObject("snapshot"), target)
                            continue@preparation
                        }
                        val key = PassageWork.key(work)
                        val preparedAhead = aheadKey == key
                        // Work voiced ahead for another item is dropped: the loop's settings go back to before it.
                        if (aheadKey != null && !preparedAhead) {
                            PassageWork.restore(settings, settingsBeforeAhead!!)
                            android.util.Log.i("WhisperbookPreparation", "Dropped the voice work done ahead: the next work item changed")
                        }
                        aheadKey = null
                        val itemSettings = if (preparedAhead) null else PassageWork.applySettings(settings, work)
                        val priorReady = runCatching { JSONObject(File(composition.home, "preparation.json").readText()).optInt("ready") }.getOrDefault(0)
                        val total = head.getJSONObject("counts").getInt("utterances")
                        // Asked once for this passage: routing reads what is already known about the server.
                        val voicePlace = voiceWhere()
                        if (!preparedAhead) {
                            // Only voicing on this phone heats it: a passage voiced by a server is not paced.
                            var cooled = false
                            val paced = heat.before(voicePlace, onHot = {
                                cooled = true
                                status("preparing", "Letting the phone cool down", priorReady, total, operation = "host.heat_pace")
                            }, onRest = { android.util.Log.i("WhisperbookPreparation", "Rested $it ms before voicing") })
                            if (cooled) android.util.Log.i("WhisperbookPreparation", "Waited $paced ms for the phone to cool")
                        }
                        status("preparing", "Preparing the next passage", priorReady, total, operation = "voice.prepare")
                        val voiced = try {
                            lookahead.take(key) { voiceWork(work, scriptRef, utterance, itemSettings!!) }
                        } catch (failure: IllegalStateException) {
                            if (failure.message?.contains("audio_quality:") != true) throw failure
                            val logicalId = work.getString("logical_utterance_id")
                            check(retriedLogical != logicalId) { "Audio screening flagged this passage twice. Review it before retrying." }
                            retriedLogical = logicalId
                            val view = composition.observeForUi(id).getJSONObject("snapshot")
                            val target = composition.windowItems(composition.windowHead(id), "utterances").first {
                                it.getJSONObject("utterance").getString("logical_utterance_id") == logicalId }.getJSONObject("utterance")
                            composition.commandBounded(id, "correct", JSONObject().put("correction", JSONObject()
                                .put("correction_id", UUID.randomUUID().toString()).put("logical_target_id", logicalId).put("kind", "regenerate")
                                .put("value", "quality-retry-${UUID.randomUUID()}").put("made_at", java.time.Instant.now().toString())
                                .put("anchor", ReaderLibrary.anchor(composition, book, view, target))))
                            continue@preparation
                        }
                        currentCoroutineContext().ensureActive()
                        check(composition.currentBookId() == id) { "A different book is now open." }
                        // The next passage is voiced on its lane while this one's commands run. It is used only if
                        // the next item is still the same when its turn comes; otherwise it is dropped.
                        workPage.getJSONArray("items").optJSONObject(1)?.let { following ->
                            val followingScript = following.getJSONObject("payload").optJSONObject("script")
                                ?: following.getJSONObject("payload").optJSONObject("render_request")?.let { composition.artifact(it).getJSONObject("script") }
                            val followingUtterance = followingScript?.let {
                                WindowPlanningInputs.scriptUtterance(composition.objectFile(it).bufferedReader(), following.getString("script_utterance_id"))
                            }
                            // A hot phone voices nothing ahead: the next passage waits for it to cool first. A warm one
                            // rests first, on the voice lane, so that the load falls gradually.
                            if (followingScript != null && followingUtterance != null &&
                                UnspeakablePassages.hasSomethingToSay(followingUtterance.getString("text")) &&
                                !(voicePlace == Where.LOCAL && heat.hot())) {
                                settingsBeforeAhead = JSONObject(settings.toString())
                                val followingSettings = PassageWork.applySettings(settings, following)
                                val followingKey = PassageWork.key(following)
                                aheadKey = followingKey
                                val rest = if (voicePlace == Where.LOCAL) heat.rest() else 0L
                                lookahead.start(followingKey) {
                                    if (rest > 0) {
                                        android.util.Log.i("WhisperbookPreparation", "Rested $rest ms before voicing")
                                        delay(rest)
                                    }
                                    voiceWork(following, followingScript, followingUtterance, followingSettings)
                                }
                            }
                        }
                        val registration = JSONObject().put("artifacts", JSONArray().put(voiced.renderRef))
                            .put("input_artifacts", JSONArray(composition.closure(voiced.renderRef, unheld)))
                        status("preparing", "Checking and finishing the next recording", priorReady, total, operation = "conductor.accept_artifacts")
                        composition.commandBounded(id, "accept_artifacts", registration)
                        currentCoroutineContext().ensureActive()
                        check(composition.currentBookId() == id) { "A different book is now open." }
                        val currentWork = composition.windowPage(composition.windowHead(id), "work", maxItems = 1)
                        if (currentWork.optBoolean("reset_required")) continue@preparation
                        val target = currentWork.getJSONArray("items").optJSONObject(0) ?: continue@preparation
                        // Accepting a RenderRequest realizes its key. Compare the stable semantic key,
                        // then adopt the fresh wanted key; unrelated replacement work must win instead.
                        if (target.getString("logical_utterance_id") != work.getString("logical_utterance_id") ||
                            target.getString("semantic_key") != work.getString("semantic_key")) continue@preparation
                        check(composition.currentBookId() == id) { "A different book is now open." }
                        status("preparing", "Saving the next recording", operation = "conductor.adopt_take")
                        composition.commandBounded(id, "adopt_take", JSONObject().put("logical_utterance_id", target.getString("logical_utterance_id"))
                            .put("take", voiced.takeRef).put("derivation_key", target.getString("wanted_key"))
                            .put("input_artifacts", JSONArray(composition.closure(listOf(voiced.takeRef, voiced.timing), unheld)))
                            .put("timing", voiced.timing).put("quality", JSONObject().put("accepted", true).put("diagnostic", false)
                                .put("reason", if (neural) "Actual offline ${if (voiceModule == "voice-fr") "Piper French" else "Supertonic 3"} neural speech; app speech quality not reviewed"
                                    else "Actual offline Android system voice; speech quality not reviewed")))
                        val (ready, readyTotal) = publish(composition.windowHead(id))
                        status("preparing", WorkProgress.passagesReady(ready), ready, readyTotal)
                    } catch (_: WindowReader.RevisionChanged) {
                        // Discard the current page and restart from an authoritative head; no merged revisions.
                    }
                }
            }
        } finally {
            laneThreads.shutdown()
            // Seen when preparation ends by itself; a stopped service's process is gone before this runs.
            counted?.counts?.let { android.util.Log.i("WhisperbookPreparation", "Voice work done ahead: used ${it.used}, dropped ${it.dropped}") }
        }
    }

    /** One passage's Voice work, done on the voice lane: what its Conductor commands need. */
    private class Voiced(val renderRef: JSONObject, val takeRef: JSONObject, val timing: JSONObject)

    /** Validates both Ogg/Opus (`audio/ogg`) and PCM16 WAV (`audio/wav`) takes cleanly. */
    private fun verifyAndRecordTakeAudio(
        audioBytes: ByteArray,
        itemSettings: JSONObject,
        render: JSONObject,
        sourceRates: JSONArray?,
    ) {
        val sem = render.optJSONObject("semantic_settings") ?: render.optJSONObject("settings")
        if (AudioScreening.isOggOpus(audioBytes)) {
            val (rate, frames) = AudioScreening.parseOggOpusDuration(audioBytes)
            check(frames > 0) { "Neural speech returned an empty Ogg/Opus take." }
            audioMs.addAndGet(frames * 1000 / rate)
            sourceRates?.put(rate)
        } else {
            val info = WavInfo.parse(audioBytes)
            check(info.sampleRate == itemSettings.getInt("sample_rate") && info.frames > 0) {
                "Neural speech returned an incompatible WAV."
            }
            madeAudio(info)
            sourceRates?.put(info.sampleRate)
        }
        AudioScreening.requireAcceptable(
            audioBytes,
            render.getString("engine_text"),
            AudioScreening.speedFactor(sem),
        )
    }

    override fun onDestroy() {
        scope.cancel()
        keepAwake.release()
        statusChannel.kill()
        runCatching { NativeBridge.releaseModels("voice") }
        tts?.stop()
        tts?.shutdown()
        pending.clear()
        super.onDestroy()
        android.os.Process.killProcess(android.os.Process.myPid())
    }
}

private fun NativeComposition.cacheDir() = File(home, "temporary").apply { mkdirs() }

/** Runs [work] at background priority on this (pooled) thread, then gives the thread its priority back. */
private inline fun <T> atBackgroundPriority(work: () -> T): T {
    val previous = android.os.Process.getThreadPriority(android.os.Process.myTid())
    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
    try {
        return work()
    } finally {
        android.os.Process.setThreadPriority(previous)
    }
}

data class WavInfo(val sampleRate: Int, val channels: Int, val bits: Int, val frames: Long) {
    companion object {
        fun parse(bytes: ByteArray): WavInfo {
            require(
                bytes.size >= 44 && String(bytes, 0, 4) == "RIFF" && String(bytes, 8, 4) == "WAVE"
            ) {
                "Speech engine did not produce a WAV file."
            }
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            var offset = 12
            var rate = 0
            var channels = 0
            var bits = 0
            var size = 0
            while (offset + 8 <= bytes.size) {
                val id = String(bytes, offset, 4)
                val length = b.getInt(offset + 4)
                require(length >= 0 && offset.toLong() + 8 + length <= bytes.size)
                if (id == "fmt ") {
                    require(length >= 16 && b.getShort(offset + 8).toInt() == 1)
                    channels = b.getShort(offset + 10).toInt()
                    rate = b.getInt(offset + 12)
                    bits = b.getShort(offset + 22).toInt()
                }
                if (id == "data") size = length
                offset += 8 + length + (length % 2)
            }
            require(rate in 8000..48000 && channels > 0 && bits > 0 && size > 0)
            return WavInfo(rate, channels, bits, size.toLong() / (channels * bits / 8))
        }
    }
}
