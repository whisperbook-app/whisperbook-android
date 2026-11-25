package com.whisperbook.modular

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlinx.coroutines.runBlocking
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
        val runner =
            BenchmarkRunner(host, packs) { _, bytes ->
                host.importOnWorker(BenchmarkRunner.SAMPLE_NAME, bytes, "text/plain", "en")
                throw kotlinx.coroutines.CancellationException("cancelled by the listener")
            }
        try {
            runBlocking { runner.run(listOf(CastRouting.RANKER)) }
            fail("A cancel ends the run")
        } catch (_: kotlinx.coroutines.CancellationException) {}
        assertEquals(idsBefore, bookIds())
        assertEquals(open, host.currentBookId())
        assertFalse(File(runner.dir, "running.json").exists())
        assertFalse(runner.recover())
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
