package com.whisperbook.modular

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A passage with no letter or digit, such as a question mark and a closing quotation mark on a
 * paragraph of their own, is one Voice refuses to prepare. The real
 * preparation worker leaves it out and goes on. Synthetic text, Android system voice.
 */
@RunWith(AndroidJUnit4::class)
class UnspeakablePassageAcceptanceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val host = NativeComposition(context)
    private val state = File(host.home, "preparation.json")
    private var preserved = emptyMap<File, ByteArray?>()

    @Before
    fun keepPointersAndUseTheSystemVoice() {
        preserved = listOf(File(host.home, "models/selection.json"), host.bookFile, File(host.home, "pending-import.json"), state)
            .associateWith { it.takeIf(File::exists)?.readBytes() }
        val packs = ModelPacks(context)
        packs.select("voice", false); packs.select("voice-fr", false); packs.select("cast", false)
        instrumentation.startActivitySync(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
    }

    @After
    fun restorePointers() {
        context.stopService(Intent(context, PreparationService::class.java))
        preserved.forEach { (file, bytes) -> if (bytes == null) file.delete() else NativeComposition.atomic(file, bytes) }
    }

    @Test(timeout = 300_000)
    fun aShortBookLeavesOutItsPunctuationOnlyPassageAndPreparesTheRest() {
        val id = import(sentences = 4)
        val ended = prepare(id) { it.optString("state") in setOf("ready", "error") }
        assertEquals(ended.toString(), "ready", ended.optString("state"))
        assertEquals("whole", host.windowHead(id).getString("script_mode"))
        val passages = passages(id)
        val unspeakable = passages.singleUnspeakable()
        assertEquals("skipped", unspeakable.status)
        assertLeftOutByTheWorker(id, unspeakable)
        assertTrue("every other passage is ready: $passages",
            passages.filter { it !== unspeakable }.all { it.status == "ready" })
    }

    @Test(timeout = 300_000)
    fun aLongBookLeavesOutItsPunctuationOnlyPassageAndPreparesTheNext() {
        val id = import(sentences = 70)
        val ended = prepare(id) {
            it.optString("state") in setOf("ready", "error") || passages(id).let { all ->
                val at = all.indexOfFirst { p -> !speaks(p.text) }
                at >= 0 && all[at].status == "skipped" && all.getOrNull(at + 1)?.status == "ready"
            }
        }
        assertTrue(ended.toString(), ended.optString("state") != "error")
        assertEquals("windowed", host.windowHead(id).getString("script_mode"))
        val passages = passages(id)
        val unspeakable = passages.singleUnspeakable()
        assertEquals("skipped", unspeakable.status)
        assertLeftOutByTheWorker(id, unspeakable)
        assertEquals("the passage after it is prepared", "ready", passages[passages.indexOf(unspeakable) + 1].status)
    }

    /** The synthetic text's own test: letters and decimal digits only, independent of the app's rule. */
    private fun speaks(text: String) = text.any(Char::isLetterOrDigit)

    private data class Passage(val logicalId: String, val text: String, val status: String)

    private fun List<Passage>.singleUnspeakable(): Passage {
        val found = filter { !speaks(it.text) }
        assertEquals("the split leaves exactly one punctuation-only passage: ${found.map { it.text }}", 1, found.size)
        return found.single()
    }

    /**
     * The passage was left out by the preparation worker, with the line menu's own "leave out"
     * correction, not by the Conductor for its role.
     */
    private fun assertLeftOutByTheWorker(id: String, passage: Passage) {
        repeat(20) {
            try {
                val corrections = host.windowItems(host.windowHead(id), "corrections")
                    .map { it.getJSONObject("correction") }
                    .filter { it.getString("logical_target_id") == passage.logicalId }
                    .toList()
                assertEquals("one correction leaves out ${passage.text}: $corrections", 1, corrections.size)
                assertEquals("inclusion", corrections.single().getString("kind"))
                assertEquals("skip", corrections.single().getString("value"))
                return
            } catch (_: WindowReader.RevisionChanged) {
                Thread.sleep(50)
            }
        }
        error("The book kept changing while its corrections were read.")
    }

    /**
     * A dialogue line, then its question mark and closing quotation mark on a paragraph of their
     * own. Passages (Conductor 1.5.0) join one speaker's spans within a paragraph, so a fragment the
     * sentence split cuts off inside its paragraph ("… ?”") is said with its sentence; a fragment
     * in its own paragraph is still a passage with nothing to say.
     */
    private fun import(sentences: Int): String {
        val text = buildString {
            append("The lantern at marker zero shines across the quiet garden.\n\n")
            append("“The lantern went out…”\n\n?”\n\n")
            (1 until sentences).joinTo(this, " ") { "The lantern at marker $it shines across the quiet garden." }
        }
        val book = host.importText("Unspeakable passage ${UUID.randomUUID()}", text, "en")
        return book.getString("id").also { assertEquals(it, host.current()!!.getString("id")) }
    }

    private fun prepare(id: String, done: (JSONObject) -> Boolean): JSONObject {
        state.delete()
        ContextCompat.startForegroundService(context, Intent(context, PreparationService::class.java))
        val deadline = SystemClock.elapsedRealtime() + 280_000
        var status = JSONObject()
        while (SystemClock.elapsedRealtime() < deadline) {
            status = runCatching { JSONObject(state.readText()) }.getOrDefault(JSONObject())
            if (runCatching { done(status) }.getOrDefault(false)) return status
            Thread.sleep(250)
        }
        error("Preparation of $id neither finished nor moved past the passage: $status")
    }

    /** Every passage in reading order with its readiness, read at one revision. */
    private fun passages(id: String): List<Passage> {
        repeat(20) {
            try {
                val head = host.windowHead(id)
                val status = host.windowItems(head, "readiness").associate {
                    it.getString("logical_utterance_id") to it.getString("status")
                }
                return host.windowItems(head, "utterances").map { it.getJSONObject("utterance") }.map {
                    val logicalId = it.getString("logical_utterance_id")
                    Passage(logicalId, it.getString("text"), assertNotNullThen(status[logicalId]))
                }.toList()
            } catch (_: WindowReader.RevisionChanged) {
                Thread.sleep(50)
            }
        }
        error("The book kept changing while its passages were read.")
    }

    private fun assertNotNullThen(value: String?): String {
        assertNotNull(value)
        return value!!
    }
}
