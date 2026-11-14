package com.whisperbook.modular

import android.app.*
import android.content.Intent
import android.os.*
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.app.NotificationCompat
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
    private val pending = ConcurrentHashMap<String, kotlin.coroutines.Continuation<Unit>>()
    private var job: Job? = null
    private var preparingBookId: String? = null
    @Volatile private var restartRequested = false
    private var nextVoice: String? = null

    override fun onBind(intent: Intent?) = null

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
        startForeground(
            10,
            NotificationCompat.Builder(this, "preparation")
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setContentTitle("Preparing your book")
                .setContentText("You can keep reading while audio is prepared.")
                .setOngoing(true)
                .build(),
        )
        val voice = intent?.getStringExtra("voice")
        if (job != null && job?.isCompleted != true) {
            nextVoice = voice
            restartRequested = true
            job?.cancel()
            return START_NOT_STICKY
        }
        begin(voice)
        return START_NOT_STICKY
    }

    private fun begin(voice: String?) {
        job =
            scope.launch {
                try {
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
                        if (restartRequested) {
                            restartRequested = false
                            begin(nextVoice)
                        } else {
                            stopForeground(STOP_FOREGROUND_REMOVE)
                            stopSelf()
                        }
                    }
                }
            }
    }

    private fun status(state: String, message: String, ready: Int = 0, total: Int = 0) {
        if (preparingBookId != null && composition.current()?.optString("id") != preparingBookId)
            return
        NativeComposition.atomic(
            File(composition.home, "preparation.json"),
            JSONObject()
                .put("state", state)
                .put("message", message)
                .put("ready", ready)
                .put("total", total)
                .put("updated_at", System.currentTimeMillis())
                .toString()
                .toByteArray(),
        )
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
        val packs = ModelPacks(this)
        val neural = packs.selected("voice")
        status(
            "preparing",
            if (neural) "Loading neural voices…" else "Finding an offline system voice…",
        )
        val book = composition.current() ?: error("Import a book first.")
        preparingBookId = book.getString("id")
        val language = book.getString("language")
        val engine = if (neural) null else engine()
        data class Choice(val name: String, val language: String, val label: String)
        val voices: List<Choice>
        val settings: JSONObject
        if (neural) {
            check(packs.installed("voice")) {
                "Open Models and download Neural voices, or explicitly select Android system voices."
            }
            voices =
                (0..9).map {
                    Choice(
                        it.toString(),
                        language,
                        if (it < 5) "Supertonic F${it + 1}" else "Supertonic M${it - 4}",
                    )
                }
            settings = JSONObject(packs.catalog("voice").getJSONObject("settings").toString())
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
                installed.map { Choice(it.name, it.locale.toLanguageTag(), it.locale.displayName) }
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
            settings =
                JSONObject()
                    .put(
                        "sample_rate",
                        book.optInt("sample_rate", PlatformAudio.DEFAULT_SAMPLE_RATE),
                    )
                    .put("rate_wpm", 175)
                    .put("voice_binding_version", "android-${PlatformAudio.NORMALIZATION_VERSION}")
                    .put("platform_voice_fingerprint", fingerprint)
                    .put("system_engine_version", "${engine.defaultEngine}:${engineVersion}")
        }
        val selected =
            voices.firstOrNull { it.name == (requestedVoice ?: book.optString("voice")) }
                ?: voices.firstOrNull()
                ?: error(
                    "No offline ${if (language == "fr") "French" else "English"} system voice is installed. Add one in Android speech settings or install Neural voices in Models."
                )
        val grants = book.getJSONArray("grants")
        val all = (0 until grants.length()).map { grants.getJSONObject(it) }.toMutableList()
        val library =
            NativeComposition.envelope("voice_library")
                .put(
                    "voices",
                    JSONArray(
                        voices.map {
                            JSONObject()
                                .put("voice_id", it.name)
                                .put(
                                    "engine_id",
                                    if (neural) "supertonic3" else "android-system-tts",
                                )
                                .put("preset_id", it.name)
                                .put("language", it.language)
                                .put(
                                    "license",
                                    if (neural) packs.catalog("voice").getString("license")
                                    else
                                        "Installed Android system voice; platform engine license; not redistributed",
                                )
                                .put(
                                    "model_assets",
                                    if (neural) JSONArray(packs.refs("voice")) else JSONArray(),
                                )
                        }
                    ),
                )
        val libraryRef = composition.putJson(library)
        all.add(libraryRef)
        if (neural) all.addAll(packs.refs("voice"))
        fun run(module: String, operation: String, payload: JSONObject): List<JSONObject> {
            val output =
                composition.invoke(
                    module,
                    operation,
                    payload,
                    all,
                    if (module == "voice") settings else JSONObject(),
                )
            all.addAll(output)
            return output
        }
        // Explicit selected voice is frozen in an immutable assignment input.
        val proposal =
            run(
                    "voice",
                    "voice.suggest",
                    JSONObject()
                        .put("cast_candidates", book.getJSONObject("candidates"))
                        .put("voice_library", libraryRef),
                )
                .first()
        val assignment = composition.artifact(proposal).put("narrator_voice_id", selected.name)
        val assignments = assignment.getJSONArray("assignments")
        for (i in 0 until assignments.length()) assignments
            .getJSONObject(i)
            .put("voice_id", selected.name)
        val assignmentRef = composition.putJson(assignment)
        all.add(assignmentRef)
        val chapterPlans = book.getJSONArray("chapter_plans")
        val plannedScripts =
            (0 until chapterPlans.length()).map { n ->
                val chapter = chapterPlans.getJSONObject(n)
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
        composition.command(
            book.getString("id"),
            "set_profile",
            JSONObject().put("profile", composition.profile("voice", settings)),
        )
        composition.command(
            book.getString("id"),
            "accept_artifacts",
            JSONObject()
                .put("artifacts", JSONArray().put(book.getJSONObject("candidates")))
                .put("input_artifacts", JSONArray(all)),
        )
        val candidates =
            composition.artifact(book.getJSONObject("candidates")).getJSONArray("candidates")
        val castSnapshot = composition.observe(book.getString("id")).getJSONObject("snapshot")
        val castRevision = castSnapshot.getLong("revision")
        if (
            castSnapshot.optJSONObject("cast_proposal")?.optString("sha256") !=
                book.getJSONObject("candidates").getString("sha256")
        )
            composition.command(
                book.getString("id"),
                "accept_cast",
                JSONObject()
                    .put("proposal", book.getJSONObject("candidates"))
                    .put("base_revision", castRevision)
                    .put(
                        "characters",
                        JSONArray(
                            (0 until candidates.length()).map { n ->
                                val candidate = candidates.getJSONObject(n)
                                JSONObject()
                                    .put("candidate_id", candidate.getString("candidate_id"))
                                    .put(
                                        "logical_character_id",
                                        "character-${candidate.getString("candidate_id")}",
                                    )
                                    .put("aliases", candidate.getJSONArray("labels"))
                            }
                        ),
                    ),
            )
        composition.command(
            book.getString("id"),
            "accept_artifacts",
            JSONObject()
                .put("artifacts", JSONArray(plannedScripts))
                .put("input_artifacts", JSONArray(all)),
        )
        val snapshot = composition.observe(book.getString("id")).getJSONObject("snapshot")
        val effectiveScripts = snapshot.getJSONObject("script_refs")
        val utterancePairs = mutableListOf<Pair<JSONObject, JSONObject>>()
        for (n in 0 until chapterPlans.length()) {
            val chapterId = chapterPlans.getJSONObject(n).getString("chapter_id")
            val ref = effectiveScripts.getJSONObject(chapterId)
            for (dependency in composition.closure(ref)) if (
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
            val view =
                composition
                    .observe(book.getString("id"))
                    .getJSONObject("snapshot")
                    .getJSONArray("utterances")
            val entries = JSONArray()
            for (n in 0 until view.length()) {
                val u = view.getJSONObject(n)
                if (!u.optBoolean("included", true)) continue
                val adopted = u.optJSONObject("adopted_take") ?: continue
                entries.put(
                    JSONObject()
                        .put("book_id", book.getString("id"))
                        .put("utterance_id", u.getString("script_utterance_id"))
                        .put("logical_id", u.getString("logical_utterance_id"))
                        .put("text", u.getString("text"))
                        .put("audio", adopted.getJSONObject("audio"))
                        .put("take", adopted.getJSONObject("take"))
                        .put("timing", adopted.optJSONObject("timing"))
                        .put("sample_rate", adopted.getInt("sample_rate"))
                        .put("sample_frames", adopted.getLong("sample_frames"))
                )
            }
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
            .put("voice", selected.name)
            .put(
                "voices",
                JSONArray(
                    voices.map {
                        JSONObject()
                            .put("name", it.name)
                            .put("language", it.language)
                            .put("label", it.label)
                            .put("engine", if (neural) "Supertonic 3" else "Android system")
                    }
                ),
            )
        composition.persist(book)
        book
            .put("sample_rate", settings.getInt("sample_rate"))
            .put("pcm_normalization", PlatformAudio.NORMALIZATION_VERSION)
        composition.persist(book)
        val sourceRates = JSONArray()
        while (true) {
            currentCoroutineContext().ensureActive()
            check(composition.current()?.optString("id") == preparingBookId) {
                "A different book is now open."
            }
            val desired = composition.work(book.getString("id"))
            check(desired.optBoolean("runnable")) {
                "Preparation is paused by your device’s background or temperature conditions."
            }
            val work = desired.getJSONArray("work")
            val currentSnapshot =
                composition.observe(book.getString("id")).getJSONObject("snapshot")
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
            for (dependency in composition.closure(scriptRef)) if (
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
            val requestedSettings =
                requested.getJSONObject("execution_profile").getJSONObject("settings")
            if (requestedSettings.has("variant_id"))
                settings.put("variant_id", requestedSettings.getString("variant_id"))
            else settings.remove("variant_id")
            val id = utterance.getString("utterance_id")
            status(
                "preparing",
                "Preparing the next passage",
                publishPlaylist().length(),
                utterances.length(),
            )
            val prepared =
                run(
                    "voice",
                    "voice.prepare",
                    JSONObject().put("script", scriptRef).put("utterance_id", id),
                )
            val renderRef =
                prepared.first { it.getString("schema_id") == "whisperbook.render_request" }
            val render = composition.artifact(renderRef)
            val takeRef: JSONObject
            if (neural) {
                val synthesized =
                    run("voice", "voice.synthesize", JSONObject().put("render_request", renderRef))
                takeRef = synthesized.first { it.getString("schema_id") == "whisperbook.take" }
                val take = composition.artifact(takeRef)
                val info =
                    WavInfo.parse(composition.objectFile(take.getJSONObject("audio")).readBytes())
                check(info.sampleRate == settings.getInt("sample_rate") && info.frames > 0) {
                    "Neural speech returned an incompatible WAV."
                }
                sourceRates.put(info.sampleRate)
            } else {
                val wav = File(composition.cacheDir(), "${UUID.randomUUID()}.wav")
                val effectiveVoice =
                    engine!!.voices.firstOrNull { it.name == render.getString("preset_id") }
                        ?: error("The voice assigned to this passage is no longer installed.")
                check(engine.setVoice(effectiveVoice) == TextToSpeech.SUCCESS) {
                    "The assigned offline voice is unavailable."
                }
                withTimeout(90_000) { synthesize(engine, render.getString("engine_text"), wav) }
                val rawBytes = wav.readBytes()
                sourceRates.put(WavInfo.parse(rawBytes).sampleRate)
                val synthesisJob = currentCoroutineContext()[Job]
                val bytes =
                    PlatformAudio.normalizeWav(rawBytes, settings.getInt("sample_rate")) {
                        synthesisJob?.isActive == false
                    }
                val info = WavInfo.parse(bytes)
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
            currentCoroutineContext().ensureActive()
            composition.command(
                book.getString("id"),
                "accept_artifacts",
                JSONObject()
                    .put("artifacts", JSONArray().put(renderRef))
                    .put("input_artifacts", JSONArray(all)),
            )
            val timingRef =
                run(
                        "voice",
                        "voice.timing",
                        JSONObject().put("take", takeRef).put("render_request", renderRef),
                    )
                    .first()
            val currentLogical =
                composition
                    .observe(book.getString("id"))
                    .getJSONObject("snapshot")
                    .getJSONArray("utterances")
            val accepted =
                (0 until currentLogical.length())
                    .map { currentLogical.getJSONObject(it) }
                    .first { it.getString("script_utterance_id") == id }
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
                                    "Actual offline Supertonic 3 neural speech; speech quality not reviewed"
                                else
                                    "Actual offline Android system voice; speech quality not reviewed",
                            ),
                    ),
            )
            val available = publishPlaylist()
            status(
                "preparing",
                "${available.length()} passages ready",
                available.length(),
                utterances.length(),
            )
        }
        book.put("grants", JSONArray(all)).put("source_sample_rates", sourceRates)
        composition.persist(book)
        val ready = publishPlaylist().length()
        status("ready", "Ready to listen", ready, utterances.length())
    }

    override fun onDestroy() {
        scope.cancel()
        tts?.stop()
        tts?.shutdown()
        pending.clear()
        super.onDestroy()
        android.os.Process.killProcess(android.os.Process.myPid())
    }
}

private fun NativeComposition.cacheDir() = File(home, "temporary").apply { mkdirs() }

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
