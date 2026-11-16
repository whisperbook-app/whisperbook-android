package com.whisperbook.modular

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReadingViewsAcceptanceTest {
    @Test
    fun largeProvenanceIsSkippedAndCachedViewReuseDoesNotDependOnFieldOrder() {
        val reading = buildString {
            append("""{"schema_id":"whisperbook.reading_book","schema_version":1,"blocks":[{"block_id":"b","role":"paragraph","text":"Élodie 🌊","source_ranges":[{"start":0,"end":12}]}],"chapters":[{"chapter_id":"c","block_ids":["b"]}],"language":"fr","raw_book":{"sha256":"raw"},"source_map":[""")
            repeat(80_366) { index ->
                if (index > 0) append(',')
                append("""{"block_id":"b","raw_block_id":"r","reading_range":{"start":0,"end":12},"raw_range":{"start":0,"end":12}}""")
            }
            append("],\"transforms\":[{\"unneeded\":true}]}")
        }
        val view = ReadingViews.reading(reading.reader())
        assertEquals("android.reading.v1", view.getString("view_type"))
        assertFalse(view.has("source_map"))
        assertFalse(view.has("transforms"))
        assertFalse("A private view must not claim a portable artifact schema", view.has("schema_id"))
        assertTrue("View shape must be independent of provenance row count", view.toString().length < 1000)
        val response = """{"ok":true,"result":{"snapshot":{"reading":$reading,"reading_book":{"sha256":"ref"},"schema_version":2}}}"""
        val projected = ReadingViews.observation(response, "ref", view)
        assertSame("Sorted JSON places reading before reading_book; reuse must still work", view, projected.getJSONObject("result").getJSONObject("snapshot").getJSONObject("reading"))
        assertTrue(ReadingViews.observation("""{"ok":true,"result":{"snapshot":{"reading":null,"reading_book":null}}}""").getJSONObject("result").getJSONObject("snapshot").isNull("reading_book"))
    }

    @Test
    fun theBooksOwnTitleIsKeptInTheReadingViewAndInTheBookSummary() {
        val reading = """{"blocks":[],"chapters":[],"coverage":{"status":"complete"},"language":"en","raw_book":{"sha256":"r"},"schema_id":"whisperbook.reading_book","schema_version":1,"source_map":[],"title":"The Lamp Keeper"}"""
        assertEquals("The Lamp Keeper", ReadingViews.reading(reading.reader()).getString("title"))
        val untitled = reading.replace(""","title":"The Lamp Keeper"""", "")
        assertFalse(ReadingViews.reading(untitled.reader()).has("title"))
        val summary = ReadingViews.summary("""{"id":"b","language":"en","name":"the-lamp-keeper.txt","reading":{"blocks":[]},"title":"The Lamp Keeper"}""".reader())
        assertEquals("The Lamp Keeper", summary.getString("title"))
        assertEquals("the-lamp-keeper.txt", summary.getString("name"))
    }

    @Test
    fun streamedProvenanceRetainsUtf8CorrectionAndUndo() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val host = NativeComposition(context)
        val previous = host.currentBookId()
        val selection = File(host.home, "models/selection.json")
        val savedSelection = selection.takeIf { it.exists() }?.readBytes()
        try {
            ModelPacks(context).select("cast", false)
            val book = host.importText("Streamed correction ${UUID.randomUUID()}", "${"🌊".repeat(80)}\n\nÉlodie regarde la mer.\n\n${"🌊".repeat(80)}", "fr")
            val ref = book.getJSONObject("reading_ref")
            val original = host.artifact(ref)
            assertTrue(original.has("source_map"))
            val snapshot = host.observeForUi(book.getString("id")).getJSONObject("snapshot")
            assertSame("Active base reading is shared across host instances", book.getJSONObject("reading"), NativeComposition(context).savedBook(book.getString("id")).getJSONObject("reading"))
            assertSame(book.getJSONObject("reading"), snapshot.getJSONObject("reading"))
            assertFalse(snapshot.getJSONObject("reading").has("source_map"))
            val passage = ReaderLibrary.objects(ReaderLibrary.readingPassages(book, snapshot)).first { it.getString("text").contains("Élodie") }
            val anchor = ReaderLibrary.anchor(host, book, snapshot, passage)
            assertEquals("Élodie regarde la mer.", anchor.getString("quote"))
            val raw = host.artifact(original.getJSONObject("raw_book"))
            val source = host.objectFile(raw.getJSONObject("source_text")).readBytes()
            val start = anchor.getJSONObject("range").getInt("start")
            val end = anchor.getJSONObject("range").getInt("end")
            val before = String(source, 0, start, Charsets.UTF_8).codePoints().toArray().takeLast(24).toIntArray()
            val after = String(source, end, source.size - end, Charsets.UTF_8).codePoints().toArray().take(24).toIntArray()
            assertEquals(String(before, 0, before.size), anchor.getString("prefix"))
            assertEquals(String(after, 0, after.size), anchor.getString("suffix"))
            val correction = UUID.randomUUID().toString()
            host.command(book.getString("id"), "correct", JSONObject().put("correction", JSONObject()
                .put("correction_id", correction).put("logical_target_id", passage.getString("block_id"))
                .put("kind", "text").put("value", "Élodie écoute la mer.")
                .put("made_at", java.time.Instant.now().toString()).put("anchor", anchor)))
            val record = ReaderLibrary.objects(host.observeForUi(book.getString("id")).getJSONObject("snapshot").getJSONArray("corrections")).single()
            assertEquals("attached", record.getJSONObject("placement").getString("status"))
            host.command(book.getString("id"), "undo_correction", JSONObject().put("correction_id", correction))
            assertFalse(ReaderLibrary.objects(host.observeForUi(book.getString("id")).getJSONObject("snapshot").getJSONArray("corrections")).single().getBoolean("active"))
            assertTrue("Original CAS provenance remains complete", host.artifact(ref).has("source_map"))
            assertTrue("Public observation remains a complete portable DTO", host.observe(book.getString("id")).getJSONObject("snapshot").getJSONObject("reading").has("source_map"))
        } finally {
            previous?.let { host.openBook(it) }
            savedSelection?.let { NativeComposition.atomic(selection, it) } ?: selection.delete()
        }
    }

    @Test
    fun sharedViewUsesFullVerifiedReferenceAndDoesNotCacheFailedLoads() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val host = NativeComposition(context)
        fun artifact(text: String) = host.putJson(JSONObject().put("schema_id", "whisperbook.reading_book").put("schema_version", 1)
            .put("blocks", org.json.JSONArray().put(JSONObject().put("block_id", "b").put("text", text).put("role", "paragraph")))
            .put("chapters", org.json.JSONArray()).put("language", "en"))
        fun load(ref: JSONObject) = ReadingViews.reading(host.objectFile(ref).bufferedReader())
        val ref = artifact("First ${UUID.randomUUID()}")
        val first = SharedReadingView.resolve(ref) { load(ref) }!!
        assertSame(first, SharedReadingView.resolve(JSONObject(ref.toString())) { error("Same complete reference must reuse the active view") })
        val changedLength = JSONObject(ref.toString()).put("byte_length", ref.getLong("byte_length") + 1)
        assertTrue("Same SHA with a different full reference must verify rather than reuse", runCatching { SharedReadingView.resolve(changedLength) { load(changedLength) } }.isFailure)
        assertNull(SharedReadingView.resolve(null) { error("Null reference must not load/share a view") })
        assertNull(SharedReadingView.resolve(JSONObject(ref.toString()).put("schema_version", 1.2)) { error("Fractional version must not be cached") })
        val otherRef = artifact("Second ${UUID.randomUUID()}")
        assertNotSame(first, SharedReadingView.resolve(otherRef) { load(otherRef) })
        val wrong = host.putJson(JSONObject().put("schema_id", "whisperbook.fixture").put("schema_version", 1))
        val forged = JSONObject(wrong.toString()).put("schema_id", "whisperbook.reading_book")
        var attempts = 0
        repeat(2) {
            assertTrue("A verified digest with the wrong artifact envelope must fail", runCatching {
                SharedReadingView.resolve(forged) { attempts++; load(forged) }
            }.isFailure)
        }
        assertEquals("Failed loads must never publish a shared view", 2, attempts)
    }
}
