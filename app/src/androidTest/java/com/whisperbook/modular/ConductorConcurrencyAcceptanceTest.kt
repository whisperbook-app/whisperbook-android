package com.whisperbook.modular

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ConductorConcurrencyAcceptanceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun separateHostsCanObserveTheExplicitLargeBookWithoutDeadlock() = runBlocking {
        assumeTrue("Private measurement requires explicit opt-in", InstrumentationRegistry.getArguments().getString("run_private_large_pdf") == "true")
        withTimeout(120_000) {
            val metadata = JSONObject(File(context.filesDir, "verification/large-import-result.json").readText())
            val id = metadata.getString("book_id")
            val initialHost = NativeComposition(context)
            assertEquals(id, initialHost.currentBookId())
            val baseReading = initialHost.current()!!.getJSONObject("reading")
            val ready = CountDownLatch(3)
            val start = CountDownLatch(1)
            val queries = (0 until 3).map { index ->
                async(Dispatchers.IO) {
                    val host = NativeComposition(context)
                    ready.countDown()
                    assertTrue("Concurrent query start gate must open", start.await(15, TimeUnit.SECONDS))
                    val began = android.os.SystemClock.elapsedRealtime()
                    val snapshot = host.observeForUi(id).getJSONObject("snapshot")
                    assertTrue("Separate hosts must share the active verified base reading", baseReading === snapshot.getJSONObject("reading"))
                    // Return only scalar results, so this fixture does not retain three reading DOMs.
                    JSONObject().put("index", index)
                        .put("elapsed_ms", android.os.SystemClock.elapsedRealtime() - began)
                        .put("revision", snapshot.getLong("revision"))
                        .put("reading_sha256", snapshot.getJSONObject("reading_book").getString("sha256"))
                        .put("blocks", snapshot.getJSONObject("reading").getJSONArray("blocks").length())
                        .put("native_allocated_bytes", android.os.Debug.getNativeHeapAllocatedSize())
                        .put("java_used_bytes", Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory())
                        .also { println("CONDUCTOR_CONCURRENT query=$index elapsed_ms=${it.getLong("elapsed_ms")} blocks=${it.getInt("blocks")} native_bytes=${it.getLong("native_allocated_bytes")}") }
                }
            }
            try {
                assertTrue("All separate hosts must reach the start gate", ready.await(15, TimeUnit.SECONDS))
            } finally { start.countDown() }
            val results = queries.awaitAll()
            assertTrue("Read-only concurrent queries must agree on revision", results.all { it.getLong("revision") == results.first().getLong("revision") })
            assertTrue("All queries must retain the same immutable reading identity", results.all { it.getString("reading_sha256") == results.first().getString("reading_sha256") })
            NativeComposition.atomic(File(context.filesDir, "verification/conductor-concurrency-result.json"),
                JSONObject().put("book_id", id).put("queries", JSONArray(results)).toString().toByteArray())
        }
    }

    @Test
    fun librarySummariesExcludeReadingTreesAndFullBookAccessRemainsAvailable() {
        val host = NativeComposition(context)
        val id = UUID.randomUUID().toString()
        val file = File(host.home, "books/$id.json")
        val archived = File(host.home, "books/$id.archived")
        try {
            NativeComposition.atomic(file, """{"id":"$id","name":"Summary fixture","language":"en","opened_at":1,"reading":{"blocks":[{"block_id":"b","text":"A complete private reading row.","role":"paragraph"}],"chapters":[]},"grants":[],"script":{"utterances":[]}}""".toByteArray())
            val summary = host.bookSummaries().single { it.getString("id") == id }
            assertEquals("android.book-summary.v1", summary.getString("view_type"))
            assertFalse(summary.has("reading"))
            assertFalse(summary.has("grants"))
            assertFalse(summary.has("script"))
            val full = host.savedBook(id)
            assertTrue(full.has("reading"))
            assertTrue(full.has("grants"))
            archived.createNewFile()
            assertFalse(host.bookSummaries().any { it.getString("id") == id })
            assertTrue(host.bookSummaries(includeArchived = true).single { it.getString("id") == id }.getBoolean("archived"))
        } finally { archived.delete(); file.delete() }
    }
}
