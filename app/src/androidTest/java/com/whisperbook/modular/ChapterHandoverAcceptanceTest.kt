package com.whisperbook.modular

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChapterHandoverAcceptanceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun pid(worker: String): Int? =
        context.getSystemService(ActivityManager::class.java).runningAppProcesses.orEmpty()
            .firstOrNull { it.processName == "${context.packageName}:$worker" }?.pid

    /**
     * The preparation worker waits in its process while the import worker attributes the next chapter, then
     * prepares that chapter there: it used to exit and be started again, with its voices loaded again and every
     * per-process cache empty (whisperbook-speaker-model, phase 4, step 5). Needs the measured long book, whose
     * later chapters are attributed only when they are reached.
     */
    @Test
    fun theWorkerWaitsInItsProcessWhileTheNextChapterIsAttributed() = runBlocking {
        assumeTrue("Private measurement requires explicit opt-in", InstrumentationRegistry.getArguments().getString("run_private_large_pdf") == "true")
        val host = NativeComposition(context)
        val reference = File(context.filesDir, "verification/large-import-result.json")
        assertTrue("A successful explicit large-book import is required first", reference.isFile)
        val id = JSONObject(reference.readText()).getString("book_id")
        if (host.currentBookId() != id) host.openBook(id)
        val book = host.current()!!
        val planned = ReaderLibrary.objects(book.getJSONArray("chapter_plans")).map { it.getString("chapter_id") }.toSet()
        val order = ReaderLibrary.objects(book.getJSONObject("reading").getJSONArray("chapters")).map { it.getString("chapter_id") }
        val target = order.firstOrNull { it !in planned } ?: error("Every chapter of the measured book is already attributed")
        host.prioritizeChapter(id, target)
        InstrumentationRegistry.getInstrumentation().startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        androidx.core.content.ContextCompat.startForegroundService(
            context,
            Intent(context, PreparationService::class.java).putExtra("book_id", id),
        )
        try {
            withTimeout(15 * 60_000L) {
                var preparation: Int? = null
                var importSeen = false
                while (true) {
                    if (preparation == null) preparation = pid("preparation")
                    if (pid("import") != null) {
                        importSeen = true
                        assertEquals("The preparation worker stays while the chapter is attributed", preparation, pid("preparation"))
                    }
                    val nowPlanned = ReaderLibrary.objects(host.current()!!.getJSONArray("chapter_plans")).any { it.getString("chapter_id") == target }
                    // What the listener waits for at the boundary: the chapter's first passage read aloud. The
                    // worker writes the book while it is read here, page by page: a read that saw it change between
                    // pages is read again on the next turn.
                    val covered = nowPlanned && try {
                        host.windowItems(host.windowHead(id), "utterances", target)
                            .firstOrNull { it.getJSONObject("utterance").optBoolean("included", true) }
                            ?.getJSONObject("utterance")?.optJSONObject("adopted_take") != null
                    } catch (_: WindowReader.RevisionChanged) {
                        false
                    }
                    if (covered) break
                    delay(250)
                }
                assertTrue("The chapter went through the import worker", importSeen)
                assertNotNull(preparation)
                assertEquals("The chapter is prepared in the same process", preparation, pid("preparation"))
            }
        } finally {
            context.stopService(Intent(context, PreparationService::class.java))
            ChapterPipeline.awaitExit(context, "preparation")
        }
    }
}
