package com.whisperbook.modular

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 1.5.33: two copies of the same book, imported as the owner's test copies were, and one deleted
 * for good, with the real Conductor (1.4.6), Document and structural Cast; no speech. The other
 * copy reads back whole and keeps every object it names; the deleted one is gone from the Conductor
 * and what only it used is swept. The sweep runs over this device's whole store: an object nothing
 * names and older than the grace period is deleted, whoever left it.
 */
@RunWith(AndroidJUnit4::class)
class BookDeletionAcceptanceTest {
    @Test(timeout = 300_000)
    fun deletingOneOfTwoCopiesKeepsTheOtherWholeAndForgetsTheFirst() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val host = NativeComposition(context)
        val pending = File(host.home, "pending-import.json")
        val preserved =
            listOf(File(host.home, "models/selection.json"), host.bookFile, pending).associateWith {
                it.takeIf(File::exists)?.readBytes()
            }
        val objects = File(host.store, "objects")
        val started = System.currentTimeMillis() - 1_000
        val ids = mutableListOf<String>()
        try {
            assertTrue(host.supportsFeature(LibraryDeletion.CONDUCTOR_FEATURE))
            val packs = ModelPacks(context)
            packs.select("voice", false)
            packs.select("voice-fr", false)
            packs.select("cast", false)
            val text =
                (0 until 12).joinToString("\n\n") {
                    "The keeper of lamp $it walks the harbour wall at dusk."
                }
            // The same file twice: a new import of it gets a new id, and the same objects.
            repeat(2) {
                pending.delete()
                ids += host.importText("Deletion copy.txt", text, "en").getString("id")
            }
            val (first, second) = ids
            assertTrue(first != second)
            assertEquals(
                NativeComposition.canonical(host.savedBook(first).getJSONObject("reading_ref")),
                NativeComposition.canonical(host.savedBook(second).getJSONObject("reading_ref")),
            )
            // What the two copies wrote is aged past the grace period, so the sweep may take it.
            objects
                .listFiles()
                .orEmpty()
                .filter { it.lastModified() >= started }
                .forEach { it.setLastModified(started - 2 * LibraryDeletion.GRACE_MS) }
            val namedBefore = digests(host).filter { File(objects, it).exists() }.toSet()
            val secondHead = host.windowHead(second)
            val secondNames = closure(host, second)
            val modelObjects =
                ModelPacks.MODULES.flatMap { packs.refs(it) }
                    .map { it.getString("sha256") }
                    .filter { File(objects, it).exists() }

            // Everything any other book or Conductor row names now, which must all survive.
            val otherBooks =
                File(host.home, "books").listFiles().orEmpty().filter {
                    it.extension == "json" && it.nameWithoutExtension != first
                }
            val namedByOthers =
                otherBooks.flatMap { closure(host, it.nameWithoutExtension) }.toSet() + namedBefore

            // Which other books the Conductor can read now (head reads and checks each reading).
            val readableBefore =
                otherBooks.map { it.nameWithoutExtension }.filter { readable(host, it) }
            val sweep = host.deleteBook(first)

            // The first copy is gone: its record, its Conductor rows.
            assertFalse(sweep.deferred)
            assertFalse(File(host.home, "books/$first.json").exists())
            assertTrue(
                host.bookSummaries(includeArchived = true).none { it.getString("id") == first }
            )
            val missing = runCatching { host.windowHead(first) }.exceptionOrNull()
            assertTrue("$missing", missing?.message.orEmpty().contains("book_not_found"))
            // The second reads back as before and keeps every object it names.
            assertEquals(
                NativeComposition.canonical(secondHead),
                NativeComposition.canonical(host.windowHead(second)),
            )
            assertTrue(host.savedBook(second).has("reading_ref"))
            secondNames.forEach { assertTrue(it, File(objects, it).exists()) }
            modelObjects.forEach { assertTrue(it, File(objects, it).exists()) }
            // Exact copies share every object: nothing is named by the first alone.
            val onlyFirst = namedBefore - digests(host) - secondNames
            onlyFirst.forEach { assertFalse(it, File(objects, it).exists()) }
            // Nothing that another book or a remaining row names was swept.
            (namedByOthers - onlyFirst).forEach { assertTrue(it, File(objects, it).exists()) }
            // Every other book the Conductor could read, it still reads.
            readableBefore.forEach { assertTrue(it, readable(host, it)) }

            // A different book: what it alone names is swept, and nothing else that is named.
            pending.delete()
            val third =
                host
                    .importText("Deletion other.txt", text.replace("lamp", "lantern"), "en")
                    .getString("id")
            ids += third
            objects
                .listFiles()
                .orEmpty()
                .filter { it.lastModified() >= started }
                .forEach { it.setLastModified(started - 2 * LibraryDeletion.GRACE_MS) }
            val beforeThird = digests(host).filter { File(objects, it).exists() }.toSet()
            val thirdNames = closure(host, third)
            val othersNow =
                File(host.home, "books")
                    .listFiles()
                    .orEmpty()
                    .filter { it.extension == "json" && it.nameWithoutExtension != third }
                    .flatMap { closure(host, it.nameWithoutExtension) }
                    .toSet()
            val thirdSweep = host.deleteBook(third)
            val afterThird = digests(host)
            val onlyThird = (thirdNames + beforeThird) - afterThird - othersNow
            assertTrue(onlyThird.isNotEmpty())
            onlyThird.forEach { assertFalse(it, File(objects, it).exists()) }
            (othersNow + afterThird.filter { it in beforeThird }).forEach {
                assertTrue(it, File(objects, it).exists())
            }
            assertTrue(thirdSweep.deleted >= onlyThird.size)
            println(
                "BOOK_DELETION_THIRD deleted=${thirdSweep.deleted} freed_bytes=${thirdSweep.freedBytes} only_third=${onlyThird.size}"
            )
            println(
                "BOOK_DELETION readable_books=${readableBefore.size}/${otherBooks.size} deleted=${sweep.deleted} freed_bytes=${sweep.freedBytes} marked=${sweep.marked} only_first=${onlyFirst.size} kept_recent=${sweep.keptRecent}"
            )
        } finally {
            ids.forEach { id -> runCatching { host.deleteBook(id) } }
            preserved.forEach { (file, bytes) ->
                if (bytes == null) file.delete() else NativeComposition.atomic(file, bytes)
            }
        }
    }

    /**
     * Opt-in, for a device run the owner approved: deletes, through the app's own delete, the
     * archived books whose ids start with the comma-separated prefixes of
     * `delete_archived_prefixes`. Only archived books, never the open one, one book per prefix.
     * Every other book the Conductor read before, it must still read, and every object another book
     * or a remaining Conductor row named must still be there. Writes what it did to
     * `files/verification/delete-archived-result.json`.
     */
    @Test(timeout = 3_600_000)
    fun deleteExplicitArchivedBooks() {
        val prefixes = InstrumentationRegistry.getArguments().getString("delete_archived_prefixes")
        assumeTrue("Deleting books on a device requires explicit opt-in", !prefixes.isNullOrBlank())
        val context = ApplicationProvider.getApplicationContext<Context>()
        val host = NativeComposition(context)
        val objects = File(host.store, "objects")
        val summaries = host.bookSummaries(includeArchived = true)
        val targets =
            prefixes!!
                .split(",")
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .map { prefix ->
                    val matches = summaries.filter { it.getString("id").startsWith(prefix) }
                    assertEquals("one book for $prefix", 1, matches.size)
                    assertTrue(
                        "only an archived book: $prefix",
                        matches.single().getBoolean("archived"),
                    )
                    matches.single().getString("id")
                }
        assertFalse(host.currentBookId() in targets)
        val others = summaries.map { it.getString("id") }.filter { it !in targets }
        fun storeBytes() = objects.listFiles().orEmpty().sumOf { it.length() }
        val countBefore = objects.list().orEmpty().size
        val bytesBefore = storeBytes()
        val readableBefore = others.filter { readable(host, it) }
        val namedBefore = digests(host).filter { File(objects, it).exists() }.toSet()
        val othersNamed = others.flatMap { closure(host, it) }.toSet()
        val started = System.currentTimeMillis()
        val sweeps =
            targets.map { id ->
                val began = System.currentTimeMillis()
                val sweep = host.deleteBook(id)
                JSONObject()
                    .put("book_id", id)
                    .put("ms", System.currentTimeMillis() - began)
                    .put("deferred", sweep.deferred)
                    .put("deleted", sweep.deleted)
                    .put("freed_bytes", sweep.freedBytes)
                    .put("marked", sweep.marked)
                    .put("kept_recent", sweep.keptRecent)
            }
        val elapsed = System.currentTimeMillis() - started
        targets.forEach { id ->
            assertFalse(id, File(host.home, "books/$id.json").exists())
            assertTrue(
                id,
                runCatching { host.windowHead(id) }
                    .exceptionOrNull()
                    ?.message
                    .orEmpty()
                    .contains("book_not_found"),
            )
        }
        assertTrue(sweeps.none { it.getBoolean("deferred") })
        val stillReadable = readableBefore.filter { readable(host, it) }
        assertEquals(readableBefore, stillReadable)
        val namedAfter = digests(host)
        val missing =
            (othersNamed + namedAfter.filter { it in namedBefore }).filter {
                !File(objects, it).exists()
            }
        assertEquals(emptyList<String>(), missing)
        val result =
            JSONObject()
                .put("targets", JSONArray(targets))
                .put("others", JSONArray(others))
                .put("readable_before", JSONArray(readableBefore))
                .put("readable_after", JSONArray(stillReadable))
                .put("objects_before", countBefore)
                .put("objects_after", objects.list().orEmpty().size)
                .put("store_bytes_before", bytesBefore)
                .put("store_bytes_after", storeBytes())
                .put("elapsed_ms", elapsed)
                .put("sweeps", JSONArray(sweeps))
        NativeComposition.atomic(
            File(context.filesDir, "verification/delete-archived-result.json"),
            result.toString().toByteArray(),
        )
        println("DELETE_ARCHIVED $result")
    }

    /** The Conductor reads [id]'s head, which loads and checks its reading from the store. */
    private fun readable(host: NativeComposition, id: String): Boolean =
        runCatching { host.windowHead(id) }.isSuccess

    /** Every digest the Conductor's rows name, through the app's own request. */
    private fun digests(host: NativeComposition): Set<String> = host.deletionDigests()

    /** What [id] names through its record and the JSON objects it reaches. */
    private fun closure(host: NativeComposition, id: String): Set<String> {
        val marks = HashSet<String>()
        LibraryDeletion.digestsInJson(File(host.home, "books/$id.json"), marks)
        val queue = ArrayDeque(marks)
        while (queue.isNotEmpty()) {
            val found = HashSet<String>()
            LibraryDeletion.digestsInJson(File(host.store, "objects/${queue.removeFirst()}"), found)
            found.forEach { if (marks.add(it)) queue.addLast(it) }
        }
        // Only the digests that are objects here: a record also holds other digests.
        return marks.filter { File(host.store, "objects/$it").exists() }.toSet()
    }
}
