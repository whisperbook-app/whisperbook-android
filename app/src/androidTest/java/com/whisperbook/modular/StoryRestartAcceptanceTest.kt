package com.whisperbook.modular

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * ADR 0021 (Q6): restarting a story rebuilds it from its own source under the same id and replays
 * the listener's decisions; all its audio is made again. Local to local here, with the real
 * Conductor, Document, rules Cast and this device's speech; no server.
 */
@RunWith(AndroidJUnit4::class)
class StoryRestartAcceptanceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun snapshot(host: NativeComposition, id: String) =
        host.observeForUi(id).getJSONObject("snapshot")

    /** Runs preparation for [id] until [done] holds, then stops it. */
    private fun prepareUntil(
        host: NativeComposition,
        id: String,
        what: String,
        done: () -> Boolean,
    ) {
        File(host.home, "preparation.json").delete()
        androidx.core.content.ContextCompat.startForegroundService(
            context,
            Intent(context, PreparationService::class.java).putExtra("book_id", id),
        )
        try {
            val deadline = System.currentTimeMillis() + 240_000
            while (!done()) {
                val status =
                    runCatching { JSONObject(File(host.home, "preparation.json").readText()) }
                        .getOrDefault(JSONObject())
                assertNotEquals(
                    "Preparation failed: ${status.optString("message")}",
                    "error",
                    status.optString("state"),
                )
                assertTrue(
                    "Preparation did not reach: $what",
                    System.currentTimeMillis() < deadline,
                )
                Thread.sleep(250)
            }
        } finally {
            context.stopService(Intent(context, PreparationService::class.java))
            runBlocking { ChapterPipeline.awaitExit(context, "preparation") }
        }
    }

    private fun utterances(host: NativeComposition, id: String) =
        ReaderLibrary.objects(snapshot(host, id).getJSONArray("utterances")).filter {
            it.optBoolean("included", true)
        }

    private fun correction(
        host: NativeComposition,
        book: JSONObject,
        target: JSONObject,
        kind: String,
        value: String,
    ) =
        JSONObject()
            .put("correction_id", UUID.randomUUID().toString())
            .put("logical_target_id", target.getString("logical_utterance_id"))
            .put("kind", kind)
            .put("value", value)
            .put("made_at", Instant.now().toString())
            .put(
                "anchor",
                ReaderLibrary.anchor(host, book, snapshot(host, book.getString("id")), target),
            )

    @Test(timeout = 900_000)
    fun aRestartedStoryKeepsTheListenersDecisionsAndRemakesItsAudio() {
        val host = NativeComposition(context)
        val pending = File(host.home, "pending-import.json")
        val preserved =
            listOf(File(host.home, "models/selection.json"), host.bookFile, pending).associateWith {
                it.takeIf(File::exists)?.readBytes()
            }
        var id: String? = null
        try {
            val packs = ModelPacks(context)
            packs.select("voice", false)
            packs.select("voice-fr", false)
            packs.select("cast", false)
            val text =
                (1..2).joinToString("\n\n") { chapter ->
                    "CHAPTER $chapter\n\n" +
                        (1..4).joinToString("\n\n") {
                            // Two sentences of one speaker: one passage per paragraph.
                            "The keeper of lamp $chapter.$it walks the harbour wall at dusk. He carries the key home."
                        }
                }
            pending.delete()
            val book = host.importText("Restart story.txt", text, "en")
            val bookId = book.getString("id")
            id = bookId
            host.openBook(bookId)
            prepareUntil(host, bookId, "planned with a take") {
                utterances(host, bookId).any { it.optJSONObject("adopted_take") != null }
            }

            // The listener's decisions on the first book.
            val lines = utterances(host, bookId)
            assertTrue("${lines.size}", lines.size >= 4)
            // Every paragraph's two sentences are one line: the restart below replays onto passages.
            val lineText = { line: JSONObject -> line.optString("original_text").ifEmpty { line.optString("text") } }
            val passages = lines.filter { lineText(it).contains("He carries the key home.") }
            assertTrue("${lines.map(lineText)}", passages.size >= 4 && passages.all { lineText(it).contains("walks the harbour wall") })
            val (changed, leftOut, position) = Triple(lines[1], lines[2], lines[3])
            val saved = host.savedBook(bookId)
            host.command(
                bookId,
                "correct",
                JSONObject()
                    .put(
                        "correction",
                        correction(
                            host,
                            saved,
                            changed,
                            "text",
                            "The keeper walks the long wall at dusk.",
                        ),
                    ),
            )
            host.command(
                bookId,
                "correct",
                JSONObject()
                    .put("correction", correction(host, saved, leftOut, "inclusion", "false")),
            )
            val chapters =
                ReaderLibrary.objects(saved.getJSONObject("reading").getJSONArray("chapters")).map {
                    it.getString("chapter_id")
                }
            host.command(
                bookId,
                "set_chapter_selection",
                JSONObject().put("chapter_ids", JSONArray(chapters)),
            )
            host.command(
                bookId,
                "set_listening_position",
                JSONObject()
                    .put("logical_utterance_id", position.getString("logical_utterance_id"))
                    .put("sample_frame", 0),
            )
            // The narrator's voice, chosen explicitly (the voice this device prepared with).
            val narrator = host.savedBook(bookId).optString("voice")
            assertTrue("Preparation recorded no voice", narrator.isNotEmpty())
            host.command(
                bookId,
                "set_voice",
                JSONObject().put("logical_character_id", "narrator").put("voice_id", narrator),
            )
            assertEquals(
                narrator,
                snapshot(host, bookId)
                    .getJSONObject("characters")
                    .getJSONObject("narrator")
                    .optString("voice_id"),
            )
            assertTrue(utterances(host, bookId).any { it.optJSONObject("adopted_take") != null })

            // Restart, local to local.
            val restart = StoryRestart(host)
            val rebuilt = restart.restart(bookId, StageRoute.LOCAL)
            assertEquals(bookId, rebuilt.getString("id"))
            assertFalse(host.savedBook(bookId).has("route"))
            val after = snapshot(host, bookId)
            // The Conductor book is new: none of the old audio is there.
            assertTrue(
                ReaderLibrary.objects(after.getJSONArray("utterances")).none {
                    it.optJSONObject("adopted_take") != null
                }
            )
            val active =
                ReaderLibrary.objects(after.getJSONArray("corrections")).filter {
                    it.optBoolean("active", true)
                }
            assertEquals(
                setOf("text" to "The keeper walks the long wall at dusk.", "inclusion" to "false"),
                active
                    .map {
                        it.getJSONObject("correction").let { c ->
                            c.getString("kind") to c.getString("value")
                        }
                    }
                    .toSet(),
            )
            active.forEach {
                assertEquals("$it", "attached", it.getJSONObject("placement").getString("status"))
            }
            assertEquals(
                JSONArray(chapters).toString(),
                after.optJSONArray("chapter_selection")?.toString(),
            )
            assertEquals("after_planning", restart.pending(bookId)?.getString("phase"))

            // Once planned, the position and the narrator's voice are back, and the restart ends.
            prepareUntil(host, bookId, "the restart's last replay") {
                restart.pending(bookId) == null
            }
            val planned = snapshot(host, bookId)
            assertEquals(
                position.getString("logical_utterance_id"),
                planned.getJSONObject("playback").optString("logical_utterance_id"),
            )
            assertEquals(
                narrator,
                planned.getJSONObject("characters").getJSONObject("narrator").optString("voice_id"),
            )
            val leftOutNow =
                ReaderLibrary.objects(planned.getJSONArray("utterances")).first {
                    it.getString("logical_utterance_id") ==
                        leftOut.getString("logical_utterance_id")
                }
            assertFalse(leftOutNow.optBoolean("included", true))
            assertNull(restart.pending(bookId))
            println(
                "STORY_RESTART book=$bookId corrections=${active.size} chapters=${chapters.size}"
            )
        } finally {
            id?.let { runCatching { host.deleteBook(it) } }
            preserved.forEach { (file, bytes) ->
                if (bytes == null) file.delete() else NativeComposition.atomic(file, bytes)
            }
        }
    }
}
