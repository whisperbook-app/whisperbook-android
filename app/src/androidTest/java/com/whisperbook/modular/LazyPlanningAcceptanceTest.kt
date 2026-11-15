package com.whisperbook.modular

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LazyPlanningAcceptanceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private fun snapshot(host: NativeComposition, id: String) = host.observeForUi(id).getJSONObject("snapshot")
    private fun takes(snapshot: JSONObject) = ReaderLibrary.objects(snapshot.getJSONArray("utterances"))
        .filter { it.optJSONObject("adopted_take") != null }
        .associate { it.getString("logical_utterance_id") to it.getJSONObject("adopted_take").getJSONObject("take").getString("sha256") }

    private suspend fun await(host: NativeComposition, condition: () -> Boolean) {
        withTimeout(240_000) {
            while (!condition()) {
                val status = runCatching { JSONObject(File(host.home, "preparation.json").readText()) }.getOrDefault(JSONObject())
                assertNotEquals("Preparation must not fail during lazy progression", "error", status.optString("state"))
                delay(50)
            }
        }
    }

    private fun prepare(id: String) = ContextCompat.startForegroundService(context,
        Intent(context, PreparationService::class.java).putExtra("book_id", id))

    @Test
    fun actualCastChapterChooserPrefersFuturePendingWorkBeforeEarlierGaps() {
        val host = NativeComposition(context)
        val order = listOf("first", "second", "third", "fourth")
        val book = JSONObject().put("reading", JSONObject().put("chapters",
            JSONArray(order.map { JSONObject().put("chapter_id", it) })))
            .put("pending_chapters", JSONArray(listOf("second", "fourth")))
        val snapshot = JSONObject().put("utterances", JSONArray().put(JSONObject()
            .put("logical_utterance_id", "current").put("chapter_id", "third")))
            .put("playback", JSONObject().put("logical_utterance_id", "current"))
        assertEquals("The chooser used by both Cast request and execution must select chapter four", "fourth", host.pendingChapter(book, snapshot))
        snapshot.put("chapter_selection", JSONArray(listOf("first", "second", "third")))
        assertEquals("second", host.pendingChapter(book, snapshot))
        snapshot.remove("chapter_selection")
        book.put("requested_chapter_id", "second")
        assertEquals("second", host.pendingChapter(book, snapshot))
    }

    @Test
    fun baselineChaptersStreamAcrossRestartAndPriorityWithoutRewinding() = runBlocking {
        withTimeout(300_000) {
            val host = NativeComposition(context)
            val previous = host.currentBookId()
            val selection = File(host.home, "models/selection.json")
            val savedSelection = selection.takeIf { it.exists() }?.readBytes()
            try {
                val packs = ModelPacks(context)
                assertTrue("Install the English neural voice pack for acceptance", packs.installed("voice"))
                packs.select("voice", true); packs.select("cast", false)
                val text = "Chapter 1\n\n" + (1..10).joinToString(" ") { "The quiet garden waited beside window number $it." } +
                    "\n\nChapter 2\n\nThe sea was calm. Morning light returned.\n\nChapter 3\n\n" +
                    (1..8).joinToString(" ") { "The path crossed the field beside gate number $it." }
                val book = host.importOnWorker("Lazy baseline ${UUID.randomUUID()}", text.toByteArray(), "text/plain", "en")
                val id = book.getString("id")
                val chapters = ReaderLibrary.objects(book.getJSONObject("reading").getJSONArray("chapters")).map { it.getString("chapter_id") }
                assertEquals(3, book.getJSONArray("chapter_plans").length())
                assertEquals(0, book.getJSONArray("pending_chapters").length())
                InstrumentationRegistry.getInstrumentation().startActivitySync(Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
                File(host.home, "preparation.json").delete()
                prepare(id)
                await(host) { takes(snapshot(host, id)).isNotEmpty() }
                val first = snapshot(host, id)
                val firstTakes = takes(first)
                assertEquals("Only the first chapter is planned before its audio streams", 1, first.getJSONObject("script_refs").length())
                assertTrue("Conductor seeds the initial passage so its prepared prefix is playable", ReaderLibrary.playlist(id, first).length() > 0)
                val waitingGap = JSONObject(first.toString())
                waitingGap.getJSONObject("playback").put("logical_utterance_id", JSONObject.NULL)
                waitingGap.getJSONArray("utterances").getJSONObject(0).put("heard_complete", true)
                assertEquals("A null cursor waiting beyond heard audio must not replay the prefix", 0, ReaderLibrary.playlist(id, waitingGap).length())
                val lateOnly = JSONObject(waitingGap.toString())
                lateOnly.getJSONObject("script_refs").remove(chapters[0])
                assertEquals("A later chapter cannot bypass the first selected missing chapter", 0, ReaderLibrary.playlist(id, lateOnly).length())
                context.stopService(Intent(context, PreparationService::class.java))
                ChapterPipeline.awaitExit(context, "preparation")
                host.prioritizeChapter(id, chapters[2])
                File(host.home, "preparation.json").delete()
                prepare(id)
                await(host) {
                    val view = snapshot(host, id)
                    val target = ReaderLibrary.objects(view.getJSONArray("utterances")).firstOrNull {
                        it.getString("chapter_id") == chapters[2] && it.optBoolean("included", true)
                    }
                    val metadata = host.savedBook(id)
                    target?.optJSONObject("adopted_take") != null &&
                        view.getJSONObject("playback").optString("logical_utterance_id") == target.getString("logical_utterance_id") &&
                        !metadata.has("requested_chapter_id") && !metadata.has("requested_chapter_token") &&
                        !metadata.has("requested_chapter_command")
                }
                val prioritized = snapshot(host, id)
                assertFalse("Earlier unplanned chapter must not preempt explicit priority", prioritized.getJSONObject("script_refs").has(chapters[1]))
                val target = ReaderLibrary.objects(prioritized.getJSONArray("utterances")).first {
                    it.getString("chapter_id") == chapters[2] && it.optBoolean("included", true)
                }.getString("logical_utterance_id")
                assertEquals(target, prioritized.getJSONObject("playback").getString("logical_utterance_id"))
                context.stopService(Intent(context, PreparationService::class.java))
                ChapterPipeline.awaitExit(context, "preparation")
                File(host.home, "preparation.json").delete()
                prepare(id)
                await(host) { runCatching { JSONObject(File(host.home, "preparation.json").readText()).optString("state") == "ready" }.getOrDefault(false) }
                val after = snapshot(host, id)
                assertEquals(3, after.getJSONObject("script_refs").length())
                assertTrue(ReaderLibrary.objects(after.getJSONArray("utterances")).filter { it.optBoolean("included", true) }.all { it.optJSONObject("adopted_take") != null })
                for ((utterance, take) in firstTakes) assertEquals("Accepted recordings must survive restart", take, takes(after)[utterance])
                assertEquals("Later chapter planning must not rewind the saved cursor", target, after.getJSONObject("playback").getString("logical_utterance_id"))
                println("LAZY_BASELINE chapters=3 initial_prefix=true priority=3 restarts=2 takes_preserved=true cursor_preserved=true")
            } finally {
                context.stopService(Intent(context, PreparationService::class.java))
                ChapterPipeline.cancelImport(host)
                ChapterPipeline.awaitExit(context, "preparation")
                ChapterPipeline.awaitExit(context, "import")
                previous?.let { host.openBook(it) }
                savedSelection?.let { NativeComposition.atomic(selection, it) } ?: selection.delete()
            }
        }
    }
}
