package com.whisperbook.modular

import android.content.Context
import android.content.Intent
import android.util.JsonReader
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Real worker/JNI import checks. PDF fixtures are authored locally and never contain user text. */
@RunWith(AndroidJUnit4::class)
class ImportAcceptanceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun failedImportRetainsModelGuidanceAndTypedCodeAfterAttemptTermination() {
        val host = NativeComposition(context)
        val requested = File(host.home, "requested-import.json")
        val previous = requested.takeIf { it.exists() }?.readBytes()
        val id = UUID.randomUUID().toString()
        try {
            host.beginImportAttempt(id)
            val failure = ProcessorFailure("cast", "cast.attribute", "qwen3-test-profile", "resource_exhausted", "limit_exceeded: chapter input limit")
            val status = File(host.home, "imports/$id/status.json")
            NativeComposition.atomic(status, JSONObject().put("state", "error").put("message", failure.message)
                .put("error_code", failure.code).put("error_detail", failure.detail).toString().toByteArray())
            host.terminateImportAttempt(id)
            val retained = JSONObject(status.readText())
            assertEquals("error", retained.getString("state"))
            assertEquals(failure.message, retained.getString("message"))
            assertEquals("resource_exhausted", retained.getString("error_code"))
            assertFalse(host.importAttemptActive(id))
        } finally {
            if (previous == null) requested.delete() else NativeComposition.atomic(requested, previous)
            File(host.home, "imports/$id").deleteRecursively()
        }
    }

    private fun foreground() {
        InstrumentationRegistry.getInstrumentation().startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    private fun savedState(host: NativeComposition, id: String): String {
        val snapshot = host.observeForUi(id).getJSONObject("snapshot")
        return NativeComposition.canonical(
            JSONObject()
                .put("profile", snapshot.getJSONObject("profile"))
                .put("playback", snapshot.getJSONObject("playback"))
                .put(
                    "recordings",
                    JSONArray(
                        ReaderLibrary.objects(snapshot.getJSONArray("utterances")).map {
                            JSONObject()
                                .put("id", it.getString("logical_utterance_id"))
                                .put("take", it.optJSONObject("adopted_take")?.optJSONObject("take"))
                                .put("heard_ranges", it.optJSONObject("heard_ranges"))
                        }
                    ),
                )
        )
    }

    /** Stream the public raw artifact's unit metadata; never materialize its complete block/map tree. */
    private fun pdfPages(host: NativeComposition, book: JSONObject): Pair<Int, Int> {
        val raw = book.getJSONObject("reading").getJSONObject("raw_book")
        var count = 0
        var last = 0
        JsonReader(host.objectFile(raw).bufferedReader()).use { reader ->
            reader.beginObject()
            while (reader.hasNext()) {
                if (reader.nextName() != "source_units") reader.skipValue()
                else {
                    reader.beginArray()
                    while (reader.hasNext()) {
                        reader.beginObject()
                        while (reader.hasNext()) {
                            if (reader.nextName() == "page") last = reader.nextInt()
                            else reader.skipValue()
                        }
                        reader.endObject()
                        count++
                    }
                    reader.endArray()
                }
            }
            reader.endObject()
        }
        return count to last
    }

    @Test
    fun syntheticLargePdfProgressCancelAndRetryPreserveSavedBook() = runBlocking {
        withTimeout(300_000) {
            foreground()
            val host = NativeComposition(context)
            val previous = host.current() ?: error("Prepare a saved acceptance book first")
            val previousId = previous.getString("id")
            val before = savedState(host, previousId)
            val selection = File(host.home, "models/selection.json")
            val savedSelection = selection.takeIf { it.exists() }?.readBytes()
            try {
                ModelPacks(context).select("cast", false)
                val name = "Synthetic PDF batches ${UUID.randomUUID()}"
                val imported = async(Dispatchers.IO) {
                    runCatching {
                        host.importOnWorker(name, syntheticPdf(2390), "application/pdf", "en")
                    }
                }
                var cancelledAttempt: String? = null
                var lastPage = 0L
                withTimeout(60_000) {
                    while (cancelledAttempt == null && !imported.isCompleted) {
                        host.latestDocumentImport()?.takeIf { it.optString("name") == name }?.let {
                            val done = it.optLong("pages_done")
                            assertTrue("Page progress must never move backwards", done >= lastPage)
                            lastPage = done
                            if (done > 0 && done < it.optLong("pages_total")) {
                                val attempt = it.getString("attempt_id")
                                if (host.cancelDocumentImport(attempt)) cancelledAttempt = attempt
                            }
                        }
                        delay(2)
                    }
                }
                assertNotNull("A real incomplete page checkpoint must be cancellable", cancelledAttempt)
                val result = withTimeout(20_000) { imported.await() }
                assertTrue("Cancelled import must not activate a book", result.isFailure)
                assertEquals(previousId, host.current()!!.getString("id"))
                assertTrue("Cancellation must preserve saved takes and cursor", before == savedState(host, previousId))
                val attempt = cancelledAttempt!!
                assertEquals("cancelled", host.latestDocumentImport()!!.getString("state"))
                assertTrue("Cancelled source must remain available for local retry", File(host.home, "imports/$attempt/source").exists())
                // A late callback cannot repaint a terminal attempt or turn it into success.
                host.reportDocumentImport(attempt, "document.extract", JSONObject().put("done", 2390).put("total", 2390))
                assertEquals("cancelled", host.latestDocumentImport()!!.getString("state"))
                val retried = withTimeout(180_000) { host.retryDocumentImport(attempt) }
                assertNotEquals(previousId, retried.getString("id"))
                assertEquals(2390 to 2390, pdfPages(host, retried))
                assertEquals(36, retried.getJSONObject("reading").getJSONArray("chapters").length())
                assertTrue("Retry must preserve the previous book's accepted state", before == savedState(host, previousId))
                println("PDF_BATCH_RECOVERY pages=2390 chapters=36 progress=true cancelled=true retry=true previous_book_preserved=true")
            } finally {
                ChapterPipeline.cancelImport(host)
                ChapterPipeline.awaitExit(context, "import")
                host.openBook(previousId)
                savedSelection?.let { NativeComposition.atomic(selection, it) } ?: selection.delete()
            }
        }
    }

    @Test
    fun measureExplicitlyStagedLargePdf() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue("Private measurement requires explicit opt-in", args.getString("run_private_large_pdf") == "true")
        // A book of many chapters on a slower device (an emulator, Cast off) may pass a longer limit.
        withTimeout(args.getString("import_timeout_ms", "600000").toLong()) {
            foreground()
            val host = NativeComposition(context)
            val input = File(context.filesDir, "verification/large-import.pdf")
            assertTrue("Stage the private PDF before this explicit measurement", input.isFile)
            val expectedPages = args.getString("expected_pages", "2390").toInt()
            val expectedChapters = args.getString("expected_chapters", "36").toInt()
            val selection = File(host.home, "models/selection.json")
            val savedSelection = selection.takeIf { it.exists() }?.readBytes()
            try {
                ModelPacks(context).select("cast", false)
                val name = "Large PDF import measurement ${UUID.randomUUID()}"
                val imported = async(Dispatchers.IO) {
                    host.importOnWorker(name, input.readBytes(), "application/pdf", args.getString("language", "en"))
                }
                val phases = linkedSetOf<String>()
                var completed = 0L
                while (!imported.isCompleted) {
                    host.latestDocumentImport()?.takeIf { it.optString("name") == name }?.let {
                        val done = it.optLong("pages_done")
                        assertTrue("Page progress must remain monotonic", done >= completed)
                        completed = done
                        val phase = it.optString("phase")
                        if (phase.isNotEmpty() && phases.add(phase)) println("LARGE_PDF_PHASE phase=$phase pages=$done total=${it.optLong("pages_total")}")
                    }
                    delay(25)
                }
                val book = imported.await()
                assertEquals(expectedPages to expectedPages, pdfPages(host, book))
                assertEquals(expectedChapters, book.getJSONObject("reading").getJSONArray("chapters").length())
                val status = host.latestDocumentImport()!!
                assertEquals("ready", status.getString("state"))
                assertEquals(expectedPages.toLong(), status.getLong("pages_done"))
                assertEquals(expectedPages.toLong(), status.getLong("pages_total"))
                val profile = host.observeForUi(book.getString("id")).getJSONObject("snapshot").getJSONObject("profile").getString("profile_id")
                val result = JSONObject()
                    .put("book_id", book.getString("id"))
                    .put("profile_id", profile)
                    .put("pages", expectedPages)
                    .put("chapters", expectedChapters)
                    .put("phases", JSONArray(phases.toList()))
                NativeComposition.atomic(File(context.filesDir, "verification/large-import-result.json"), result.toString().toByteArray())
                println("LARGE_PDF_IMPORTED book_id=${book.getString("id")} profile=$profile pages=$expectedPages chapters=$expectedChapters")
            } finally {
                savedSelection?.let { NativeComposition.atomic(selection, it) } ?: selection.delete()
            }
        }
    }

    @Test
    fun createFreshAuthorityForExplicitLargeBookFirstTake() = runBlocking {
        assumeTrue("Private measurement requires explicit opt-in", InstrumentationRegistry.getArguments().getString("run_private_large_pdf") == "true")
        withTimeout(180_000) {
            val host = NativeComposition(context)
            val measurement = File(context.filesDir, "verification/large-import-result.json")
            assertTrue("A successful measured large-book import is required", measurement.isFile)
            val sourceId = JSONObject(measurement.readText()).getString("book_id")
            val source = host.savedBook(sourceId)
            val profile = host.windowHead(sourceId).getJSONObject("profile")
            val id = UUID.randomUUID().toString()
            val clone = JSONObject().apply { source.keys().forEach { put(it, source.get(it)) } }
                .put("id", id).put("name", "Large-book first-take acceptance $id")
                .put("opened_at", System.currentTimeMillis())
                .put("reading", JSONObject().put("view_type", "android.reading_reference.v1").put("chapters",
                    JSONArray(ReaderLibrary.objects(source.getJSONObject("reading").getJSONArray("chapters")).map {
                        JSONObject().put("chapter_id", it.getString("chapter_id")).put("title", it.optString("title"))
                    })))
            listOf("voice_assignment", "voice_library", "script", "script_refs", "script_revision", "voice", "voices",
                "source_sample_rates", "sample_rate", "pcm_normalization", "metadata_revision", "requested_chapter_id", "requested_chapter_token",
                "requested_chapter_command").forEach { clone.remove(it) }
            host.command(id, "open_book", JSONObject().put("source_snapshot", source.getJSONObject("source")).put("profile", profile)
                .put("input_artifacts", JSONArray(host.closure(source.getJSONObject("source")))))
            host.commandBounded(id, "accept_artifacts", JSONObject().put("artifacts", JSONArray().put(source.getJSONObject("reading_ref")))
                .put("input_artifacts", JSONArray(host.closure(source.getJSONObject("reading_ref")))))
            host.persist(clone, activate = false)
            val head = host.windowHead(id)
            assertEquals(0L, head.getLong("cast_revision"))
            assertEquals(0L, head.getJSONObject("counts").getLong("utterances"))
            assertEquals(0L, head.getJSONObject("counts").getLong("fragments"))
            assertEquals("whole", head.getString("script_mode"))
            assertEquals(NativeComposition.canonical(source.getJSONObject("reading_ref")), NativeComposition.canonical(head.getJSONObject("reading_book")))
            assertEquals(NativeComposition.canonical(profile), NativeComposition.canonical(head.getJSONObject("profile")))
            val cast = head.getJSONObject("cast_snapshot_ref")
            assertEquals(0, CharacterSummaries.read(cast, host.objectFile(cast).bufferedReader()).getJSONArray("items").length())
            assertFalse(host.savedBook(id).has("voice_assignment"))
            File(host.home, "preparation.json").delete()
            NativeComposition.atomic(File(context.filesDir, "verification/large-first-take-book.json"), JSONObject()
                .put("book_id", id).put("source_book_id", sourceId).put("profile_id", profile.getString("profile_id"))
                .put("reading_ref", source.getJSONObject("reading_ref")).toString().toByteArray())
            println("LARGE_PDF_FRESH_AUTHORITY book_id=$id cast_revision=0 utterances=0 fragments=0")
        }
    }

    @Test
    fun openFreshLargeBookForDiagnostic() {
        assumeTrue("Private measurement requires explicit opt-in", InstrumentationRegistry.getArguments().getString("run_private_large_pdf") == "true")
        val host = NativeComposition(context)
        val reference = File(context.filesDir, "verification/large-first-take-book.json")
        assertTrue("An explicitly created fresh authority is required first", reference.isFile)
        val expectedId = JSONObject(reference.readText()).getString("book_id")
        host.openBook(expectedId)
        assertEquals("Diagnostic preparation must target the explicitly opened fresh book", expectedId, host.currentBookId())
    }

    /**
     * Opt-in measurement: prepares the measured large book for `prep_minutes` (default 10) with
     * nothing playing, as the reader's Listen does, and records each change of the worker's
     * status and, at the end, the passages ready to play from the first one and their audio
     * length. Writes `verification/preparation-rate.json`; the per-stage costs are in the
     * native timing log.
     */
    @Test
    fun measurePreparationRateOfExplicitLargeBook() = runBlocking {
        assumeTrue("Private measurement requires explicit opt-in", InstrumentationRegistry.getArguments().getString("run_private_large_pdf") == "true")
        val minutes = InstrumentationRegistry.getArguments().getString("prep_minutes", "10").toLong()
        withTimeout(minutes * 60_000 + 120_000) {
            val host = NativeComposition(context)
            val reference = File(context.filesDir, "verification/large-import-result.json")
            assertTrue("A successful explicit large-book import is required first", reference.isFile)
            val id = JSONObject(reference.readText()).getString("book_id")
            if (host.currentBookId() != id) host.openBook(id)
            foreground()
            File(host.home, "preparation.json").delete()
            val started = android.os.SystemClock.elapsedRealtime()
            val changes = JSONArray()
            var last = ""
            androidx.core.content.ContextCompat.startForegroundService(context,
                Intent(context, PreparationService::class.java).putExtra("book_id", id))
            try {
                while (android.os.SystemClock.elapsedRealtime() - started < minutes * 60_000) {
                    val status = runCatching { JSONObject(File(host.home, "preparation.json").readText()) }.getOrDefault(JSONObject())
                    val key = listOf("state", "phase", "ready", "total", "message").joinToString("|") { status.opt(it)?.toString() ?: "" }
                    if (key != last) {
                        last = key
                        changes.put(JSONObject().put("ms", android.os.SystemClock.elapsedRealtime() - started).put("state", status.optString("state"))
                            .put("ready", status.optInt("ready")).put("total", status.optInt("total")).put("message", status.optString("message")))
                    }
                    assertNotEquals("Preparation must not fail: ${status.optString("message")}", "error", status.optString("state"))
                    delay(250)
                }
            } finally {
                context.stopService(Intent(context, PreparationService::class.java))
                ChapterPipeline.awaitExit(context, "preparation")
            }
            val snapshot = host.observeForUi(id).getJSONObject("snapshot")
            val first = ReaderLibrary.objects(snapshot.getJSONArray("utterances")).firstOrNull { it.optJSONObject("adopted_take") != null }
            val entries = first?.let { ReaderLibrary.objects(ReaderLibrary.playlist(id, snapshot, it.getString("logical_utterance_id"))) } ?: emptyList()
            val seconds = entries.sumOf { it.getLong("sample_frames").toDouble() / it.getInt("sample_rate") }
            val result = JSONObject().put("book_id", id).put("minutes", minutes).put("playlist_passages", entries.size)
                .put("playlist_audio_s", seconds).put("changes", changes)
            NativeComposition.atomic(File(context.filesDir, "verification/preparation-rate.json"), result.toString().toByteArray())
            println("LARGE_PDF_PREPARATION book_id=$id minutes=$minutes passages=${entries.size} audio_s=$seconds")
        }
    }

    /**
     * Opt-in measurement: leaves one passage of the measured large book out and reads it again,
     * as the reader's line menu does ("correct", kind `inclusion`), and records how long each
     * Conductor command took and where it placed the correction. Writes
     * `verification/correction-timing.json`. The book ends as it began: the passage is read.
     */
    @Test
    fun measureLeaveOutCorrectionOfExplicitLargeBook() = runBlocking {
        assumeTrue("Private measurement requires explicit opt-in", InstrumentationRegistry.getArguments().getString("run_private_large_pdf") == "true")
        val host = NativeComposition(context)
        val reference = File(context.filesDir, "verification/large-import-result.json")
        assertTrue("A successful explicit large-book import is required first", reference.isFile)
        val id = JSONObject(reference.readText()).getString("book_id")
        if (host.currentBookId() != id) host.openBook(id)
        val book = host.current() ?: error("Import the staged large PDF first")
        val page = host.windowPage(host.windowHead(id), "utterances", maxItems = 8)
        val passage = ReaderLibrary.objects(page.getJSONArray("items")).last().getJSONObject("utterance")
        val result = JSONObject().put("book_id", id).put("logical_utterance_id", passage.getString("logical_utterance_id"))
        for (value in listOf("false", "true")) {
            val snapshot = host.observeForUi(id, boundedBeforeScript = true).getJSONObject("snapshot")
            val correctionId = UUID.randomUUID().toString()
            val correction = JSONObject().put("correction_id", correctionId)
                .put("logical_target_id", passage.getString("logical_utterance_id"))
                .put("kind", "inclusion").put("value", value).put("made_at", java.time.Instant.now().toString())
                .put("anchor", ReaderLibrary.anchor(host, book, snapshot, passage))
            val started = android.os.SystemClock.elapsedRealtime()
            host.commandForUi(id, "correct", JSONObject().put("correction", correction))
            val elapsed = android.os.SystemClock.elapsedRealtime() - started
            val placement = host.windowCorrection(id, correctionId)?.optJSONObject("placement")?.optString("status")
            result.put(if (value == "false") "leave_out" else "read_again", JSONObject().put("ms", elapsed).put("placement", placement))
            println("LARGE_PDF_CORRECTION value=$value ms=$elapsed placement=$placement")
            assertEquals("The correction must be placed", "attached", placement)
        }
        NativeComposition.atomic(File(context.filesDir, "verification/correction-timing.json"), result.toString().toByteArray())
    }

    @Test
    fun prepareAndPlayFirstTakeOfExplicitLargeBook() = runBlocking {
        assumeTrue("Private measurement requires explicit opt-in", InstrumentationRegistry.getArguments().getString("run_private_large_pdf") == "true")
        // A slower device (an emulator) may pass a longer wait for the first take.
        val firstTakeMs = InstrumentationRegistry.getArguments().getString("first_take_timeout_ms", "150000").toLong()
        val heardMs = InstrumentationRegistry.getArguments().getString("heard_timeout_ms", "10000").toLong()
        withTimeout(firstTakeMs + heardMs + 20_000) {
            val host = NativeComposition(context)
            val fresh = InstrumentationRegistry.getArguments().getString("fresh_large_authority") == "true"
            val reference = File(context.filesDir, if (fresh) "verification/large-first-take-book.json" else "verification/large-import-result.json")
            assertTrue("A successful explicit large-book import is required first", reference.isFile)
            val expectedId = JSONObject(reference.readText()).getString("book_id")
            if (host.currentBookId() != expectedId) host.openBook(expectedId)
            assertEquals("First-take acceptance must use the measured large book", expectedId, host.currentBookId())
            foreground()
            val book = host.current() ?: error("Import the staged large PDF first")
            val id = book.getString("id")
            val initial = host.observeForUi(id).getJSONObject("snapshot")
            assertTrue("The reader must use an explicit private reading view", initial.getJSONObject("reading").getString("view_type") in
                setOf("android.reading.v1", "android.window_reading.v1"))
            File(host.home, "preparation.json").delete()
            val preparationStarted = android.os.SystemClock.elapsedRealtime()
            val milestones = File(context.filesDir, "verification/large-first-take-milestones.json")
            NativeComposition.atomic(milestones, JSONObject().put("book_id", id).put("first_ready_ms", JSONObject.NULL).toString().toByteArray())
            androidx.core.content.ContextCompat.startForegroundService(context,
                Intent(context, PreparationService::class.java).putExtra("book_id", id))
            try {
                withTimeout(firstTakeMs) {
                    while (true) {
                        val status = runCatching { JSONObject(File(host.home, "preparation.json").readText()) }.getOrDefault(JSONObject())
                        assertNotEquals("First-take preparation must succeed", "error", status.optString("state"))
                        if (status.optString("book_id") == id && status.optInt("ready") > 0) {
                            val firstReady = android.os.SystemClock.elapsedRealtime() - preparationStarted
                            NativeComposition.atomic(milestones, JSONObject().put("book_id", id).put("first_ready_ms", firstReady).toString().toByteArray())
                            println("LARGE_PDF_FIRST_READY book_id=$id first_ready_ms=$firstReady")
                            break
                        }
                        delay(50)
                    }
                }
            } finally {
                context.stopService(Intent(context, PreparationService::class.java))
                ChapterPipeline.awaitExit(context, "preparation")
            }
            val snapshot = host.observeForUi(id).getJSONObject("snapshot")
            val first = ReaderLibrary.objects(snapshot.getJSONArray("utterances")).first { it.optJSONObject("adopted_take") != null }
            val entry = ReaderLibrary.objects(ReaderLibrary.playlist(id, snapshot, first.getString("logical_utterance_id"))).first()
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            lateinit var future: com.google.common.util.concurrent.ListenableFuture<androidx.media3.session.MediaController>
            instrumentation.runOnMainSync {
                future = androidx.media3.session.MediaController.Builder(context,
                    androidx.media3.session.SessionToken(context, android.content.ComponentName(context, PlaybackService::class.java))).buildAsync()
            }
            val player = future.get(15, java.util.concurrent.TimeUnit.SECONDS)
            try {
                val extras = android.os.Bundle().apply {
                    putString("book_id", id); putString("queue_token", UUID.randomUUID().toString())
                    putLong("requested_start_frame", 0); putInt("sample_rate", entry.getInt("sample_rate"))
                    putLong("sample_frames", entry.getLong("sample_frames")); putString("take", entry.getJSONObject("take").toString())
                }
                instrumentation.runOnMainSync {
                    player.setMediaItem(androidx.media3.common.MediaItem.Builder().setMediaId(entry.getString("logical_id"))
                        .setUri(android.net.Uri.fromFile(host.objectFile(entry.getJSONObject("audio"))))
                        .setMediaMetadata(androidx.media3.common.MediaMetadata.Builder().setTitle("Large book first take").setExtras(extras).build()).build())
                    player.prepare(); player.play()
                }
                withTimeout(30_000) {
                    var ended = false
                    while (!ended) {
                        instrumentation.runOnMainSync { ended = player.playbackState == androidx.media3.common.Player.STATE_ENDED }
                        if (!ended) delay(50)
                    }
                }
                withTimeout(heardMs) {
                    var revision = snapshot.getLong("revision")
                    val windowed = WindowReader.isWindowView(snapshot)
                    val offset = if (windowed) snapshot.getLong("window_offset") + ReaderLibrary.objects(snapshot.getJSONArray("window_rows"))
                        .indexOfFirst { it.getJSONObject("utterance").getString("logical_utterance_id") == entry.getString("logical_id") } else 0L
                    while (true) {
                        val heard = if (windowed) {
                            val page = host.windowPageAt(id, revision, "utterances", offset = offset, maxItems = 1)
                            if (page.optBoolean("reset_required")) { revision = page.getLong("revision"); continue }
                            page.getJSONArray("items").getJSONObject(0).getJSONObject("utterance").also {
                                assertEquals("Heard proof must still identify the exact played passage", entry.getString("logical_id"), it.getString("logical_utterance_id"))
                            }
                        } else try {
                            ReaderLibrary.objects(host.observeForUi(id).getJSONObject("snapshot").getJSONArray("utterances"))
                                .single { it.getString("logical_utterance_id") == entry.getString("logical_id") }
                        } catch (_: WindowReader.RevisionChanged) { continue }
                        val ranges = heard.getJSONObject("heard_ranges").optJSONArray(entry.getJSONObject("take").getString("sha256"))
                        if (heard.optBoolean("heard_complete") && ranges?.length() == 1 &&
                            ranges.getJSONArray(0).getLong(0) == 0L &&
                            ranges.getJSONArray(0).getLong(1) == entry.getLong("sample_frames")) break
                        delay(100)
                    }
                }
                println("LARGE_PDF_FIRST_TAKE book_id=$id frames=${entry.getLong("sample_frames")} sample_rate=${entry.getInt("sample_rate")} played=true")
                NativeComposition.atomic(milestones, JSONObject(milestones.readText()).put("heard_complete", true)
                    .put("heard_frames", entry.getLong("sample_frames")).toString().toByteArray())
            } finally {
                instrumentation.runOnMainSync { player.pause(); player.clearMediaItems(); player.release() }
            }
        }
    }

    private fun syntheticPdf(pages: Int): ByteArray {
        val objects = ArrayList<String>(3 + pages * 2)
        objects += "<< /Type /Catalog /Pages 2 0 R >>"
        objects += "<< /Type /Pages /Kids [${(0 until pages).joinToString(" ") { "${4 + it * 2} 0 R" }}] /Count $pages >>"
        objects += "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>"
        repeat(pages) { page ->
            val content = buildString {
                append("BT /F1 12 Tf 36 740 Td ")
                if (page % 67 == 0) append("(Chapter ${page / 67 + 1}) Tj 0 -28 Td ")
                repeat(3) { line ->
                    append("(Page ${page + 1} line ${line + 1}. The garden was quiet beside the open window.) Tj 0 -18 Td ")
                }
                append("ET\n")
            }
            objects += "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Resources << /Font << /F1 3 0 R >> >> /Contents ${5 + page * 2} 0 R >>"
            objects += "<< /Length ${content.toByteArray(Charsets.US_ASCII).size} >>\nstream\n${content}endstream"
        }
        val output = ByteArrayOutputStream()
        fun write(text: String) = output.write(text.toByteArray(Charsets.US_ASCII))
        write("%PDF-1.4\n")
        val offsets = ArrayList<Int>(objects.size)
        objects.forEachIndexed { index, value ->
            offsets += output.size()
            write("${index + 1} 0 obj\n$value\nendobj\n")
        }
        val xref = output.size()
        write("xref\n0 ${objects.size + 1}\n0000000000 65535 f \n")
        offsets.forEach { write("%010d 00000 n \n".format(java.util.Locale.ROOT, it)) }
        write("trailer\n<< /Size ${objects.size + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        return output.toByteArray()
    }
}
