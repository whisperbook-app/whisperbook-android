package com.whisperbook.modular

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Long books prepared one listening session at a time, on a device. The book is generated here
 * from a small synthetic vocabulary: no user text, no download. Opt-in, because it imports a book
 * of several hours of estimated listening into the app's library and leaves it open.
 */
@RunWith(AndroidJUnit4::class)
class ListeningSessionAcceptanceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun foreground() {
        InstrumentationRegistry.getInstrumentation().startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }

    /**
     * Imports a synthetic book with Cast off (the rules path). Arguments: `chapters` (24), `words`
     * per chapter (1500: 24 × 1,500 words is 240 estimated minutes), and `policy`, a JSON object a
     * debug build reads as its listening-session policy (absent: the defaults).
     */
    @Test
    fun syntheticLongBookImportsOneListeningSession() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue("Opt in with -e run_listening_session_import true", args.getString("run_listening_session_import") == "true")
        val chapters = args.getString("chapters", "24").toInt()
        val words = args.getString("words", "1500").toInt()
        val host = NativeComposition(context)
        val debugPolicy = File(host.home, "debug-listening-session.json")
        val policyArg = args.getString("policy")
        if (policyArg != null) NativeComposition.atomic(debugPolicy, JSONObject(policyArg).toString().toByteArray())
        else debugPolicy.delete()
        val selection = File(host.home, "models/selection.json")
        val savedSelection = selection.takeIf { it.exists() }?.readBytes()
        try {
            ModelPacks(context).select("cast", false)
            foreground()
            val text = SyntheticBook.text(chapters, words)
            val started = SystemClock.elapsedRealtime()
            val book =
                withTimeout(args.getString("import_timeout_ms", "1800000").toLong()) {
                    host.importOnWorker("Synthetic long book ${UUID.randomUUID()}", text.toByteArray(), "text/plain", "en")
                }
            val seconds = (SystemClock.elapsedRealtime() - started) / 1000.0
            val lengths = SessionPlanner.chapterLengths(book.getJSONObject("reading"))
            val policy = SessionPlanner.policy(host)
            val expected = ListeningSession.defaultSelection(lengths, null, policy)
            val head = host.windowHead(book.getString("id"))
            val selected =
                if (head.getString("chapter_selection_mode") == "explicit")
                    host.windowItems(head, "chapters").filter { it.getBoolean("selected") }.map { it.getString("chapter_id") }.toList()
                else null
            val planned = ReaderLibrary.objects(book.getJSONArray("chapter_plans")).map { it.getString("chapter_id") }
            val pending = (0 until book.getJSONArray("pending_chapters").length()).map { book.getJSONArray("pending_chapters").getString(it) }
            // The title line may stand as its own front chapter.
            assertTrue("Chapters found: ${lengths.size}", lengths.size in chapters..chapters + 1)
            assertEquals(expected, selected)
            if (expected != null) {
                assertEquals("Only the chosen chapters are attributed during import", expected, planned)
                assertEquals(lengths.map { it.id } - expected.toSet(), pending)
            } else assertEquals(lengths.map { it.id }, planned)
            val minutes = lengths.sumOf { it.words } / policy.wordsPerMinute.toDouble()
            val chosenMinutes = expected?.let { ids -> lengths.filter { it.id in ids }.sumOf { it.words } / policy.wordsPerMinute.toDouble() }
            val result =
                JSONObject()
                    .put("book_id", book.getString("id"))
                    .put("import_seconds", seconds)
                    .put("chapters", lengths.size)
                    .put("estimated_minutes", minutes)
                    .put("long", expected != null)
                    .put("selected", selected?.let { JSONArray(it) } ?: JSONObject.NULL)
                    .put("selected_minutes", chosenMinutes ?: JSONObject.NULL)
                    .put("attributed", planned.size)
                    .put("policy", policyArg ?: "default")
            NativeComposition.atomic(File(context.filesDir, "verification/listening-session-import.json"), result.toString().toByteArray())
            println("LISTENING_SESSION_IMPORT $result")
        } finally {
            savedSelection?.let { NativeComposition.atomic(selection, it) } ?: selection.delete()
        }
    }

    /** Read-only: each chapter of the open book, whether it is chosen, how far it is planned and voiced. */
    @Test
    fun reportOpenBookChapters() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue("Opt in with -e run_listening_session_report true", args.getString("run_listening_session_report") == "true")
        val host = NativeComposition(context)
        val id = host.currentBookId()
        assertNotNull("Open a book first", id)
        val head = host.windowHead(id!!)
        val rows = JSONArray()
        for (row in host.windowItems(head, "chapters")) {
            val coverage = row.getJSONObject("coverage")
            rows.put(
                JSONObject()
                    .put("chapter_id", row.getString("chapter_id"))
                    .put("selected", row.getBoolean("selected"))
                    .put("accepted_through", coverage.optLong("accepted_through"))
                    .put("complete", coverage.optBoolean("complete"))
                    .put("ready", row.optBoolean("ready"))
            )
        }
        val report =
            JSONObject()
                .put("book_id", id)
                .put("mode", head.optString("chapter_selection_mode"))
                .put("script_mode", head.optString("script_mode"))
                .put("chapters", rows)
                .put("offer", File(host.home, "sessions/$id.json").takeIf { it.isFile }?.readText()?.let { JSONObject(it) } ?: JSONObject.NULL)
        NativeComposition.atomic(File(context.filesDir, "verification/listening-session-chapters.json"), report.toString().toByteArray())
        println("LISTENING_SESSION_CHAPTERS $report")
        assertTrue(rows.length() > 0)
    }
}

/** A deterministic synthetic book: chapter headings, narration and quoted dialogue, no real text. */
internal object SyntheticBook {
    private val names = listOf("Mara", "Tobin", "Elsa", "Rhun")
    private val subjects = listOf("The lamp", "A gull", "The ferry", "Her brother", "The old map", "Rain", "The bell", "A stranger")
    private val verbs = listOf("crossed", "waited by", "turned toward", "followed", "watched", "left", "reached", "circled")
    private val objects = listOf("the harbour", "the narrow stair", "the window", "the market", "the far shore", "the gate", "the lantern room", "the quiet road")
    private val tails = listOf("before the tide", "without a word", "in the grey light", "as the wind rose", "once more", "at last", "for a long while", "after supper")

    fun text(chapters: Int, wordsPerChapter: Int): String {
        var seed = 17L
        fun next(n: Int): Int {
            seed = (seed * 1103515245 + 12345) and 0x7fffffff
            return (seed % n).toInt()
        }
        val out = StringBuilder("The Harbour Lights\n\n")
        for (chapter in 1..chapters) {
            out.append("Chapter ").append(chapter).append("\n\n")
            var words = 0
            var paragraph = StringBuilder()
            var sentences = 0
            while (words < wordsPerChapter) {
                val sentence =
                    if (next(4) == 0) {
                        val who = names[next(names.size)]
                        "‘${subjects[next(subjects.size)]} ${verbs[next(verbs.size)]} ${objects[next(objects.size)]},’ $who said."
                    } else "${subjects[next(subjects.size)]} ${verbs[next(verbs.size)]} ${objects[next(objects.size)]} ${tails[next(tails.size)]}."
                paragraph.append(sentence).append(' ')
                words += sentence.split(' ').size
                sentences++
                if (sentences % 5 == 0) {
                    out.append(paragraph.toString().trim()).append("\n\n")
                    paragraph = StringBuilder()
                }
            }
            if (paragraph.isNotEmpty()) out.append(paragraph.toString().trim()).append("\n\n")
        }
        return out.toString()
    }
}
