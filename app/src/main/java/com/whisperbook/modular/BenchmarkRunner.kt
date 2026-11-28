package com.whisperbook.modular

import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Runs the benchmark: one bundled single-chapter sample imported once per ranker pack, through the
 * real import in the `:import` worker, so a native crash cannot take the screen down and the time is
 * what an import takes.
 *
 * The import makes the sample the open book, so the listener's open book is closed meanwhile and
 * reopened afterwards with its `opened_at` (its place in the library) put back; reopening clears its
 * playlist and preparation record (the owner's choice, 2026-11-25). The pack selection is put back
 * too. `running.json` records all of this before anything changes, so [recover] can finish the job
 * at the next launch if the process died mid-run.
 */
internal class BenchmarkRunner(
    private val host: NativeComposition,
    private val packs: ModelPacks,
    /** Imports a voice sample in [language] and returns its book id. A seam for tests. */
    private val importVoiceSample: suspend (language: String, bytes: ByteArray) -> String = { language, bytes ->
        host.importOnWorker(SAMPLE_NAME, bytes, "text/plain", language).getString("id")
    },
    /** Prepares the open book's narration to the end and returns its last `preparation.json`. */
    private val prepareVoices: suspend (bookId: String) -> JSONObject = { prepareOpenBook(host, it) },
    /**
     * Imports the sample with [module] selected and returns its book id. A seam for tests; last, so
     * a trailing lambda is this one.
     */
    private val importSample: suspend (module: String, bytes: ByteArray) -> String = { _, bytes ->
        host.importOnWorker(SAMPLE_NAME, bytes, "text/plain", "en").getString("id")
    },
) {
    val dir = File(host.context.filesDir, "benchmark").apply { mkdirs() }
    private val marker = File(dir, "running.json")
    private val lastFile = File(dir, "last.json")
    private val selectionFile = File(host.home, "models/selection.json")

    fun plan(): List<PackResult> =
        Benchmark.plan(CastRouting.deviceSoc(), CastRouting.deviceSocManufacturer(), packs::installed)

    fun last(): BenchmarkResult? =
        runCatching { BenchmarkResult.parse(JSONObject(lastFile.readText())) }.getOrNull()

    /** Why a run cannot start now, or null. */
    fun busyReason(playing: Boolean): String? =
        when {
            playing -> "Pause listening first."
            host.workersRunning() -> "Wait for the current preparation to finish."
            else -> null
        }

    suspend fun run(
        modules: List<String> = Benchmark.toRun(plan()),
        onProgress: (module: String) -> Unit = {},
    ): BenchmarkResult {
        // A run cut short earlier is finished first, so its record is not overwritten.
        recover()
        check(active.compareAndSet(false, true)) { "A benchmark is already running." }
        try {
            return runLocked(modules, onProgress)
        } finally {
            active.set(false)
        }
    }

    private suspend fun runLocked(modules: List<String>, onProgress: (module: String) -> Unit): BenchmarkResult {
        val bytes = host.context.assets.open("benchmark/sample.txt").use { it.readBytes() }
        // Saves the open book's record, so it can be reopened from it.
        host.bookSummaries(includeArchived = true)
        val openId = host.currentBookId()
        val openedAt = host.current()?.optLong("opened_at")
        writeMarker(
            JSONObject()
                .put("open_book_id", openId ?: JSONObject.NULL)
                .put("opened_at", openedAt ?: JSONObject.NULL)
                .put("selection", if (selectionFile.exists()) selectionFile.readText() else JSONObject.NULL)
                .put("samples", JSONArray())
                .put("running", JSONObject.NULL)
        )
        val outcomes = mutableMapOf<String, PackResult>()
        val voices = mutableListOf<VoiceResult>()
        var reference: Map<String, String>? = null
        try {
            for (module in modules) {
                onProgress(module)
                updateMarker { it.put("running", module) }
                for (m in Benchmark.ORDER) packs.select(m, m == module)
                var sample: String? = null
                try {
                    val started = System.nanoTime()
                    sample = importSample(module, bytes)
                    val seconds = (System.nanoTime() - started) / 1e9
                    updateMarker { it.getJSONArray("samples").put(sample) }
                    val decisions = decisions(sample)
                    if (module == CastRouting.RANKER) reference = decisions
                    outcomes[module] =
                        PackResult(
                            module,
                            PackState.Done,
                            seconds = seconds,
                            agreement =
                                if (module == CastRouting.RANKER) null
                                else reference?.let { Benchmark.agreement(it, decisions) },
                        )
                } catch (e: CancellationException) {
                    // The run itself was cancelled; a timeout inside one import is that pack's failure.
                    if (!currentCoroutineContext().isActive) throw e
                    outcomes[module] =
                        PackResult(module, PackState.Failed, error = e.message ?: e.javaClass.simpleName)
                } catch (e: Exception) {
                    outcomes[module] =
                        PackResult(module, PackState.Failed, error = e.message ?: e.javaClass.simpleName)
                } finally {
                    withContext(NonCancellable) { sample?.let { runCatching { host.deleteBook(it) } } }
                }
            }
            // Then the voices, one after the other, so Cast and a voice never share the CPU while timed.
            for (voice in voicesToRun()) {
                onProgress(voice)
                updateMarker { it.put("running", voice) }
                for (m in Benchmark.ORDER) packs.select(m, false)
                packs.select("cast", false)
                packs.select("voice", voice == "voice")
                packs.select("voice-fr", voice == "voice-fr")
                val language = if (voice == "voice-fr") "fr" else "en"
                var sample: String? = null
                try {
                    val text = host.context.assets.open("benchmark/voice-sample-$language.txt").use { it.readBytes() }
                    sample = importVoiceSample(language, text)
                    updateMarker { it.getJSONArray("samples").put(sample) }
                    val status = prepareVoices(sample)
                    val generation = status.optLong("synthesis_ms") / 1000.0
                    val audio = status.optLong("audio_ms") / 1000.0
                    check(audio > 0) { "The preparation made no audio." }
                    voices += VoiceResult(voice, PackState.Done, generationS = generation, audioS = audio)
                } catch (e: CancellationException) {
                    if (!currentCoroutineContext().isActive) throw e
                    voices += VoiceResult(voice, PackState.Failed, error = e.message ?: e.javaClass.simpleName)
                } catch (e: Exception) {
                    voices += VoiceResult(voice, PackState.Failed, error = e.message ?: e.javaClass.simpleName)
                } finally {
                    withContext(NonCancellable) { sample?.let { runCatching { host.deleteBook(it) } } }
                }
            }
        } finally {
            withContext(NonCancellable) { restore() }
            // Restored: nothing is left for [recover], also after a cancel. A failed restore keeps it.
            marker.delete()
        }
        val result =
            BenchmarkResult(
                plan().map { outcomes[it.module] ?: it },
                BuildConfig.VERSION_NAME,
                System.currentTimeMillis(),
                voices,
            )
        NativeComposition.atomic(lastFile, result.json().toString().toByteArray())
        marker.delete()
        return result
    }

    /**
     * Puts the library back as `running.json` found it: every sample deleted (those it lists, and
     * any book named [SAMPLE_NAME] an interrupted import left), the selection restored, and the
     * listener's book open again in its place, or none open if none was. Blocking.
     */
    fun restore() {
        val saved = readMarker() ?: return
        val keep = saved.optString("open_book_id").takeIf { !saved.isNull("open_book_id") }
        val listed = saved.getJSONArray("samples").let { a -> (0 until a.length()).map { a.getString(it) } }
        val strays =
            host.bookSummaries(includeArchived = true)
                .filter { it.optString("name") == SAMPLE_NAME }
                .map { it.getString("id") }
        for (id in (listed + strays).distinct().filter { it != keep })
            if (!host.deletion.deleted(id)) host.deleteBook(id)
        // A sample import stopped before it became a book is still the home's latest import.
        host.latestDocumentImport()
            ?.takeIf { it.optString("name") == SAMPLE_NAME }
            ?.let { host.forgetDocumentImport(it.getString("attempt_id")) }
        if (saved.isNull("selection")) selectionFile.delete()
        else NativeComposition.atomic(selectionFile, saved.getString("selection").toByteArray())
        if (keep != null && host.currentBookId() != keep && !host.deletion.deleted(keep))
            host.reopenBook(keep, if (saved.isNull("opened_at")) null else saved.getLong("opened_at"))
    }

    /**
     * Finishes a run the process did not live to finish: stops a sample import the `:import` worker
     * may still be running (it outlives the UI process), restores the library, records the pack that
     * was running as stopped. Returns whether there was one. A run still going in this process (an
     * activity recreated by a rotation) is left alone. The marker stays when stopping the worker or
     * restoring fails, so the next launch tries again. Blocking.
     */
    fun recover(): Boolean {
        if (active.get()) return false
        val saved = readMarker() ?: return false
        // Any import now is the benchmark's: a run starts only when no worker runs. Terminating its
        // attempt makes the worker's own persist of the sample refuse.
        ChapterPipeline.cancelImport(host)
        runBlocking { ChapterPipeline.awaitExit(host.context, "import") }
        restore()
        val running = saved.optString("running").takeIf { !saved.isNull("running") }
        val result =
            BenchmarkResult(
                plan().map {
                    if (it.module == running) PackResult(it.module, PackState.Failed, error = STOPPED)
                    else it
                },
                BuildConfig.VERSION_NAME,
                System.currentTimeMillis(),
                listOfNotNull(
                    running?.takeIf { it in VOICES }?.let { VoiceResult(it, PackState.Failed, error = STOPPED) }
                ),
            )
        NativeComposition.atomic(lastFile, result.json().toString().toByteArray())
        marker.delete()
        return true
    }

    /** Span id → speaker kind and candidate labels, compared by label: ids derive from the digest. */
    internal fun decisions(bookId: String): Map<String, String> {
        val book = host.savedBook(bookId)
        val candidates = host.artifact(book.getJSONObject("candidates"))
        val labels =
            ReaderLibrary.objects(candidates.getJSONArray("candidates")).associate {
                val names = it.getJSONArray("labels")
                it.getString("candidate_id") to (0 until names.length()).joinToString(" / ") { k -> names.getString(k) }
            }
        val decisions = mutableMapOf<String, String>()
        for (plan in ReaderLibrary.objects(book.getJSONArray("chapter_plans"))) {
            val ref = plan.optJSONObject("attribution") ?: continue
            for (d in ReaderLibrary.objects(host.artifact(ref).getJSONArray("decisions")))
                decisions[d.getString("span_id")] =
                    d.getString("speaker_kind") + "|" + (labels[d.optString("candidate_id")] ?: "")
        }
        return decisions
    }

    /** The installed voice packs, then the phone's own voice, which every phone has. */
    fun voicesToRun(): List<String> = listOf("voice", "voice-fr").filter(packs::installed) + Estimates.SYSTEM_VOICE

    private fun readMarker(): JSONObject? =
        if (!marker.exists()) null else runCatching { JSONObject(marker.readText()) }.getOrNull()

    private fun writeMarker(value: JSONObject) =
        NativeComposition.atomic(marker, value.toString().toByteArray())

    private fun updateMarker(change: (JSONObject) -> Unit) {
        val value = readMarker() ?: return
        change(value)
        writeMarker(value)
    }

    companion object {
        /** A run in this process: one at a time, and [recover] leaves it alone. */
        private val active = AtomicBoolean(false)

        val running: Boolean
            get() = active.get()

        /** A run's marker is left over: [recover] has work to do. Cheap; for the main thread. */
        fun pending(context: android.content.Context): Boolean =
            File(context.filesDir, "benchmark/running.json").exists()

        /** The sample's name in the library while it runs; also how a stray one is found. */
        const val SAMPLE_NAME = "Benchmark sample"
        const val STOPPED = "Stopped unexpectedly"
        val VOICES = setOf("voice", "voice-fr", Estimates.SYSTEM_VOICE)

        /**
         * Prepares the open book [bookId]'s narration through [PreparationService], as an import's
         * preparation does, and returns its `preparation.json` once it reads "ready". Blocking for
         * at most [timeoutMs]; the service is stopped afterwards.
         */
        suspend fun prepareOpenBook(host: NativeComposition, bookId: String, timeoutMs: Long = 5 * 60_000L): JSONObject {
            check(host.currentBookId() == bookId) { "The voice sample is not the open book." }
            val file = File(host.home, "preparation.json")
            file.delete()
            val intent = android.content.Intent(host.context, PreparationService::class.java)
            try {
                androidx.core.content.ContextCompat.startForegroundService(host.context, intent)
                return kotlinx.coroutines.withTimeout(timeoutMs) {
                    var status: JSONObject? = null
                    while (status == null) {
                        val s = runCatching { JSONObject(file.readText()) }.getOrNull()
                        if (s != null && s.optString("book_id") == bookId)
                            when (s.optString("state")) {
                                "ready" -> status = s
                                "error" -> error(s.optString("message"))
                            }
                        if (status == null) kotlinx.coroutines.delay(200)
                    }
                    status
                }
            } finally {
                host.context.stopService(intent)
            }
        }
    }
}
