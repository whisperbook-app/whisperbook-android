package com.whisperbook.modular

import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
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
    /** Imports the sample with [module] selected and returns its book id. A seam for tests. */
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
                    throw e
                } catch (e: Exception) {
                    outcomes[module] =
                        PackResult(module, PackState.Failed, error = e.message ?: e.javaClass.simpleName)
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
        if (saved.isNull("selection")) selectionFile.delete()
        else NativeComposition.atomic(selectionFile, saved.getString("selection").toByteArray())
        if (keep != null && host.currentBookId() != keep && !host.deletion.deleted(keep))
            host.reopenBook(keep, if (saved.isNull("opened_at")) null else saved.getLong("opened_at"))
    }

    /**
     * Finishes a run the process did not live to finish: restores the library, records the pack
     * that was running as stopped. Returns whether there was one. The marker stays when restoring
     * fails (a worker still running), so the next launch tries again.
     */
    fun recover(): Boolean {
        val saved = readMarker() ?: return false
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
        /** The sample's name in the library while it runs; also how a stray one is found. */
        const val SAMPLE_NAME = "Benchmark sample"
        const val STOPPED = "Stopped unexpectedly"
    }
}
