package com.whisperbook.modular

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Release checks cross the same host/Conductor seams as the reader. No network or fake audio. */
@RunWith(AndroidJUnit4::class)
class ReleaseFlowTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val instrumentation
        get() = InstrumentationRegistry.getInstrumentation()

    private fun objects(array: JSONArray?) = ReaderLibrary.objects(array)

    private fun foreground() {
        instrumentation.runOnMainSync {
            context.startActivity(
                Intent(context, MainActivity::class.java)
                    .addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP
                    )
            )
        }
        val deadline = System.currentTimeMillis() + 15_000
        var resumed = false
        while (System.currentTimeMillis() < deadline && !resumed) {
            instrumentation.runOnMainSync {
                resumed =
                    androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                        .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED)
                        .any { it is MainActivity }
            }
            if (!resumed) Thread.sleep(100)
        }
        assertTrue("Reader must resume without launching a second activity", resumed)
        assertNull(
            "Release run must remain offline",
            context.getSystemService(android.net.ConnectivityManager::class.java).activeNetwork,
        )
    }

    private fun prepare(host: NativeComposition, background: Boolean = false): JSONObject {
        val state = File(host.home, "preparation.json")
        state.delete()
        ContextCompat.startForegroundService(
            context,
            Intent(context, PreparationService::class.java),
        )
        if (background)
            instrumentation.uiAutomation.performGlobalAction(
                android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME
            )
        val deadline = System.currentTimeMillis() + 180_000
        var status = JSONObject()
        while (System.currentTimeMillis() < deadline) {
            status = runCatching { JSONObject(state.readText()) }.getOrDefault(JSONObject())
            if (status.optString("state") in listOf("ready", "error")) break
            Thread.sleep(150)
        }
        assertEquals(status.toString(), "ready", status.optString("state"))
        if (background) foreground()
        val id = host.current()!!.getString("id")
        return host.observe(id).getJSONObject("snapshot")
    }

    private fun correction(
        host: NativeComposition,
        book: JSONObject,
        snapshot: JSONObject,
        passage: JSONObject,
        kind: String,
        value: Any,
    ): String {
        val id = UUID.randomUUID().toString()
        host.command(
            book.getString("id"),
            "correct",
            JSONObject()
                .put(
                    "correction",
                    JSONObject()
                        .put("correction_id", id)
                        .put("logical_target_id", passage.getString("logical_utterance_id"))
                        .put("kind", kind)
                        .put("value", value)
                        .put("made_at", java.time.Instant.now().toString())
                        .put("anchor", ReaderLibrary.anchor(host, book, snapshot, passage)),
                ),
        )
        return id
    }

    @Test
    fun upgradeRetainsLegacyProfileAndRecordings() {
        foreground()
        val host = NativeComposition(context)
        val book =
            host
                .books()
                .firstOrNull {
                    host
                        .observe(it.getString("id"))
                        .getJSONObject("snapshot")
                        .getJSONObject("profile")
                        .optString("adapter_version") == "0.1.0"
                }
                ?.let { host.openBook(it.getString("id")) }
                ?: error("Run the installed 0.1.1 neural baseline before this upgrade gate")
        val before = host.observe(book.getString("id")).getJSONObject("snapshot")
        assertEquals("0.1.0", before.getJSONObject("profile").getString("adapter_version"))
        val original = NativeComposition.canonical(before.getJSONObject("profile"))
        val takes =
            objects(before.getJSONArray("utterances"))
                .filter { it.optBoolean("included", true) }
                .associate {
                    it.getString("logical_utterance_id") to
                        it.getJSONObject("adopted_take").getJSONObject("take").getString("sha256")
                }
        val packs = ModelPacks(context)
        val selection = File(host.home, "models/selection.json")
        val saved = selection.readBytes()
        try {
            packs.select("voice", false)
            packs.select("cast", false)
            val after = prepare(host)
            assertEquals(
                "Global defaults must not rewrite a started book",
                original,
                NativeComposition.canonical(after.getJSONObject("profile")),
            )
            for (u in objects(after.getJSONArray("utterances"))) {
                takes[u.getString("logical_utterance_id")]?.let {
                    assertEquals(
                        it,
                        u.getJSONObject("adopted_take").getJSONObject("take").getString("sha256"),
                    )
                }
            }
            val passages =
                objects(after.getJSONArray("utterances")).filter { it.optBoolean("included", true) }
            val position = passages.last()
            host.command(
                book.getString("id"),
                "set_listening_position",
                JSONObject()
                    .put("logical_utterance_id", position.getString("logical_utterance_id"))
                    .put("sample_frame", 1000),
            )
            val target = passages.first()
            val regen =
                correction(host, book, after, target, "regenerate", "legacy-upgrade-regeneration")
            val regenerated = prepare(host)
            assertEquals(
                original,
                NativeComposition.canonical(regenerated.getJSONObject("profile")),
            )
            assertEquals(
                position.getString("logical_utterance_id"),
                regenerated.getJSONObject("playback").getString("logical_utterance_id"),
            )
            assertEquals(1000, regenerated.getJSONObject("playback").getInt("sample_frame"))
            assertTrue(
                objects(regenerated.getJSONArray("corrections")).any {
                    it.getJSONObject("correction").getString("correction_id") == regen &&
                        it.getBoolean("active")
                }
            )
            val newTarget =
                objects(regenerated.getJSONArray("utterances")).single {
                    it.getString("logical_utterance_id") == target.getString("logical_utterance_id")
                }
            val render =
                host.artifact(
                    host
                        .artifact(newTarget.getJSONObject("adopted_take").getJSONObject("take"))
                        .getJSONObject("render_request")
                )
            assertEquals("supertonic3", render.getString("engine_id"))
            println(
                "LEGACY_UPGRADE profile_preserved=true takes_preserved=${takes.size} one_regenerated=true correction_and_playhead_preserved=true"
            )
        } finally {
            NativeComposition.atomic(selection, saved)
        }
    }

    @Test
    fun binaryBooksCorrectionsContentsAndLibrarySurviveReopen() = runBlocking {
        foreground()
        val packs = ModelPacks(context)
        packs.select("voice", true)
        packs.select("cast", false)
        val host = NativeComposition(context)
        val imported = mutableListOf<JSONObject>()
        for (language in listOf("en", "fr")) {
            for (extension in listOf("epub", "pdf")) {
                context.stopService(Intent(context, PlaybackService::class.java))
                val data =
                    instrumentation.context.assets.open("books/authored-$language.$extension").use {
                        it.readBytes()
                    }
                val book =
                    host.importOnWorker(
                        "Release $language $extension",
                        data,
                        if (extension == "pdf") "application/pdf" else "application/epub+zip",
                        language,
                    )
                imported += book
                assertEquals(2, book.getJSONArray("chapter_plans").length())
                var snapshot = prepare(host, background = language == "en" && extension == "epub")
                val included =
                    objects(snapshot.getJSONArray("utterances")).filter {
                        it.optBoolean("included", true)
                    }
                assertTrue("Binary source must produce playable text", included.isNotEmpty())
                for (u in included) assertEquals(
                    44100,
                    u.getJSONObject("adopted_take").getInt("sample_rate"),
                )
                assertEquals(
                    included.size,
                    ReaderLibrary.playlist(book.getString("id"), snapshot).length(),
                )
                val target =
                    if (extension == "pdf")
                        included.single {
                            it.getString("text")
                                .contains(if (language == "en") "information" else "transformation")
                        }
                    else included.first()
                val oldText = target.getString("text")
                val unchanged =
                    included
                        .filter { it !== target }
                        .associate {
                            it.getString("logical_utterance_id") to
                                it.getJSONObject("adopted_take")
                                    .getJSONObject("take")
                                    .getString("sha256")
                        }
                val replacement =
                    if (language == "en") "A corrected sentence." else "Une phrase corrigée."
                val id = correction(host, book, snapshot, target, "text", replacement)
                snapshot = host.observe(book.getString("id")).getJSONObject("snapshot")
                val updated =
                    objects(snapshot.getJSONArray("utterances")).single {
                        it.getString("logical_utterance_id") ==
                            target.getString("logical_utterance_id")
                    }
                assertEquals(replacement, updated.getString("text"))
                assertFalse(updated.optJSONObject("adopted_take") != null)
                for (u in objects(snapshot.getJSONArray("utterances"))) unchanged[
                        u.getString("logical_utterance_id")]
                    ?.let {
                        assertEquals(
                            "Unrelated audio must survive",
                            it,
                            u.getJSONObject("adopted_take")
                                .getJSONObject("take")
                                .getString("sha256"),
                        )
                    }
                prepare(host)
                host.command(
                    book.getString("id"),
                    "undo_correction",
                    JSONObject().put("correction_id", id),
                )
                snapshot = prepare(host)
                assertEquals(
                    oldText,
                    objects(snapshot.getJSONArray("utterances"))
                        .single {
                            it.getString("logical_utterance_id") ==
                                target.getString("logical_utterance_id")
                        }
                        .getString("text"),
                )
                val chapters =
                    objects(book.getJSONArray("chapter_plans")).map { it.getString("chapter_id") }
                host.command(
                    book.getString("id"),
                    "set_chapter_selection",
                    JSONObject().put("chapter_ids", JSONArray(listOf(chapters.last()))),
                )
                snapshot = host.observe(book.getString("id")).getJSONObject("snapshot")
                assertTrue(
                    objects(snapshot.getJSONArray("utterances"))
                        .filter { it.optBoolean("included") }
                        .all { it.getString("chapter_id") == chapters.last() }
                )
                host.command(
                    book.getString("id"),
                    "set_chapter_selection",
                    JSONObject().put("chapter_ids", JSONArray()),
                )
                assertEquals(
                    0,
                    ReaderLibrary.playlist(
                            book.getString("id"),
                            host.observe(book.getString("id")).getJSONObject("snapshot"),
                        )
                        .length(),
                )
                host.command(
                    book.getString("id"),
                    "set_chapter_selection",
                    JSONObject().put("chapter_ids", JSONArray(chapters)),
                )
                snapshot = prepare(host)
                val omitted =
                    objects(snapshot.getJSONArray("utterances")).firstOrNull {
                        !it.optBoolean("included", true) &&
                            objects(book.getJSONObject("reading").getJSONArray("blocks")).any {
                                block ->
                                block.getString("block_id") == it.getString("block_id") &&
                                    block.getString("role") in setOf("furniture", "note")
                            }
                    }
                assertNotNull("Cleanup must retain addressable skipped text", omitted)
                val readBack = correction(host, book, snapshot, omitted!!, "inclusion", "true")
                snapshot = prepare(host)
                val restored =
                    objects(snapshot.getJSONArray("utterances")).single {
                        it.getString("logical_utterance_id") ==
                            omitted.getString("logical_utterance_id")
                    }
                assertTrue(restored.getBoolean("included"))
                assertNotNull(restored.optJSONObject("adopted_take"))
                host.command(
                    book.getString("id"),
                    "undo_correction",
                    JSONObject().put("correction_id", readBack),
                )
                snapshot = host.observe(book.getString("id")).getJSONObject("snapshot")
                assertFalse(
                    objects(snapshot.getJSONArray("utterances"))
                        .single {
                            it.getString("logical_utterance_id") ==
                                omitted.getString("logical_utterance_id")
                        }
                        .getBoolean("included")
                )
                host.openBook(book.getString("id"))
                assertEquals(
                    book.getString("id"),
                    NativeComposition(context).current()!!.getString("id"),
                )
                println(
                    "BINARY_RELEASE language=$language format=$extension chapters=2 source_correction=true undo=true read_back=true"
                )
            }
        }
        val ids = imported.map { it.getString("id") }.toSet()
        assertTrue(host.books().map { it.getString("id") }.containsAll(ids))
        host.openBook(imported.first().getString("id"))
        host.archiveBook(imported.last().getString("id"))
        assertFalse(host.books().any { it.getString("id") == imported.last().getString("id") })
        assertTrue(
            "Archive retains accepted artifacts",
            host
                .observe(imported.last().getString("id"))
                .getJSONObject("snapshot")
                .getLong("revision") > 0,
        )
        assertTrue(host.storageBytes() > 0)
    }

    @Test
    fun initialQueueStopsAtAudioGapAndUsesSavedPassage() {
        val host = NativeComposition(context)
        val book = host.current()!!
        val snapshot = host.observe(book.getString("id")).getJSONObject("snapshot")
        val usable =
            objects(snapshot.getJSONArray("utterances")).filter {
                it.optBoolean("included", true) && it.optJSONObject("adopted_take") != null
            }
        assertTrue(usable.size >= 2)
        val copy =
            JSONObject(snapshot.toString())
                .put("utterances", JSONArray(usable.map { JSONObject(it.toString()) }))
        copy
            .getJSONObject("playback")
            .put("logical_utterance_id", usable.first().getString("logical_utterance_id"))
        copy.getJSONArray("utterances").getJSONObject(1).put("adopted_take", JSONObject.NULL)
        assertEquals(
            "First Play must not jump missing audio",
            1,
            ReaderLibrary.playlist(book.getString("id"), copy).length(),
        )
        copy.getJSONArray("utterances").getJSONObject(0).put("adopted_take", JSONObject.NULL)
        assertEquals(0, ReaderLibrary.playlist(book.getString("id"), copy).length())
        val last = usable.last().getString("logical_utterance_id")
        snapshot
            .getJSONObject("playback")
            .put("logical_utterance_id", last)
            .put("sample_frame", 4410)
        assertEquals(
            last,
            ReaderLibrary.playlist(book.getString("id"), snapshot)
                .getJSONObject(0)
                .getString("logical_id"),
        )
    }

    @Test
    fun chapterPrioritySurvivesAnOlderWorkerMetadataWrite() = runBlocking {
        foreground()
        val packs = ModelPacks(context)
        packs.select("voice", true)
        packs.select("cast", false)
        val host = NativeComposition(context)
        val book =
            host.importOnWorker(
                "Concurrent chapter priority",
                "Chapter 1\n\nThe garden was quiet.\n\nChapter 2\n\nThe sea was calm.\n\nChapter 3\n\nThe light returned."
                    .toByteArray(),
                "text/plain",
                "en",
            )
        val staleWorkerBook = JSONObject(host.current()!!.toString())
        val chapters = objects(book.getJSONObject("reading").getJSONArray("chapters"))
        val requested = chapters.last().getString("chapter_id")
        host.prioritizeChapter(book.getString("id"), requested)
        assertEquals(requested, host.current()!!.getString("requested_chapter_id"))
        host.persist(staleWorkerBook, activate = false)
        assertEquals(
            "A worker finishing older work must preserve the listener's newer Start here request",
            requested,
            host.current()!!.optString("requested_chapter_id"),
        )
        assertEquals(
            requested,
            NativeComposition(context)
                .books()
                .single { it.getString("id") == book.getString("id") }
                .getString("requested_chapter_id"),
        )
    }

    @Test
    fun isolatedImportDeathIsVisibleAndRetryPreservesPreviousBook() = runBlocking {
        foreground()
        val host = NativeComposition(context)
        val previous = host.current() ?: error("Prepare the release fixtures first")
        val before = host.observe(previous.getString("id")).getJSONObject("snapshot")
        val packs = ModelPacks(context)
        packs.select("cast", true)
        val interruptedName = "Interrupted import ${UUID.randomUUID()}"
        val pending =
            async(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    host.importOnWorker(
                        interruptedName,
                        "Alice waited. Bob listened.\n\n\"Hello,\" Alice said to Bob."
                            .toByteArray(),
                        "text/plain",
                        "en",
                    )
                }
            }
        val manager = context.getSystemService(android.app.ActivityManager::class.java)
        val pid =
            withTimeout(15_000) {
                var found: Int? = null
                while (found == null) {
                    found =
                        manager.runningAppProcesses
                            .orEmpty()
                            .firstOrNull { it.processName == "${context.packageName}:import" }
                            ?.pid
                    if (found == null) delay(20)
                }
                found
            }
        withTimeout(15_000) {
            while (true) {
                val active =
                    runCatching {
                            JSONObject(File(host.home, "active-import.json").readText())
                                .getString("id")
                        }
                        .getOrNull()
                val name =
                    active?.let {
                        runCatching {
                                JSONObject(File(host.home, "imports/$it/request.json").readText())
                                    .optString("name")
                            }
                            .getOrNull()
                    }
                if (name == interruptedName) break
                delay(20)
            }
        }
        android.os.Process.killProcess(pid)
        val result = withTimeout(20_000) { pending.await() }
        assertTrue("Killed inference must not produce success", result.isFailure)
        assertTrue(
            result.exceptionOrNull().toString(),
            result.exceptionOrNull().toString().contains("interrupted", ignoreCase = true),
        )
        assertEquals(previous.getString("id"), host.current()!!.getString("id"))
        val after = host.observe(previous.getString("id")).getJSONObject("snapshot")
        assertEquals(
            NativeComposition.canonical(before.getJSONArray("utterances")),
            NativeComposition.canonical(after.getJSONArray("utterances")),
        )
        packs.select("cast", false)
        val retried =
            host.importOnWorker(
                "Retried locally",
                "The morning was calm.".toByteArray(),
                "text/plain",
                "en",
            )
        assertTrue(prepare(host).getJSONArray("utterances").length() > 0)
        assertNotEquals(previous.getString("id"), retried.getString("id"))
        host.openBook(previous.getString("id"))
        println(
            "WORKER_RECOVERY killed_import=true previous_book_and_takes_preserved=true explicit_retry=true"
        )
    }

    @Test
    fun signalScreeningDetectsSilenceClippingAndImplausibleDuration() {
        fun wav(frames: Int, sample: (Int) -> Short): ByteArray {
            val data =
                java.nio.ByteBuffer.allocate(44 + frames * 2)
                    .order(java.nio.ByteOrder.LITTLE_ENDIAN)
            data
                .put("RIFF".toByteArray())
                .putInt(36 + frames * 2)
                .put("WAVEfmt ".toByteArray())
                .putInt(16)
                .putShort(1)
                .putShort(1)
                .putInt(16000)
                .putInt(32000)
                .putShort(2)
                .putShort(16)
                .put("data".toByteArray())
                .putInt(frames * 2)
            repeat(frames) { data.putShort(sample(it)) }
            return data.array()
        }
        val silent = AudioScreening.inspect(wav(16000) { 0 }, "A short sentence.", 1.0)
        assertTrue(silent.flags.contains("mostly_silent_audio"))
        val clipped =
            AudioScreening.inspect(
                wav(16000) { if (it % 2 == 0) 32767 else -32768 },
                "A short sentence.",
                1.0,
            )
        assertTrue(clipped.flags.contains("near_full_scale_audio"))
        val tooShort =
            AudioScreening.inspect(
                wav(160) { 1000 },
                "This sentence contains enough letters to require meaningful speech duration.",
                1.0,
            )
        assertTrue(tooShort.flags.contains("short_audio"))
        assertTrue(tooShort.flags.contains("implausible_duration"))
        val normal =
            AudioScreening.inspect(
                wav(32000) { (4000 * kotlin.math.sin(it * 0.12)).toInt().toShort() },
                "A synthetic signal checks the bounds.",
                1.0,
            )
        assertTrue(normal.flags.toString(), normal.flags.isEmpty())
        assertEquals(2.0, normal.durationSeconds, 0.00001)
    }

    @Test
    fun abbreviationsAndDecimalNumbersHaveAdoptedSentenceTiming() = runBlocking {
        foreground()
        val packs = ModelPacks(context)
        packs.select("voice", true)
        packs.select("cast", false)
        val host = NativeComposition(context)
        for ((language, text) in
            listOf(
                "en" to "Mr. Bond arrived. The value is 3.14.",
                "fr" to "Mme. Martin arrive. La valeur est 3,14.",
            )) {
            val book =
                host.importOnWorker(
                    "Sentence boundaries $language",
                    text.toByteArray(),
                    "text/plain",
                    language,
                )
            val snapshot = prepare(host)
            val included =
                objects(snapshot.getJSONArray("utterances")).filter {
                    it.optBoolean("included", true)
                }
            assertEquals(
                "Abbreviations and decimal marks must not fragment a sentence",
                2,
                included.size,
            )
            assertTrue(included.all { it.getJSONObject("adopted_take").has("timing") })
            println(
                "SENTENCE_TIMING language=$language abbreviations=true decimals=true adopted=${included.size} book=${book.getString("id")}"
            )
        }
    }

    @Test
    fun unusedCharacterProposalCanCorrectUnknownSpeech() = runBlocking {
        foreground()
        val packs = ModelPacks(context)
        packs.select("voice", true)
        packs.select("cast", false)
        val host = NativeComposition(context)
        val book =
            host.importOnWorker(
                "Manual speaker review",
                "Alice entered the room.\n\n\"Hello,\" she whispered.".toByteArray(),
                "text/plain",
                "en",
            )
        val before = prepare(host)
        val target =
            objects(before.getJSONArray("utterances")).firstOrNull {
                it.optString("logical_character_id") == "unknown"
            } ?: error("The fixture must exercise genuinely unattributed speech")
        val candidates = host.artifact(book.getJSONObject("candidates")).getJSONArray("candidates")
        val alice =
            objects(candidates).single { candidate ->
                val labels = candidate.getJSONArray("labels")
                (0 until labels.length()).any { labels.getString(it) == "Alice" }
            }
        val accepted =
            host.acceptCharacterProposal(book.getString("id"), alice.getString("candidate_id"))
        val base = host.observe(book.getString("id")).getJSONObject("snapshot")
        correction(host, book, base, target, "speaker", accepted)
        val after = prepare(host)
        val corrected =
            objects(after.getJSONArray("utterances")).single {
                it.getString("logical_utterance_id") == target.getString("logical_utterance_id")
            }
        assertEquals(accepted, corrected.getString("logical_character_id"))
        assertNotNull(corrected.optJSONObject("adopted_take"))
        assertTrue(
            after
                .getJSONObject("characters")
                .getJSONObject(accepted)
                .getJSONArray("anchors")
                .length() > 0
        )
        val narrator =
            objects(after.getJSONArray("utterances")).first {
                it.getString("logical_character_id") == "narrator"
            }
        assertNotEquals(
            "Manual acceptance must retain the suggested distinct character voice",
            narrator.getString("voice_id"),
            corrected.getString("voice_id"),
        )
        host.openBook(book.getString("id"))
        val reloaded =
            NativeComposition(context).observe(book.getString("id")).getJSONObject("snapshot")
        assertEquals(
            corrected.getString("voice_id"),
            objects(reloaded.getJSONArray("utterances"))
                .single {
                    it.getString("logical_utterance_id") == target.getString("logical_utterance_id")
                }
                .getString("voice_id"),
        )
        println(
            "MANUAL_SPEAKER unknown_to_alice=true source_anchored=true distinct_voice=true persisted=true"
        )
    }

    @Test
    fun httpsPageSnapshotCanBePreparedAfterDisconnection() = runBlocking {
        instrumentation.runOnMainSync {
            context.startActivity(
                Intent(context, MainActivity::class.java)
                    .addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                    )
            )
        }
        val captured = UrlCapture.fetch("https://example.com/")
        assertTrue(captured.bytes.isNotEmpty())
        instrumentation.uiAutomation.executeShellCommand("svc wifi disable").use { descriptor ->
            android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes() }
        }
        val connection = context.getSystemService(android.net.ConnectivityManager::class.java)
        val deadline = System.currentTimeMillis() + 15_000
        while (connection.activeNetwork != null && System.currentTimeMillis() < deadline) delay(100)
        foreground()
        val packs = ModelPacks(context)
        packs.select("voice", true)
        packs.select("cast", false)
        val host = NativeComposition(context)
        val book = host.importOnWorker(captured.name, captured.bytes, captured.mediaType, "en")
        val snapshot = prepare(host)
        assertTrue(
            objects(snapshot.getJSONArray("utterances")).any {
                it.optBoolean("included", true) && it.optJSONObject("adopted_take") != null
            }
        )
        assertNull(
            "Cached source must require no network for analysis or synthesis",
            connection.activeNetwork,
        )
        println(
            "URL_OFFLINE source=https://example.com/ snapshot_sha256=${book.getJSONObject("source").getString("sha256")} prepared=true"
        )
    }

    @Test
    fun coldReaderPlayResumesSavedPassageAndFrame() = runBlocking {
        foreground()
        val host = NativeComposition(context)
        val packs = ModelPacks(context)
        packs.select("voice", true)
        packs.select("cast", false)
        val book =
            host.importOnWorker(
                "Cold resume",
                "Morning light crossed the table. The garden was quiet. The sea was calm today."
                    .toByteArray(),
                "text/plain",
                "en",
            )
        val initial = prepare(host)
        val all =
            objects(initial.getJSONArray("utterances")).filter { it.optBoolean("included", true) }
        val target = all.last()
        val savedFrame = target.getJSONObject("adopted_take").getLong("sample_frames") / 3
        instrumentation.runOnMainSync {
            val monitor =
                androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
            val activities =
                androidx.test.runner.lifecycle.Stage.values()
                    .flatMap { monitor.getActivitiesInStage(it) }
                    .distinct()
            activities.filterIsInstance<MainActivity>().forEach { it.finish() }
        }
        delay(750)
        context.stopService(Intent(context, PlaybackService::class.java))
        host.command(
            book.getString("id"),
            "set_listening_position",
            JSONObject()
                .put("logical_utterance_id", target.getString("logical_utterance_id"))
                .put("sample_frame", savedFrame),
        )
        host.command(book.getString("id"), "set_playback", JSONObject().put("intent", "paused"))
        foreground()
        val token =
            androidx.media3.session.SessionToken(
                context,
                android.content.ComponentName(context, PlaybackService::class.java),
            )
        val player =
            androidx.media3.session.MediaController.Builder(context, token)
                .buildAsync()
                .get(15, java.util.concurrent.TimeUnit.SECONDS)
        try {
            val deadline = System.currentTimeMillis() + 15_000
            var clicked = false
            while (!clicked && System.currentTimeMillis() < deadline) {
                fun click(
                    node: android.view.accessibility.AccessibilityNodeInfo?,
                    label: String = "Play",
                ): Boolean {
                    if (node == null) return false
                    if (
                        node.contentDescription?.toString() == label ||
                            node.text?.toString() == label
                    ) {
                        var action: android.view.accessibility.AccessibilityNodeInfo? = node
                        while (action != null && !action.isClickable) action = action.parent
                        return action?.performAction(
                            android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK
                        ) == true
                    }
                    for (n in 0 until node.childCount) if (click(node.getChild(n), label)) return true
                    return false
                }
                clicked = click(instrumentation.uiAutomation.rootInActiveWindow)
                // The app opens on "Your stories": step into the story first.
                if (!clicked)
                    click(instrumentation.uiAutomation.rootInActiveWindow, "Continue the story")
                if (!clicked) delay(100)
            }
            assertTrue("Visible reader Play control must be operable", clicked)
            var playingId: String? = null
            var position = 0L
            withTimeout(15_000) {
                while (playingId == null) {
                    instrumentation.runOnMainSync {
                        if (player.isPlaying) {
                            playingId = player.currentMediaItem?.mediaId
                            position = player.currentPosition
                        }
                    }
                    if (playingId == null) delay(100)
                }
            }
            assertEquals(target.getString("logical_utterance_id"), playingId)
            val savedMs =
                savedFrame * 1000 / target.getJSONObject("adopted_take").getInt("sample_rate")
            assertTrue("Playback must resume at the stored frame, not zero", position >= savedMs)
            delay(300)
            instrumentation.runOnMainSync { player.pause() }
            delay(300)
            val after = host.observe(book.getString("id")).getJSONObject("snapshot")
            assertFalse(
                objects(after.getJSONArray("utterances")).first().getBoolean("heard_complete")
            )
            println(
                "COLD_READER_RESUME passage=$playingId saved_frame=$savedFrame observed_ms=$position skipped_prefix_not_heard=true"
            )
        } finally {
            instrumentation.runOnMainSync {
                player.pause()
                player.release()
            }
        }
    }
}
