package com.whisperbook.modular

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class NativeIntegrationTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Before
    fun explicitlySelectBaselineForPlatformRegressionTests() {
        ModelPacks(context).select("voice", false)
        ModelPacks(context).select("cast", false)
    }

    @Test
    fun documentCaptureExtractPrepareRetainsFrenchUtf8() {
        val host = NativeComposition(context)
        val text = "Élodie regarde la mer.\n\n« Où allons-nous ? » 🌊"
        val capture =
            host.invoke(
                "document",
                "document.capture",
                JSONObject()
                    .put("source_name", "French fixture")
                    .put("media_type", "text/plain")
                    .put("language", "fr")
                    .put("content_utf8", text),
            )
        val source = capture.first { it.getString("schema_id") == "whisperbook.source_snapshot" }
        val raw =
            host.invoke(
                "document",
                "document.extract",
                JSONObject().put("source_snapshot", source),
                capture,
            )
        val reading =
            host.invoke(
                "document",
                "document.prepare",
                JSONObject()
                    .put(
                        "raw_book",
                        raw.first { it.getString("schema_id") == "whisperbook.raw_book" },
                    )
                    .put("language", "fr"),
                capture + raw,
            )
        val blocks = host.artifact(reading.first()).getJSONArray("blocks")
        val restored =
            (0 until blocks.length()).joinToString("\n") {
                blocks.getJSONObject(it).getString("text")
            }
        assertTrue(restored.contains("Élodie"))
        assertTrue(restored.contains("🌊"))
        assertTrue(restored.contains("Où"))
    }

    @Test
    fun missingTransitiveGrantIsRejected() {
        val host = NativeComposition(context)
        val capture =
            host.invoke(
                "document",
                "document.capture",
                JSONObject()
                    .put("source_name", "Grant fixture")
                    .put("media_type", "text/plain")
                    .put("language", "en")
                    .put("content_utf8", "One small sentence."),
            )
        val source = capture.first { it.getString("schema_id") == "whisperbook.source_snapshot" }
        val error =
            runCatching {
                    host.invoke(
                        "document",
                        "document.extract",
                        JSONObject().put("source_snapshot", source),
                        listOf(source),
                    )
                }
                .exceptionOrNull()
        assertNotNull("Source content must be explicitly granted", error)
    }

    @Test
    fun playbackCheckpointsRetainPauseTailWithoutCreditingSeekGap() {
        val heard = mutableListOf<Triple<String, Long, Long>>()
        val tracker = PlaybackCheckpointTracker { id, start, end ->
            heard.add(Triple(id, start, end))
        }
        tracker.progress("first", 0, true)
        tracker.progress("first", 1000, true)
        tracker.discontinuity("first", 1250, "first", 5000, true)
        tracker.progress("first", 5500, false)
        tracker.progress("first", 5500, true)
        tracker.discontinuity("first", 6000, "second", 0, true)
        tracker.progress("second", 500, false)
        assertEquals(
            listOf(
                Triple("first", 0L, 1000L),
                Triple("first", 1000L, 1250L),
                Triple("first", 5000L, 5500L),
                Triple("first", 5500L, 6000L),
                Triple("second", 0L, 500L),
            ),
            heard,
        )
    }

    @Test
    fun platformOfflineSpeechProducesActualWav() {
        val initialized = java.util.concurrent.CountDownLatch(1)
        var engine: android.speech.tts.TextToSpeech? = null
        var initializedSuccessfully = false
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().runOnMainSync {
            engine =
                android.speech.tts.TextToSpeech(context) { result ->
                    initializedSuccessfully = result == android.speech.tts.TextToSpeech.SUCCESS
                    initialized.countDown()
                }
        }
        assertTrue(
            "System speech engine initialization timed out",
            initialized.await(30, java.util.concurrent.TimeUnit.SECONDS),
        )
        assertTrue("System speech engine failed to initialize", initializedSuccessfully)
        val tts = engine!!
        try {
            val offline =
                tts.voices
                    .filter { !it.isNetworkConnectionRequired && it.locale.language == "en" }
                    .sortedBy { it.name }
            assertTrue(
                "Install an offline English voice for device speech testing",
                offline.isNotEmpty(),
            )
            val done = java.util.concurrent.CountDownLatch(1)
            var error = false
            tts.setOnUtteranceProgressListener(
                object : android.speech.tts.UtteranceProgressListener() {
                    override fun onStart(id: String?) {}

                    override fun onDone(id: String?) {
                        done.countDown()
                    }

                    @Deprecated("Android compatibility")
                    override fun onError(id: String?) {
                        error = true
                        done.countDown()
                    }
                }
            )
            val file = File(context.cacheDir, "platform-speech-test.wav")
            assertEquals(android.speech.tts.TextToSpeech.SUCCESS, tts.setVoice(offline.first()))
            assertEquals(
                android.speech.tts.TextToSpeech.SUCCESS,
                tts.synthesizeToFile(
                    "The garden is quiet this morning.",
                    android.os.Bundle(),
                    file,
                    "actual-speech-test",
                ),
            )
            assertTrue(
                "Offline synthesis timed out",
                done.await(60, java.util.concurrent.TimeUnit.SECONDS),
            )
            assertFalse(error)
            val bytes = file.readBytes()
            val info = WavInfo.parse(bytes)
            assertTrue(info.frames > 1000)
            assertEquals(1, info.channels)
            assertEquals(16, info.bits)
            println(
                "ACTUAL_OFFLINE_WAV voice=${offline.first().name} bytes=${bytes.size} sample_rate=${info.sampleRate} frames=${info.frames}"
            )
            file.delete()
        } finally {
            tts.shutdown()
        }
    }

    @Test
    fun workerPreparesAllChaptersAndAdoptsActualSpeech() {
        val host = NativeComposition(context)
        val book =
            host.importText(
                "Morning by the sea",
                "Chapter 1\n\nThe window stood open to the garden. Morning light crossed the table.\n\nChapter 2\n\nThe path led down to the sea. The day had only just begun.",
                "en",
            )
        assertEquals(2, book.getJSONArray("chapter_plans").length())
        File(host.home, "preparation.json").delete()
        File(host.home, "playlist.json").delete()
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
            .startActivitySync(
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        ContextCompat.startForegroundService(
            context,
            Intent(context, PreparationService::class.java),
        )
        val deadline = System.currentTimeMillis() + 90_000
        var status = JSONObject()
        while (System.currentTimeMillis() < deadline) {
            status =
                runCatching { JSONObject(File(host.home, "preparation.json").readText()) }
                    .getOrDefault(JSONObject())
            if (status.optString("state") in listOf("ready", "error")) break
            Thread.sleep(250)
        }
        assertEquals(status.optString("message"), "ready", status.optString("state"))
        val snapshot = host.observe(book.getString("id")).getJSONObject("snapshot")
        // Each chapter is its heading, unread, and one passage of its two sentences.
        val utterances = spokenUtterances(snapshot, setOf("Chapter 1", "Chapter 2"))
        assertEquals(2, utterances.size)
        val chapterIds = utterances.map { it.getString("chapter_id") }.toSet()
        assertEquals(2, chapterIds.size)
        for (utterance in utterances) {
            val adopted = utterance.getJSONObject("adopted_take")
            val audio = host.objectFile(adopted.getJSONObject("audio"))
            assertTrue(WavInfo.parse(audio.readBytes()).frames > 1000)
            assertTrue(adopted.has("timing"))
        }
        val entries = JSONArray(File(host.home, "playlist.json").readText())
        assertEquals(utterances.size, entries.length())
        val instrumentation =
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        val token =
            androidx.media3.session.SessionToken(
                context,
                android.content.ComponentName(context, PlaybackService::class.java),
            )
        val future = androidx.media3.session.MediaController.Builder(context, token).buildAsync()
        val player = future.get(15, java.util.concurrent.TimeUnit.SECONDS)
        instrumentation.runOnMainSync {
            val items =
                (0 until entries.length()).map { i ->
                    val entry = entries.getJSONObject(i)
                    androidx.media3.common.MediaItem.Builder()
                        .setMediaId(entry.getString("logical_id"))
                        .setUri(
                            android.net.Uri.fromFile(host.objectFile(entry.getJSONObject("audio")))
                        )
                        .setMediaMetadata(
                            androidx.media3.common.MediaMetadata.Builder()
                                .setTitle(book.getString("name"))
                                .setExtras(
                                    android.os.Bundle().apply {
                                        putInt("sample_rate", entry.getInt("sample_rate"))
                                        putLong("sample_frames", entry.getLong("sample_frames"))
                                        putString("take", entry.getJSONObject("take").toString())
                                    }
                                )
                                .build()
                        )
                        .build()
                }
            player.setMediaItems(items)
            player.prepare()
            player.play()
        }
        val playbackDeadline = System.currentTimeMillis() + 60_000
        var heard = 0
        while (System.currentTimeMillis() < playbackDeadline) {
            val state =
                host
                    .observe(book.getString("id"))
                    .getJSONObject("snapshot")
                    .getJSONArray("utterances")
            heard =
                (0 until state.length()).count {
                    state.getJSONObject(it).optBoolean("heard_complete")
                }
            if (heard == entries.length()) break
            Thread.sleep(250)
        }
        instrumentation.runOnMainSync {
            player.pause()
            player.release()
        }
        assertEquals(
            "Actual Media3 playback must checkpoint complete exact takes",
            entries.length(),
            heard,
        )
    }

    /**
     * The snapshot's utterances that are read aloud, after checking that the only ones left unread
     * are [headings]: the Conductor does not voice a heading block (its unspoken roles), so a
     * chapter heading has readiness `skipped` and no adopted take. Every other utterance is a
     * passage (Conductor 1.5.0, `conductor.passages.v1`).
     */
    private fun spokenUtterances(snapshot: JSONObject, headings: Set<String>): List<JSONObject> {
        val readiness = snapshot.getJSONArray("readiness")
        val status =
            (0 until readiness.length())
                .map { readiness.getJSONObject(it) }
                .associate { it.getString("logical_utterance_id") to it.getString("status") }
        val utterances = snapshot.getJSONArray("utterances")
        val all = (0 until utterances.length()).map { utterances.getJSONObject(it) }
        val unread = all.filter { status[it.getString("logical_utterance_id")] == "skipped" }
        assertEquals(
            "Only the chapter headings are left unread",
            headings,
            unread.map { it.getString("text").trim() }.toSet(),
        )
        assertEquals(headings.size, unread.size)
        unread.forEach { assertTrue(it.isNull("adopted_take")) }
        return all.filter { it !in unread }
    }

    private fun waitForPreparation(
        host: NativeComposition,
        predicate: (JSONObject) -> Boolean,
    ): JSONObject {
        val deadline = System.currentTimeMillis() + 90_000
        var status = JSONObject()
        while (System.currentTimeMillis() < deadline) {
            status =
                runCatching { JSONObject(File(host.home, "preparation.json").readText()) }
                    .getOrDefault(JSONObject())
            if (status.optString("state") == "error") fail(status.optString("message"))
            if (predicate(status)) return status
            Thread.sleep(100)
        }
        error("Preparation did not reach expected state: $status")
    }

    @Test
    fun deferredCurrentTakeWaitsAndResumesAfterListeningBoundary() {
        val host = NativeComposition(context)
        val book =
            host.importText(
                "Deferred passage regression",
                // Two paragraphs, so two passages: one sentence each.
                "The garden is quiet.\n\nMorning light crosses the table.",
                "en",
            )
        File(host.home, "preparation.json").delete()
        File(host.home, "playlist.json").delete()
        ContextCompat.startForegroundService(
            context,
            Intent(context, PreparationService::class.java),
        )
        waitForPreparation(host) { it.optString("state") == "ready" }
        val before =
            host.observe(book.getString("id")).getJSONObject("snapshot").getJSONArray("utterances")
        assertEquals(2, before.length())
        val first = before.getJSONObject(0)
        val second = before.getJSONObject(1)
        val original = first.getJSONObject("adopted_take").getJSONObject("take").getString("sha256")
        host.command(
            book.getString("id"),
            "set_listening_position",
            JSONObject()
                .put("logical_utterance_id", first.getString("logical_utterance_id"))
                .put("sample_frame", 0),
        )
        host.command(book.getString("id"), "set_playback", JSONObject().put("intent", "playing"))
        val correction =
            JSONObject()
                .put("correction_id", java.util.UUID.randomUUID().toString())
                .put("logical_target_id", first.getString("logical_utterance_id"))
                .put("kind", "regenerate")
                .put("value", java.util.UUID.randomUUID().toString())
                .put("made_at", java.time.Instant.now().toString())
                .put(
                    "anchor",
                    JSONObject()
                        .put("source_snapshot", book.getJSONObject("source"))
                        .put("range", first.getJSONObject("range"))
                        .put("quote", first.getString("text"))
                        .put("prefix", "")
                        .put("suffix", ""),
                )
        host.command(book.getString("id"), "correct", JSONObject().put("correction", correction))
        File(host.home, "preparation.json").delete()
        ContextCompat.startForegroundService(
            context,
            Intent(context, PreparationService::class.java),
        )
        val waiting =
            waitForPreparation(host) {
                it.optString("message").startsWith("Waiting for the current passage")
            }
        assertEquals("preparing", waiting.getString("state"))
        host.command(
            book.getString("id"),
            "set_listening_position",
            JSONObject()
                .put("logical_utterance_id", second.getString("logical_utterance_id"))
                .put("sample_frame", 0),
        )
        host.command(book.getString("id"), "set_playback", JSONObject().put("intent", "paused"))
        waitForPreparation(host) { it.optString("state") == "ready" }
        val after = host.observe(book.getString("id")).getJSONObject("snapshot")
        assertEquals(
            2,
            (0 until after.getJSONArray("readiness").length()).count {
                after.getJSONArray("readiness").getJSONObject(it).getString("status") == "ready"
            },
        )
        val replaced =
            (0 until after.getJSONArray("utterances").length())
                .map { after.getJSONArray("utterances").getJSONObject(it) }
                .first {
                    it.getString("logical_utterance_id") == first.getString("logical_utterance_id")
                }
        assertNotEquals(
            original,
            replaced.getJSONObject("adopted_take").getJSONObject("take").getString("sha256"),
        )
    }

    @Test
    fun pinnedPcmNormalizationPreservesFramesAndSuppressesDownsampleAliasing() {
        fun tone(rate: Int, hertz: Double) =
            ShortArray(rate / 4) {
                (12000.0 * kotlin.math.sin(2 * Math.PI * hertz * it / rate)).toInt().toShort()
            }
        fun pcm(bytes: ByteArray): ShortArray {
            val b = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            return ShortArray((bytes.size - 44) / 2) { b.getShort(44 + it * 2) }
        }
        fun rms(samples: ShortArray) =
            kotlin.math.sqrt(samples.drop(128).dropLast(128).map { it.toDouble() * it }.average())
        val low = tone(22050, 1000.0)
        val up = PlatformAudio.normalizeWav(PlatformAudio.wav(low, 22050), 24000)
        assertEquals(24000, WavInfo.parse(up).sampleRate)
        assertTrue(
            kotlin.math.abs(WavInfo.parse(up).frames / 24000.0 - low.size / 22050.0) <=
                0.5 / 24000.0
        )
        assertTrue(
            "Speech-band energy should survive rate normalization",
            kotlin.math.abs(rms(pcm(up)) / rms(low) - 1) < 0.03,
        )
        val high = tone(48000, 18000.0)
        val down = PlatformAudio.normalizeWav(PlatformAudio.wav(high, 48000), 24000)
        assertEquals(6000L, WavInfo.parse(down).frames)
        assertTrue(
            "A tone above destination Nyquist must be filtered before decimation",
            rms(pcm(down)) / rms(high) < 0.01,
        )
        val same = tone(24000, 1000.0)
        assertArrayEquals(
            same,
            pcm(PlatformAudio.normalizeWav(PlatformAudio.wav(same, 24000), 24000)),
        )
    }

    @Test
    fun frenchSampleRetainsEveryAdoptedTake() {
        val host = NativeComposition(context)
        val book = host.importText("French sample rate regression", MainActivity.SAMPLE_FR, "fr")
        File(host.home, "preparation.json").delete()
        File(host.home, "playlist.json").delete()
        ContextCompat.startForegroundService(
            context,
            Intent(context, PreparationService::class.java),
        )
        val deadline = System.currentTimeMillis() + 90_000
        var status = JSONObject()
        while (System.currentTimeMillis() < deadline) {
            status =
                runCatching { JSONObject(File(host.home, "preparation.json").readText()) }
                    .getOrDefault(JSONObject())
            if (status.optString("state") in listOf("ready", "error")) break
            Thread.sleep(250)
        }
        assertEquals(status.optString("message"), "ready", status.optString("state"))
        val observation = host.observe(book.getString("id"))
        val snapshot = observation.getJSONObject("snapshot")
        val utterances = spokenUtterances(snapshot, setOf("Chapitre 1", "Chapitre 2"))
        val ready = snapshot.getJSONArray("readiness")
        assertTrue(
            "The real French sample must contain multiple passages",
            utterances.size >= 5,
        )
        assertEquals(
            "Earlier adopted audio must survive later system-voice sample rates",
            utterances.size,
            (0 until ready.length()).count {
                ready.getJSONObject(it).getString("status") == "ready"
            },
        )
        assertEquals(utterances.size, status.getInt("ready"))
        val pinned =
            snapshot.getJSONObject("profile").getJSONObject("settings").getInt("sample_rate")
        for (utterance in utterances) {
            val adopted = utterance.getJSONObject("adopted_take")
            assertEquals(pinned, adopted.getInt("sample_rate"))
            val info = WavInfo.parse(host.objectFile(adopted.getJSONObject("audio")).readBytes())
            assertEquals(pinned, info.sampleRate)
            assertEquals(adopted.getLong("sample_frames"), info.frames)
        }
        val events = observation.getJSONArray("events")
        assertEquals(
            "Output rate is pinned once, never changed by a later WAV",
            1,
            (0 until events.length()).count {
                events.getJSONObject(it).getString("type") == "set_profile"
            },
        )
        exportObservation(host)
    }

    @Test
    fun backgroundPreparationExportsSchemaConformantArtifacts() {
        val host = NativeComposition(context)
        val book =
            host.importText(
                "A quiet morning — conformance",
                "Chapter 1\n\nThe garden was quiet. Morning light crossed the table.\n\nChapter 2\n\nThe path led to the sea. The day had just begun.",
                "en",
            )
        File(host.home, "preparation.json").delete()
        File(host.home, "playlist.json").delete()
        ContextCompat.startForegroundService(
            context,
            Intent(context, PreparationService::class.java),
        )
        val deadline = System.currentTimeMillis() + 90_000
        var status = JSONObject()
        while (System.currentTimeMillis() < deadline) {
            status =
                runCatching { JSONObject(File(host.home, "preparation.json").readText()) }
                    .getOrDefault(JSONObject())
            if (status.optString("state") in listOf("ready", "error")) break
            Thread.sleep(250)
        }
        assertEquals(status.optString("message"), "ready", status.optString("state"))
        val snapshot = host.observe(book.getString("id")).getJSONObject("snapshot")
        assertEquals(4, snapshot.getJSONArray("utterances").length())
        // Two headings, unread, and one passage per chapter.
        val utterances = spokenUtterances(snapshot, setOf("Chapter 1", "Chapter 2"))
        assertEquals(2, utterances.size)
        for (utterance in utterances) {
            val adopted = utterance.getJSONObject("adopted_take")
            assertEquals(
                "whisperbook.audio_bytes",
                adopted.getJSONObject("audio").getString("schema_id"),
            )
            assertTrue(
                WavInfo.parse(host.objectFile(adopted.getJSONObject("audio")).readBytes()).frames >
                    1000
            )
        }
        exportObservation(host)
    }

    private fun exportObservation(host: NativeComposition) {
        val current = host.current() ?: error("No authored verification book is available")
        val observation = host.observe(current.getString("id"))
        assertEquals(1, observation.getInt("schema_version"))
        val folder = File(context.filesDir, "verification")
        folder.deleteRecursively()
        folder.mkdirs()
        val references = linkedMapOf<String, JSONObject>()
        fun scan(value: Any?) {
            when (value) {
                is JSONObject ->
                    if (
                        value.has("schema_id") &&
                            value.has("schema_version") &&
                            value.has("sha256") &&
                            value.has("byte_length") &&
                            value.has("media_type")
                    ) {
                        for (ref in host.closure(value)) references[ref.getString("sha256")] = ref
                    } else value.keys().forEach { scan(value.get(it)) }
                is JSONArray -> for (i in 0 until value.length()) scan(value.get(i))
            }
        }
        scan(observation)
        for (ref in references.values) NativeComposition.atomic(
            File(folder, "objects/${ref.getString("sha256")}"),
            host.objectFile(ref).readBytes(),
        )
        NativeComposition.atomic(
            File(folder, "artifact-manifest.json"),
            JSONArray(references.values.toList()).toString().toByteArray(),
        )
        NativeComposition.atomic(
            File(folder, "conductor-observation.json"),
            observation.toString().toByteArray(),
        )
    }

    @Test
    fun exportCurrentObservationForContractVerification() {
        exportObservation(NativeComposition(context))
    }

    @Test
    fun conductorPersistsAcceptedReadingAcrossBridgeReload() {
        val host = NativeComposition(context)
        val book =
            host.importText(
                "Integration sample",
                "Morning light crossed the table.\n\nThe garden was quiet.",
                "en",
            )
        val snapshot = host.observe(book.getString("id")).getJSONObject("snapshot")
        assertTrue(snapshot.getLong("revision") >= 2)
        val restored =
            NativeComposition(context).observe(book.getString("id")).getJSONObject("snapshot")
        assertEquals(snapshot.getString("book_id"), restored.getString("book_id"))
        assertEquals(
            book.getJSONObject("reading_ref").getString("sha256"),
            restored.getJSONObject("reading_book").getString("sha256"),
        )
    }
}
