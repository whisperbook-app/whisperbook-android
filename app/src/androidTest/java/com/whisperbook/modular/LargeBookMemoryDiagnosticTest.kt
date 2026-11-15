package com.whisperbook.modular

import android.content.Context
import android.os.Debug
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Explicit private measurement only: no activity launch, synthesis, source text or model bytes. */
@RunWith(AndroidJUnit4::class)
class LargeBookMemoryDiagnosticTest {
    @Test
    fun diagnoseCurrentObservationPassagesAndLibraryWithoutForeground() {
        assumeTrue("Private measurement requires explicit opt-in",
            InstrumentationRegistry.getArguments().getString("run_private_large_pdf") == "true")
        val context = ApplicationProvider.getApplicationContext<Context>()
        val host = NativeComposition(context)
        val imported = File(context.filesDir, "verification/large-import-result.json")
        assertTrue("A successful explicit import measurement is required first", imported.isFile)
        val expectedId = JSONObject(imported.readText()).getString("book_id")
        assertEquals("Current book must match the successful measurement", expectedId, host.currentBookId())
        val output = File(context.filesDir, "verification/large-memory-diagnostic.json")
        val records = JSONArray()
        val counts = JSONObject()
        val started = SystemClock.elapsedRealtime()

        fun record(phase: String) {
            val runtime = Runtime.getRuntime()
            val status = runCatching { File("/proc/self/status").readLines() }.getOrDefault(emptyList())
            fun kiloBytes(field: String): Long = status.firstOrNull { it.startsWith("$field:") }
                ?.substringAfter(':')?.trim()?.substringBefore(' ')?.toLongOrNull() ?: -1
            val sample = JSONObject()
                .put("phase", phase).put("elapsed_ms", SystemClock.elapsedRealtime() - started)
                .put("pid", android.os.Process.myPid())
                .put("java_used_bytes", runtime.totalMemory() - runtime.freeMemory())
                .put("java_limit_bytes", runtime.maxMemory())
                .put("native_allocated_bytes", Debug.getNativeHeapAllocatedSize())
                .put("native_heap_bytes", Debug.getNativeHeapSize())
                .put("rss_kib", kiloBytes("VmRSS")).put("peak_rss_kib", kiloBytes("VmHWM"))
                .put("pss_kib", Debug.getPss())
            counts.keys().forEach { key -> sample.put(key, counts.get(key)) }
            records.put(sample)
            NativeComposition.atomic(output, JSONObject().put("book_id", expectedId).put("samples", records).toString().toByteArray())
            println("LARGE_MEMORY phase=$phase java_bytes=${sample.getLong("java_used_bytes")} native_bytes=${sample.getLong("native_allocated_bytes")} rss_kib=${sample.getLong("rss_kib")} blocks=${counts.optInt("blocks")} utterances=${counts.optInt("utterances")}")
        }

        fun snapshotCounts(snapshot: JSONObject) {
            counts.put("blocks", snapshot.optJSONObject("reading")?.optJSONArray("blocks")?.length() ?: 0)
            counts.put("utterances", snapshot.optJSONArray("utterances")?.length() ?: 0)
            counts.put("script_refs", snapshot.optJSONObject("script_refs")?.length() ?: 0)
        }

        var phase = "current"
        try {
            record("before_current")
            val book = host.current() ?: error("No current measurement book")
            val blocks = book.getJSONObject("reading").getJSONArray("blocks")
            counts.put("blocks", blocks.length())
                .put("chapters", book.getJSONObject("reading").getJSONArray("chapters").length())
                .put("max_block_utf16_units", (0 until blocks.length()).maxOfOrNull { blocks.getJSONObject(it).getString("text").length } ?: 0)
            record("after_current")

            phase = "first_observation"
            record("before_first_observation")
            var snapshot = host.observeForUi(expectedId).getJSONObject("snapshot")
            snapshotCounts(snapshot)
            record("after_first_observation")

            phase = "second_observation"
            record("before_second_observation")
            snapshot = host.observeForUi(expectedId).getJSONObject("snapshot")
            snapshotCounts(snapshot)
            record("after_second_observation")

            phase = "reading_passages"
            record("before_reading_passages")
            val passages = ReaderLibrary.readingPassages(book, snapshot)
            counts.put("passages", passages.length())
            record("after_reading_passages")

            phase = "books"
            record("before_books")
            val books = host.books()
            counts.put("books", books.size)
            record("after_books")
            assertEquals("The measurement must leave the current book unchanged", expectedId, host.currentBookId())
        } catch (failure: Throwable) {
            // Report the boundary and class without propagating private JSON/parser excerpts.
            throw AssertionError("Large memory diagnostic failed at $phase (${failure.javaClass.simpleName})")
        }
    }
}
