package com.whisperbook.modular

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The benchmark runner on a device with the CPU ranker pack installed (provision it with
 * `RankerAcceptanceTest#provisionRankerPacks`). Each test leaves the library as it found it.
 */
@OptIn(kotlinx.coroutines.DelicateCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
class BenchmarkAcceptanceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val host = NativeComposition(context)
    private val packs = ModelPacks(context)
    private val selection = File(host.home, "models/selection.json")
    private val made = mutableListOf<String>()
    private var originalSelection: ByteArray? = null

    @Before
    fun setUp() {
        assumeTrue("Install the CPU ranker pack first", packs.installed(CastRouting.RANKER))
        originalSelection = if (selection.exists()) selection.readBytes() else null
        File(context.filesDir, "benchmark").deleteRecursively()
    }

    @After
    fun tearDown() {
        for (id in made) runCatching { host.deleteBook(id) }
        originalSelection?.let { selection.writeBytes(it) } ?: selection.delete()
    }

    /** A short story imported with no ranker selected (Cast's rules: quick), now the open book. */
    private fun openTestBook(): String {
        for (m in Benchmark.ORDER) packs.select(m, false)
        val text = "\"Good morning,\" said Anne.\n\n\"Good morning to you,\" replied Tom.\n"
        val id = runBlocking { host.importOnWorker("Test book", text.toByteArray(), "text/plain", "en") }.getString("id")
        made += id
        return id
    }

    private fun bookIds() = host.bookSummaries(includeArchived = true).map { it.getString("id") }.toSet()

    /** The home shows the latest import's state: never the sample's. */
    private fun assertNoSampleImportShown() =
        assertNotEquals(BenchmarkRunner.SAMPLE_NAME, host.latestDocumentImport()?.optString("name"))

    @Test
    fun library_unchanged_after_run() {
        val open = openTestBook()
        packs.select(CastRouting.RANKER_GPU, true)
        val selectionBefore = selection.readText()
        val idsBefore = bookIds()
        val openedAt = host.current()!!.getLong("opened_at")

        val result = runBlocking { BenchmarkRunner(host, packs).run(listOf(CastRouting.RANKER)) }

        assertEquals(idsBefore, bookIds())
        assertEquals(open, host.currentBookId())
        assertEquals(openedAt, host.current()!!.getLong("opened_at"))
        assertEquals(selectionBefore, selection.readText())
        assertNoSampleImportShown()
        val cpu = result.results.first { it.module == CastRouting.RANKER }
        assertEquals(PackState.Done, cpu.state)
        assertTrue(cpu.seconds!! > 0)
        assertEquals(result, BenchmarkRunner(host, packs).last())
        // The record round-trips through its JSON form.
        assertEquals(result, BenchmarkResult.parse(result.json()))
        println("BENCHMARK_CPU_SECONDS ${cpu.seconds}")
    }

    @Test
    fun no_open_book_stays_none() {
        val open = openTestBook()
        host.archiveBook(open)
        selection.delete()
        assertNull(host.currentBookId())

        runBlocking { BenchmarkRunner(host, packs).run(listOf(CastRouting.RANKER)) }

        assertNull(host.currentBookId())
        assertFalse(selection.exists())
        assertTrue(host.bookSummaries(includeArchived = true).none { it.optString("name") == BenchmarkRunner.SAMPLE_NAME })
    }

    @Test
    fun recover_after_kill() {
        val open = openTestBook()
        val openedAt = host.current()!!.getLong("opened_at")
        val runner = BenchmarkRunner(host, packs)
        // As run() leaves it when the process dies inside the CPU pack's import.
        NativeComposition.atomic(
            File(runner.dir, "running.json"),
            JSONObject()
                .put("open_book_id", open)
                .put("opened_at", openedAt)
                .put("selection", JSONObject.NULL)
                .put("samples", JSONArray())
                .put("running", CastRouting.RANKER)
                .toString()
                .toByteArray(),
        )
        val sample =
            runBlocking { host.importOnWorker(BenchmarkRunner.SAMPLE_NAME, "Hello.".toByteArray(), "text/plain", "en") }
                .getString("id")
        made += sample
        assertEquals(sample, host.currentBookId())

        assertTrue(runner.recover())

        assertFalse(sample in bookIds())
        assertEquals(open, host.currentBookId())
        assertEquals(openedAt, host.current()!!.getLong("opened_at"))
        assertFalse(selection.exists())
        val cpu = runner.last()!!.results.first { it.module == CastRouting.RANKER }
        assertEquals(PackState.Failed, cpu.state)
        assertEquals(BenchmarkRunner.STOPPED, cpu.error)
        assertFalse(runner.recover())
    }

    @Test
    fun failed_pack_does_not_stop_the_others() {
        val open = openTestBook()
        val idsBefore = bookIds()
        val plain = BenchmarkRunner(host, packs)
        val runner =
            BenchmarkRunner(host, packs) { module, bytes ->
                if (module == CastRouting.RANKER_GPU) throw IllegalStateException("forced")
                host.importOnWorker(BenchmarkRunner.SAMPLE_NAME, bytes, "text/plain", "en").getString("id")
            }

        val result = runBlocking { runner.run(listOf(CastRouting.RANKER, CastRouting.RANKER_GPU)) }

        val byModule = result.results.associateBy { it.module }
        assertEquals(PackState.Done, byModule.getValue(CastRouting.RANKER).state)
        assertEquals(PackState.Failed, byModule.getValue(CastRouting.RANKER_GPU).state)
        assertEquals("forced", byModule.getValue(CastRouting.RANKER_GPU).error)
        assertEquals(idsBefore, bookIds())
        assertEquals(open, host.currentBookId())
        assertEquals(result, plain.last())
    }

    @Test
    fun cancel_restores_and_leaves_nothing_to_recover() {
        val open = openTestBook()
        val idsBefore = bookIds()
        val imported = CompletableDeferred<Unit>()
        val runner =
            BenchmarkRunner(host, packs) { _, bytes ->
                host.importOnWorker(BenchmarkRunner.SAMPLE_NAME, bytes, "text/plain", "en")
                imported.complete(Unit)
                awaitCancellation()
            }
        // The listener's Cancel: the run's job is cancelled while a pack is being timed.
        val job = GlobalScope.launch(Dispatchers.IO) { runner.run(listOf(CastRouting.RANKER)) }
        runBlocking {
            imported.await()
            job.cancelAndJoin()
        }
        assertEquals(idsBefore, bookIds())
        assertEquals(open, host.currentBookId())
        assertFalse(File(runner.dir, "running.json").exists())
        assertFalse(runner.recover())
        assertNoSampleImportShown()
    }

    /** The review's critical finding: the UI died, the `:import` worker did not. */
    @Test
    fun recover_stops_a_live_sample_import() {
        val open = openTestBook()
        val openedAt = host.current()!!.getLong("opened_at")
        val runner = BenchmarkRunner(host, packs)
        NativeComposition.atomic(
            File(runner.dir, "running.json"),
            JSONObject()
                .put("open_book_id", open)
                .put("opened_at", openedAt)
                .put("selection", JSONObject.NULL)
                .put("samples", JSONArray())
                .put("running", CastRouting.RANKER)
                .toString()
                .toByteArray(),
        )
        for (m in Benchmark.ORDER) packs.select(m, m == CastRouting.RANKER)
        val bytes = context.assets.open("benchmark/sample.txt").use { it.readBytes() }
        val importing =
            GlobalScope.async(Dispatchers.IO) {
                runCatching { host.importOnWorker(BenchmarkRunner.SAMPLE_NAME, bytes, "text/plain", "en") }
            }
        val until = System.currentTimeMillis() + 15_000
        while (!ChapterPipeline.running(context, "import") && System.currentTimeMillis() < until) Thread.sleep(25)
        assertTrue("the import worker started", ChapterPipeline.running(context, "import"))

        assertTrue(runner.recover())
        runBlocking { importing.await() }.getOrNull()?.let { made += it.getString("id") }
        Thread.sleep(2000)

        assertTrue(host.bookSummaries(includeArchived = true).none { it.optString("name") == BenchmarkRunner.SAMPLE_NAME })
        assertEquals(open, host.currentBookId())
        assertEquals(openedAt, host.current()!!.getLong("opened_at"))
        assertNoSampleImportShown()
    }

    /** A rotation recreates the activity; its recover() must leave a run still going alone. */
    @Test
    fun recover_leaves_a_run_in_this_process_alone() {
        openTestBook()
        val entered = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        val runner =
            BenchmarkRunner(host, packs) { _, _ ->
                entered.complete(Unit)
                gate.await()
                throw IllegalStateException("gated")
            }
        val running = GlobalScope.async(Dispatchers.IO) { runner.run(listOf(CastRouting.RANKER)) }
        runBlocking { entered.await() }

        assertFalse(BenchmarkRunner(host, packs).recover())
        assertTrue(File(runner.dir, "running.json").exists())

        gate.complete(Unit)
        val result = runBlocking { running.await() }
        assertEquals(PackState.Failed, result.results.first { it.module == CastRouting.RANKER }.state)
        assertFalse(File(runner.dir, "running.json").exists())
    }

    /** A timeout inside one pack's import is that pack's failure, not the end of the run. */
    @Test
    fun a_timeout_fails_only_that_pack() {
        openTestBook()
        val idsBefore = bookIds()
        val runner =
            BenchmarkRunner(host, packs) { module, bytes ->
                if (module == CastRouting.RANKER_GPU) withTimeout(1) { delay(1_000) }
                host.importOnWorker(BenchmarkRunner.SAMPLE_NAME, bytes, "text/plain", "en").getString("id")
            }

        val result = runBlocking { runner.run(listOf(CastRouting.RANKER_GPU, CastRouting.RANKER)) }

        val byModule = result.results.associateBy { it.module }
        assertEquals(PackState.Failed, byModule.getValue(CastRouting.RANKER_GPU).state)
        assertEquals(PackState.Done, byModule.getValue(CastRouting.RANKER).state)
        assertEquals(idsBefore, bookIds())
    }

    @Test
    fun sample_is_one_chapter() {
        openTestBook()
        var chapters = -1
        var decisions = 0
        val runner =
            BenchmarkRunner(host, packs) { _, bytes ->
                val id = host.importOnWorker(BenchmarkRunner.SAMPLE_NAME, bytes, "text/plain", "en").getString("id")
                chapters = host.savedBook(id).getJSONArray("chapter_plans").length()
                decisions = BenchmarkRunner(host, packs).decisions(id).size
                id
            }
        runBlocking { runner.run(listOf(CastRouting.RANKER)) }
        assertEquals(1, chapters)
        assertTrue("decisions=$decisions", decisions > 20)
        println("BENCHMARK_SAMPLE_DECISIONS $decisions")
    }
}
