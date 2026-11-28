package com.whisperbook.modular

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The full benchmark's voice step (benchmark part 2, Task 7): a short sample prepared through the
 * real preparation with each installed voice pack and the phone's own voice, timed, then deleted.
 * The neural cases need the voice packs installed; the phone's own voice needs nothing.
 */
@RunWith(AndroidJUnit4::class)
class BenchmarkVoiceAcceptanceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val host = NativeComposition(context)
    private val packs = ModelPacks(context)
    private val selection = File(host.home, "models/selection.json")
    private val made = mutableListOf<String>()
    private var originalSelection: ByteArray? = null

    @Before
    fun setUp() {
        originalSelection = if (selection.exists()) selection.readBytes() else null
        File(context.filesDir, "benchmark/running.json").delete()
        File(context.filesDir, "benchmark/last.json").delete()
    }

    @After
    fun tearDown() {
        for (id in made) runCatching { host.deleteBook(id) }
        originalSelection?.let { selection.writeBytes(it) } ?: selection.delete()
    }

    private fun openTestBook(): String {
        for (m in Benchmark.ORDER) packs.select(m, false)
        val text = "\"Good morning,\" said Anne.\n\n\"Good morning to you,\" replied Tom.\n"
        val id =
            runBlocking { host.importOnWorker("Test book", text.toByteArray(), "text/plain", "en") }
                .getString("id")
        made += id
        return id
    }

    private fun bookIds() =
        host.bookSummaries(includeArchived = true).map { it.getString("id") }.toSet()

    @Test
    fun voice_step_measures_the_system_voice() {
        openTestBook()
        val runner = BenchmarkRunner(host, packs)
        val result = runBlocking { runner.run(modules = emptyList()) }
        val system = result.voices.single { it.module == Estimates.SYSTEM_VOICE }
        assertEquals(system.toString(), PackState.Done, system.state)
        assertTrue(system.generationS!! > 0)
        // About ten sentences: tens of seconds of audio.
        assertTrue(system.toString(), system.audioS!! in 10.0..600.0)
        assertEquals(result, runner.last())
    }

    @Test
    fun voice_step_leaves_no_book() {
        val open = openTestBook()
        val openedAt = host.current()!!.getLong("opened_at")
        val before = bookIds()
        val chosen = if (selection.exists()) selection.readBytes() else null
        runBlocking { BenchmarkRunner(host, packs).run(modules = emptyList()) }
        assertEquals(before, bookIds())
        assertEquals(open, host.currentBookId())
        assertEquals(openedAt, host.current()!!.getLong("opened_at"))
        if (chosen == null) assertFalse(selection.exists())
        else assertArrayEquals(chosen, selection.readBytes())
        assertNotEquals(BenchmarkRunner.SAMPLE_NAME, host.latestDocumentImport()?.optString("name"))
    }

    @Test
    fun voice_packs_run_after_rankers() {
        assumeTrue("Install the CPU ranker pack first", packs.installed(CastRouting.RANKER))
        openTestBook()
        val order = mutableListOf<String>()
        runBlocking { BenchmarkRunner(host, packs).run(listOf(CastRouting.RANKER)) { order += it } }
        assertEquals(CastRouting.RANKER, order.first())
        assertEquals(Estimates.SYSTEM_VOICE, order.last())
        assertTrue(order.indexOf(CastRouting.RANKER) < order.indexOf(Estimates.SYSTEM_VOICE))
    }

    @Test
    fun voice_step_recovers_after_kill() {
        val open = openTestBook()
        val openedAt = host.current()!!.getLong("opened_at")
        val runner = BenchmarkRunner(host, packs)
        // As run() leaves it when the process dies while the phone's voice prepares the sample.
        NativeComposition.atomic(
            File(runner.dir, "running.json"),
            JSONObject()
                .put("open_book_id", open)
                .put("opened_at", openedAt)
                .put("selection", JSONObject.NULL)
                .put("samples", JSONArray())
                .put("running", Estimates.SYSTEM_VOICE)
                .toString()
                .toByteArray(),
        )
        val sample =
            runBlocking {
                    host.importOnWorker(
                        BenchmarkRunner.SAMPLE_NAME,
                        "Hello.".toByteArray(),
                        "text/plain",
                        "en",
                    )
                }
                .getString("id")
        made += sample
        assertTrue(runner.recover())
        assertFalse(sample in bookIds())
        assertEquals(open, host.currentBookId())
        assertEquals(openedAt, host.current()!!.getLong("opened_at"))
        val voice = runner.last()!!.voices.single()
        assertEquals(Estimates.SYSTEM_VOICE, voice.module)
        assertEquals(PackState.Failed, voice.state)
        assertEquals(BenchmarkRunner.STOPPED, voice.error)
    }

    @Test
    fun neural_voices_are_timed_when_installed() {
        val installed = listOf("voice", "voice-fr").filter { packs.installed(it) }
        assumeTrue("Install a voice pack first", installed.isNotEmpty())
        openTestBook()
        val result = runBlocking { BenchmarkRunner(host, packs).run(modules = emptyList()) }
        for (module in installed) {
            val v = result.voices.single { it.module == module }
            assertEquals(v.toString(), PackState.Done, v.state)
            assertTrue(v.generationS!! > 0 && v.audioS!! > 0)
        }
    }

    @Test
    fun old_last_json_still_parses() {
        val old =
            JSONObject(
                """{"app_version":"1.7.8","finished_at":5,"results":[{"module":"cast-ranker",
                "state":"Done","seconds":8.9,"agreement":null,"error":null}]}"""
            )
        val result = BenchmarkResult.parse(old)
        assertEquals(8.9, result.results.single().seconds!!, 1e-9)
        assertEquals(emptyList<VoiceResult>(), result.voices)
    }

    @Test
    fun voice_result_round_trips() {
        val result =
            BenchmarkResult(
                listOf(PackResult(CastRouting.RANKER, PackState.Done, seconds = 8.9)),
                "1.8.4",
                5,
                listOf(
                    VoiceResult("voice", PackState.Done, generationS = 4.2, audioS = 31.0),
                    VoiceResult(
                        Estimates.SYSTEM_VOICE,
                        PackState.Failed,
                        error = "Stopped unexpectedly",
                    ),
                ),
            )
        assertEquals(result, BenchmarkResult.parse(result.json()))
    }
}
