package com.whisperbook.modular

import java.io.File
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Deleting a book for good (1.5.33): the book's own files and Conductor rows go, then the shared
 * store is swept of what nothing remaining names. The Conductor here is a fake that keeps, per
 * book, the digests its rows name, as `referenced_digests` reports them; the real one's
 * `forget_book` is tested in whisperbook-conductor (tests/forget_book.rs).
 */
class LibraryDeletionTest {
    @get:Rule val folder = TemporaryFolder()

    private val now = 1_800_000_000_000L
    private val old = now - 24 * 3_600_000L

    private class FakeHost(val library: Library) : LibraryDeletion.Host {
        var current: String? = null
        var preparing = false
        var otherWorker = false
        var preparationStops = true
        val calls = mutableListOf<String>()
        /** Per book, the digests its Conductor rows name. */
        val rows = mutableMapOf<String, MutableSet<String>>()
        var models = emptySet<String>()

        /** Makes every locked section fail, as a write that cannot finish does. */
        var lockedFails = false

        /** How many times the library lock was taken. */
        var locks = 0

        override fun <T> locked(action: () -> T): T {
            locks++
            if (lockedFails) throw java.io.IOException("no space left")
            return synchronized(this) { action() }
        }

        override fun currentBookId() = current

        override fun stopPreparation() {
            calls +=
                "stopPreparation, record " +
                    (if (library.record(current!!).exists()) "kept" else "gone")
            check(preparationStops) { "still stopping" }
            preparing = false
        }

        override fun stopImport() {
            calls += "stopImport"
        }

        override fun workersRunning() = preparing || otherWorker

        override fun forget(bookId: String) {
            calls += "forget $bookId"
            rows.remove(bookId)
        }

        override fun conductorDigests() = rows.values.flatten().toSet()

        override fun modelDigests() = models

        var outside = emptyList<File>()

        override fun outsideFiles() = outside

        /** The books the server was asked to forget, in order; [serverDown] makes each ask fail. */
        val remoteCalls = mutableListOf<String>()
        var serverDown = false

        /** The pairing id each book's route names; a book not in it never went to a server. */
        val routes = mutableMapOf<String, String>()
        /** The pairing id each ask carried. */
        val pairings = mutableListOf<String>()

        override fun remoteRoute(bookId: String) = routes[bookId]

        /** The import attempts that still run. */
        val running = mutableSetOf<String>()

        override fun attemptRunning(attempt: String) = attempt in running

        override fun forgetRemote(bookId: String, pairingId: String) {
            remoteCalls += bookId
            pairings += pairingId
            if (serverDown) throw java.io.IOException("The server did not answer")
        }
    }

    /** A library home on disk, with objects named by their digest and aged as asked. */
    private inner class Library {
        val home = folder.newFolder("library")
        val objects = File(home, "store/objects").apply { mkdirs() }

        fun record(id: String) = File(home, "books/$id.json")

        fun put(bytes: ByteArray, at: Long = old): String {
            val sha =
                MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
                    "%02x".format(it)
                }
            File(objects, sha).apply {
                writeBytes(bytes)
                setLastModified(at)
            }
            return sha
        }

        fun putJson(text: String, at: Long = old) = put(text.toByteArray(), at)

        fun ref(sha: String) =
            """{"schema_id":"whisperbook.x","schema_version":1,"sha256":"$sha","media_type":"application/json","byte_length":1}"""

        fun write(path: String, text: String) =
            File(home, path).apply {
                parentFile?.mkdirs()
                writeText(text)
            }

        fun exists(sha: String) = File(objects, sha).exists()

        /**
         * Every object a book needs, from its record and its Conductor rows, following JSON
         * objects: what playing it reads. Each must exist for the book to stay playable.
         */
        internal fun closure(id: String, host: FakeHost): Set<String> {
            val marks = HashSet<String>()
            LibraryDeletion.digestsInJson(record(id), marks)
            marks += host.rows[id].orEmpty()
            val queue = ArrayDeque(marks)
            while (queue.isNotEmpty()) {
                val found = HashSet<String>()
                LibraryDeletion.digestsInJson(File(objects, queue.removeFirst()), found)
                found.forEach { if (marks.add(it)) queue.addLast(it) }
            }
            return marks
        }
    }

    /** Two copies of the same book (same source, reading and voices), each with its own takes. */
    private class TwoCopies(
        val shared: List<String>,
        val firstOnly: List<String>,
        val secondOnly: List<String>,
    )

    private fun twoCopies(library: Library, host: FakeHost): TwoCopies {
        val source = library.put("%PDF-1.7 the same book".toByteArray())
        val snapshot =
            library.putJson(
                """{"schema_id":"whisperbook.source_snapshot","content":${library.ref(source)}}"""
            )
        val reading =
            library.putJson(
                """{"schema_id":"whisperbook.reading_book","source_snapshot":${library.ref(snapshot)},"blocks":[]}"""
            )
        val voices =
            library.putJson("""{"schema_id":"whisperbook.voice_library","voices":[{"name":"0"}]}""")
        val sharedAudio = library.put("RIFF same first line".toByteArray())
        val sharedTake =
            library.putJson(
                """{"schema_id":"whisperbook.take","audio":${library.ref(sharedAudio)}}"""
            )
        val takes =
            (1..2).map { copy ->
                val audio = library.put("RIFF copy $copy line two".toByteArray())
                listOf(
                    library.putJson(
                        """{"schema_id":"whisperbook.take","audio":${library.ref(audio)}}"""
                    ),
                    audio,
                )
            }
        for (copy in 1..2) {
            library.write(
                "books/copy-$copy.json",
                """{"id":"copy-$copy","name":"Amber.pdf","reading_ref":${library.ref(reading)},"voice_library":${library.ref(voices)}}""",
            )
            host.rows["copy-$copy"] =
                mutableSetOf(reading, snapshot, sharedTake, takes[copy - 1][0])
        }
        return TwoCopies(
            shared = listOf(source, snapshot, reading, voices, sharedAudio, sharedTake),
            firstOnly = takes[0],
            secondOnly = takes[1],
        )
    }

    @Test
    fun deletingOneOfTwoCopiesKeepsTheOtherCopyPlayable() {
        val library = Library()
        val host = FakeHost(library)
        val copies = twoCopies(library, host)
        library.write("books/copy-1.archived", "")
        library.write("sessions/copy-1.json", """{"book_id":"copy-1"}""")
        library.write("sessions/copy-2.json", """{"book_id":"copy-2"}""")
        library.write("imports/a1/status.json", """{"state":"ready","book_id":"copy-1"}""")
        library.write("imports/a1/source", "%PDF-1.7 the same book")
        library.write("imports/a2/status.json", """{"state":"ready","book_id":"copy-2"}""")
        val playable = library.closure("copy-2", host)
        assertTrue(playable.containsAll(copies.shared + copies.secondOnly))
        val firstOnlyBytes = copies.firstOnly.sumOf { File(library.objects, it).length() }

        val sweep = LibraryDeletion(library.home, host) { now }.delete("copy-1")

        assertFalse(sweep.deferred)
        assertEquals(listOf("forget copy-1"), host.calls)
        // The deleted copy's files are gone, and it is remembered as deleted.
        listOf("books/copy-1.json", "books/copy-1.archived", "sessions/copy-1.json", "imports/a1")
            .forEach { assertFalse(it, File(library.home, it).exists()) }
        assertTrue(LibraryDeletion(library.home, host).deleted("copy-1"))
        // The other copy keeps its record, its session, its import and every object it plays from.
        listOf("books/copy-2.json", "sessions/copy-2.json", "imports/a2/status.json").forEach {
            assertTrue(it, File(library.home, it).exists())
        }
        assertEquals(playable, library.closure("copy-2", host))
        playable.forEach { assertTrue(it, library.exists(it)) }
        // What only the deleted copy used is given back.
        copies.firstOnly.forEach { assertFalse(it, library.exists(it)) }
        assertEquals(copies.firstOnly.size, sweep.deleted)
        assertEquals(firstOnlyBytes, sweep.freedBytes)
        assertFalse(File(library.home, LibraryDeletion.SWEEP_PENDING).exists())
    }

    @Test
    fun modelObjectsSurvive() {
        val library = Library()
        val host = FakeHost(library)
        twoCopies(library, host)
        // A catalog's file, installed; a voice runtime's profile names its asset, which names
        // another.
        val weights = library.put(ByteArray(4096) { 7 })
        val tokens = library.put("binary tokens".toByteArray())
        val config = library.putJson("""{"tokens":"${tokens}"}""")
        host.models = setOf(weights)
        library.write("store/profiles/voice.json", """{"model_assets":[${library.ref(config)}]}""")
        library.write("models/selection.json", """{"voice":true}""")
        library.write("models/$weights.part", "a download in progress")
        val orphanOld = library.put("left by an import that failed".toByteArray())
        val orphanNew = library.put("written a minute ago".toByteArray(), at = now - 60_000)

        val deletion = LibraryDeletion(library.home, host) { now }
        deletion.delete("copy-1")
        val sweep = deletion.delete("copy-2")

        assertFalse(sweep.deferred)
        listOf(weights, config, tokens).forEach { assertTrue(it, library.exists(it)) }
        assertTrue(File(library.home, "models/$weights.part").exists())
        assertFalse(library.exists(orphanOld))
        // Within the grace period an object is kept, named or not.
        assertTrue(library.exists(orphanNew))
        assertEquals(1, sweep.keptRecent)
        // Only the model objects and the recent one are left.
        assertEquals(setOf(weights, config, tokens, orphanNew), library.objects.list()!!.toSet())
    }

    @Test
    fun deletingTheOpenBookStopsItsPreparationFirst() {
        val library = Library()
        val host = FakeHost(library)
        val copies = twoCopies(library, host)
        host.current = "copy-1"
        host.preparing = true
        library.write("current-book.json", """{"id":"copy-1","name":"Amber.pdf"}""")
        library.write("preparation.json", """{"state":"preparing","book_id":"copy-1"}""")
        library.write("playlist.json", """[{"take":${library.ref(copies.firstOnly[0])}}]""")
        library.write("paused-preparation.json", """{"book_id":"copy-1"}""")

        val sweep = LibraryDeletion(library.home, host) { now }.delete("copy-1")

        // Stopped before anything was removed, and before the Conductor forgot the book.
        assertEquals(listOf("stopPreparation, record kept", "forget copy-1"), host.calls)
        assertFalse(host.preparing)
        listOf("current-book.json", "preparation.json", "playlist.json", "paused-preparation.json")
            .forEach { assertFalse(it, File(library.home, it).exists()) }
        // The preparation had stopped, so the sweep ran: the playlist no longer kept its take.
        assertFalse(sweep.deferred)
        copies.firstOnly.forEach { assertFalse(it, library.exists(it)) }
        library.closure("copy-2", host).forEach { assertTrue(it, library.exists(it)) }
    }

    private fun deletion(library: Library, host: FakeHost, background: (() -> Unit) -> Unit = { it() }) =
        LibraryDeletion(library.home, host, background) { now }

    @Test
    fun delete_calls_forget_remote_once() {
        val library = Library()
        val host = FakeHost(library)
        twoCopies(library, host)
        host.routes["copy-1"] = "pairing-1"

        deletion(library, host).delete("copy-1")
        deletion(library, host).resume()

        assertEquals(listOf("copy-1"), host.remoteCalls)
        assertEquals(listOf("pairing-1"), host.pairings)
        assertFalse(library.record("copy-1").exists())
    }

    @Test
    fun a_book_that_never_went_to_a_server_is_never_sent() {
        val library = Library()
        val host = FakeHost(library)
        twoCopies(library, host)

        deletion(library, host).delete("copy-1")
        deletion(library, host).resume()

        assertEquals(emptyList<String>(), host.remoteCalls)
    }

    @Test
    fun forget_remote_failure_is_retried_on_resume() {
        val library = Library()
        val host = FakeHost(library)
        twoCopies(library, host)
        host.routes["copy-1"] = "pairing-1"
        host.serverDown = true

        // The book is gone from the phone even though the server could not be told.
        deletion(library, host).delete("copy-1")
        assertFalse(library.record("copy-1").exists())
        assertEquals(listOf("copy-1"), host.remoteCalls)

        // Still down at the next resume: kept for the one after, with its pairing.
        deletion(library, host).resume()
        assertEquals(listOf("copy-1", "copy-1"), host.remoteCalls)

        host.serverDown = false
        deletion(library, host).resume()
        assertEquals(listOf("copy-1", "copy-1", "copy-1"), host.remoteCalls)
        assertEquals(setOf("pairing-1"), host.pairings.toSet())

        // Told once: not asked again.
        deletion(library, host).resume()
        assertEquals(3, host.remoteCalls.size)
    }

    @Test
    fun a_failed_write_in_the_background_telling_is_logged_and_leaves_the_list() {
        val library = Library()
        val host = FakeHost(library)
        twoCopies(library, host)
        host.routes["copy-1"] = "pairing-1"
        val queued = mutableListOf<() -> Unit>()
        val logged = mutableListOf<String>()
        LibraryDeletion(library.home, host, { queued += it }, { message, _ -> logged += message }) { now }
            .delete("copy-1")
        val pending = File(library.home, "pending-remote-deletions")

        // The server answers, but the list cannot be written: nothing escapes the thread.
        host.lockedFails = true
        queued.single()()

        assertEquals(listOf("copy-1"), host.remoteCalls)
        assertEquals(1, logged.size)
        assertEquals("copy-1\tpairing-1", pending.readText())
    }

    @Test
    fun an_owed_copy_is_not_sent_while_its_attempt_runs_and_is_after_it_ends() {
        val library = Library()
        val host = FakeHost(library)
        val queued = mutableListOf<() -> Unit>()
        val deletion = deletion(library, host) { queued += it }
        val pending = File(library.home, "pending-remote-deletions")

        deletion.owe("copy-9", "pairing-1", "attempt-1")
        assertEquals("copy-9\tpairing-1\tattempt-1", pending.readText())
        assertEquals(emptyList<() -> Unit>(), queued)
        // Even a resume sees an attempt that still runs.
        host.running += "attempt-1"
        deletion.resume()
        assertEquals(emptyList<String>(), host.remoteCalls)
        assertEquals("copy-9\tpairing-1\tattempt-1", pending.readText())

        // Cancelled: the mark goes and the deletion is sendable.
        deletion.endAttempt("attempt-1")
        assertEquals("copy-9\tpairing-1", pending.readText())
        queued.last()()
        assertEquals(listOf("copy-9"), host.remoteCalls)
        assertFalse(pending.exists())
    }

    @Test
    fun an_attempt_that_died_is_released_by_the_next_resume() {
        val library = Library()
        val host = FakeHost(library)
        val queued = mutableListOf<() -> Unit>()
        val deletion = deletion(library, host) { queued += it }
        deletion.owe("copy-9", "pairing-1", "attempt-1")
        // Killed: nothing ended it, and no worker runs.
        deletion.resume()
        queued.last()()
        assertEquals(listOf("copy-9"), host.remoteCalls)
    }

    @Test
    fun a_retry_marks_the_same_entry_again_and_a_saved_book_removes_it() {
        val library = Library()
        val host = FakeHost(library)
        val queued = mutableListOf<() -> Unit>()
        val deletion = deletion(library, host) { queued += it }
        val pending = File(library.home, "pending-remote-deletions")
        deletion.owe("copy-9", "pairing-1", "attempt-1")
        deletion.endAttempt("attempt-1")
        deletion.owe("copy-9", "pairing-1", "attempt-2")
        assertEquals("copy-9\tpairing-1\tattempt-2", pending.readText())
        // The task queued by the first ending finds it marked: nothing is sent.
        queued.forEach { it() }
        assertEquals(emptyList<String>(), host.remoteCalls)
        deletion.settle("copy-9")
        assertFalse(pending.exists())
    }

    @Test
    fun a_book_the_phone_kept_is_never_removed_from_the_server() {
        val library = Library()
        val host = FakeHost(library)
        val queued = mutableListOf<() -> Unit>()
        val deletion = deletion(library, host) { queued += it }
        deletion.owe("copy-9", "pairing-1", "attempt-1")
        library.record("copy-9").apply { parentFile?.mkdirs(); writeText("{}") }
        // The saved record names the server it was sent to.
        host.routes["copy-9"] = "pairing-1"
        deletion.endAttempt("attempt-1")
        queued.last()()
        assertEquals(emptyList<String>(), host.remoteCalls)
        assertFalse(File(library.home, "pending-remote-deletions").exists())
    }

    @Test
    fun a_story_restarted_elsewhere_has_its_old_server_copy_deleted() {
        // ADR 0021: a restart moves a kept book off its server; its record no longer names that
        // server, so the copy owed there is sent, not dropped as a kept book's would be.
        val library = Library()
        val host = FakeHost(library)
        val queued = mutableListOf<() -> Unit>()
        val deletion = deletion(library, host) { queued += it }
        deletion.owe("copy-9", "pairing-1", "attempt-1")
        library.record("copy-9").apply { parentFile?.mkdirs(); writeText("{}") }
        // Restarted on this phone: no route any more.
        host.routes.remove("copy-9")
        deletion.endAttempt("attempt-1")
        queued.last()()
        assertEquals(1, host.remoteCalls.size)
        assertFalse(File(library.home, "pending-remote-deletions").exists())
    }

    @Test
    fun a_resume_with_nothing_owed_to_a_server_takes_no_library_lock() {
        // Check 1: a phone that never paired a server resumes exactly as before the remote work.
        val library = Library()
        val host = FakeHost(library)
        twoCopies(library, host)
        assertNull(deletion(library, host).resume())
        assertEquals(0, host.locks)
        assertEquals(0, deletion(library, host).sendOwed("pairing-1"))
        assertEquals(0, host.locks)
    }

    @Test
    fun owed_copies_are_sent_before_the_pairing_goes() {
        val library = Library()
        val host = FakeHost(library)
        twoCopies(library, host)
        host.routes["copy-1"] = "pairing-1"
        val queued = mutableListOf<() -> Unit>()
        val deletion = deletion(library, host) { queued += it }
        // Deleted here; the background telling has not run yet.
        deletion.delete("copy-1")
        assertEquals(emptyList<String>(), host.remoteCalls)

        // Before a disconnect: sent now, on the caller's thread, and nothing remains owed.
        assertEquals(0, deletion.sendOwed("pairing-1"))
        assertEquals(listOf("copy-1"), host.remoteCalls)
        assertFalse(File(library.home, "pending-remote-deletions").exists())
    }

    @Test
    fun copies_that_cannot_be_sent_are_counted_and_kept() {
        val library = Library()
        val host = FakeHost(library)
        val deletion = deletion(library, host) { }
        val pending = File(library.home, "pending-remote-deletions")
        deletion.owe("copy-8", "pairing-1", "attempt-1")
        deletion.endAttempt("attempt-1")
        deletion.owe("copy-9", "pairing-1", "attempt-2")
        host.running += "attempt-2"
        deletion.owe("copy-7", "pairing-0", "attempt-3")
        deletion.endAttempt("attempt-3")
        host.serverDown = true

        // copy-8 could not be told, copy-9's import still works on it; copy-7 is another pairing's.
        assertEquals(2, deletion.sendOwed("pairing-1"))
        assertTrue(pending.readText().contains("copy-8\tpairing-1"))
        assertTrue(pending.readText().contains("copy-9\tpairing-1\tattempt-2"))

        // Nothing is owed to another pairing.
        assertEquals(0, deletion(library, host).sendOwed("pairing-9"))
    }

    @Test
    fun local_deletion_never_waits_on_the_server() {
        val library = Library()
        val host = FakeHost(library)
        twoCopies(library, host)
        host.routes["copy-1"] = "pairing-1"
        val queued = mutableListOf<() -> Unit>()

        val sweep = deletion(library, host) { queued += it }.delete("copy-1")

        // Deleted and swept with the server not yet asked; the entry waits in the pending list.
        assertFalse(sweep.deferred)
        assertFalse(library.record("copy-1").exists())
        assertEquals(emptyList<String>(), host.remoteCalls)
        assertEquals("copy-1\tpairing-1", File(library.home, "pending-remote-deletions").readText())
        assertEquals(1, queued.size)

        // A server that does not answer leaves the entry; the same task later sends it.
        host.serverDown = true
        queued.single()()
        assertEquals(listOf("copy-1"), host.remoteCalls)
        assertTrue(File(library.home, "pending-remote-deletions").exists())
    }

    /**
     * The open book's record as the app keeps it, over 1 MiB as a long book's is (12.6 MB on the
     * phone, 2026-11-23), with an id nested before its own.
     */
    private fun writeLongOpenBook(library: Library, id: String) {
        val record = library.record(id).readText()
        val padding = "x".repeat(3 shl 19)
        library.write(
            "current-book.json",
            "{\"chapters\":[{\"id\":\"chapter-1\"}],\"padding\":\"$padding\"," + record.trim().removePrefix("{"),
        )
        assertTrue(File(library.home, "current-book.json").length() > 1 shl 20)
    }

    @Test
    fun deletingAnOpenLongBookRemovesItsOpenBookFiles() {
        // On the phone, deleting the open 201-chapter book left current-book.json, so the home
        // screen kept a book the Conductor no longer knew (book_not_found) and the next start
        // wrote its record back.
        val library = Library()
        val host = FakeHost(library)
        val copies = twoCopies(library, host)
        host.current = "copy-1"
        writeLongOpenBook(library, "copy-1")
        library.write("preparation.json", """{"state":"preparing","book_id":"copy-1"}""")
        library.write("playlist.json", """[{"take":${library.ref(copies.firstOnly[0])}}]""")

        val sweep = LibraryDeletion(library.home, host) { now }.delete("copy-1")

        listOf("current-book.json", "preparation.json", "playlist.json")
            .forEach { assertFalse(it, File(library.home, it).exists()) }
        assertFalse(library.record("copy-1").exists())
        assertFalse(sweep.deferred)
        copies.firstOnly.forEach { assertFalse(it, library.exists(it)) }
        library.closure("copy-2", host).forEach { assertTrue(it, library.exists(it)) }
    }

    @Test
    fun anOpenLongBookLeftBehindByAnEarlierDeleteIsRemovedOnResume() {
        // The phone's state after 1.5.39: the tombstone, the open-book file, and the record that
        // the next start copied back from it.
        val library = Library()
        val host = FakeHost(library)
        val copies = twoCopies(library, host)
        host.current = "copy-1"
        writeLongOpenBook(library, "copy-1")
        library.write("books/copy-1${LibraryDeletion.TOMBSTONE}", "")
        // That delete's sweep already ran, so no sweep is pending: finishing the book owes one.

        val sweep = LibraryDeletion(library.home, host) { now }.resume()!!

        assertFalse(File(library.home, "current-book.json").exists())
        assertFalse(library.record("copy-1").exists())
        assertFalse(sweep.deferred)
        copies.firstOnly.forEach { assertFalse(it, library.exists(it)) }
    }

    @Test
    fun aBookBeingDeletedIsNoLongerTheOpenOne() {
        // On the phone, the first start after the fix opened the leftover book before resume()
        // removed it, and kept its book_not_found on screen. A tombstoned book is not opened.
        val library = Library()
        val host = FakeHost(library)
        twoCopies(library, host)
        val deletion = LibraryDeletion(library.home, host) { now }
        host.current = "copy-1"
        assertFalse(deletion.openBookDeleted())
        library.write("books/copy-1${LibraryDeletion.TOMBSTONE}", "")
        assertTrue(deletion.openBookDeleted())
        host.current = "copy-2"
        assertFalse(deletion.openBookDeleted())
        host.current = null
        assertFalse(deletion.openBookDeleted())
    }

    @Test
    fun aPreparationThatDoesNotStopLeavesTheBookWhole() {
        val library = Library()
        val host = FakeHost(library)
        twoCopies(library, host)
        host.current = "copy-1"
        host.preparing = true
        host.preparationStops = false
        library.write("current-book.json", """{"id":"copy-1"}""")
        val before = library.objects.list()!!.toSet()

        val failure =
            runCatching { LibraryDeletion(library.home, host) { now }.delete("copy-1") }
                .exceptionOrNull()

        assertEquals("still stopping", failure?.message)
        assertEquals(listOf("stopPreparation, record kept"), host.calls)
        assertTrue(library.record("copy-1").exists())
        assertTrue(File(library.home, "current-book.json").exists())
        assertTrue("copy-1" in host.rows)
        assertFalse(LibraryDeletion(library.home, host).deleted("copy-1"))
        assertEquals(before, library.objects.list()!!.toSet())
    }

    @Test
    fun aDeletedBooksIdIsGoneFromTheConductor() {
        val library = Library()
        val host = FakeHost(library)
        twoCopies(library, host)

        LibraryDeletion(library.home, host) { now }.delete("copy-2")

        assertEquals(listOf("forget copy-2"), host.calls)
        assertEquals(setOf("copy-1"), host.rows.keys)
    }

    @Test
    fun whileAnotherWorkerRunsTheSweepWaitsAndDeletesNoObject() {
        val library = Library()
        val host = FakeHost(library)
        val copies = twoCopies(library, host)
        host.otherWorker = true
        val deletion = LibraryDeletion(library.home, host) { now }

        val sweep = deletion.delete("copy-1")

        // The book is deleted; its objects wait for the sweep.
        assertTrue(sweep.deferred)
        assertFalse(library.record("copy-1").exists())
        assertEquals(setOf("copy-2"), host.rows.keys)
        copies.firstOnly.forEach { assertTrue(it, library.exists(it)) }
        assertTrue(File(library.home, LibraryDeletion.SWEEP_PENDING).exists())
        assertTrue(deletion.resume()!!.deferred)

        host.otherWorker = false
        val later = deletion.resume()!!
        assertFalse(later.deferred)
        copies.firstOnly.forEach { assertFalse(it, library.exists(it)) }
        library.closure("copy-2", host).forEach { assertTrue(it, library.exists(it)) }
        assertNull(deletion.resume())
    }

    @Test
    fun aDeletionCutShortIsFinishedOnResume() {
        val library = Library()
        val host = FakeHost(library)
        val copies = twoCopies(library, host)
        // As if the app stopped right after the tombstone: the record and the rows are still there.
        library.write("books/copy-1${LibraryDeletion.TOMBSTONE}", "")
        library.write(LibraryDeletion.SWEEP_PENDING, "")
        val deletion = LibraryDeletion(library.home, host) { now }
        assertTrue(deletion.deleted("copy-1"))

        val sweep = deletion.resume()!!

        assertEquals(listOf("forget copy-1"), host.calls)
        assertFalse(library.record("copy-1").exists())
        assertFalse(sweep.deferred)
        copies.firstOnly.forEach { assertFalse(it, library.exists(it)) }
    }

    @Test
    fun theImportThatMakesTheBookIsStoppedAndForgotten() {
        val library = Library()
        val host = FakeHost(library)
        twoCopies(library, host)
        library.write("requested-import.json", """{"id":"c3"}""")
        library.write("active-import.json", """{"id":"c3","pid":42}""")
        library.write(
            "imports/c3/request.json",
            """{"mode":"chapter","book_id":"copy-1","chapter_id":"c3"}""",
        )
        library.write("imports/c3/status.json", """{"state":"preparing"}""")
        library.write("pending-import.json", """{"fingerprint":"f","book_id":"copy-1"}""")

        LibraryDeletion(library.home, host) { now }.delete("copy-1")

        assertEquals(listOf("stopImport", "forget copy-1"), host.calls)
        listOf("imports/c3", "requested-import.json", "active-import.json", "pending-import.json")
            .forEach { assertFalse(it, File(library.home, it).exists()) }
    }

    @Test
    fun anObjectTheCompanionCacheNamesSurvives() {
        val library = Library()
        val host = FakeHost(library)
        twoCopies(library, host)
        val fetched = library.put("an output fetched from the companion".toByteArray())
        // A SQLite file: binary, with the digest in a text column.
        val cache = folder.newFile("remote-executions.sqlite")
        cache.writeBytes(
            "SQLite format 3\u0000".toByteArray() +
                byteArrayOf(0, 1, 2) +
                """{"outputs":[{"sha256":"$fetched"}]}""".toByteArray()
        )
        host.outside = listOf(cache)

        val deletion = LibraryDeletion(library.home, host) { now }
        deletion.delete("copy-1")
        deletion.delete("copy-2")

        assertTrue(library.exists(fetched))
        assertEquals(setOf(fetched), library.objects.list()!!.toSet())
    }

    @Test
    fun digestsAreLoneRunsOf64LowercaseHexCharactersInJson() {
        fun found(text: String, jsonOnly: Boolean = false) =
            HashSet<String>().also { LibraryDeletion.digests(text.byteInputStream(), it, jsonOnly) }

        val a = "a".repeat(64)
        val b = "0".repeat(63) + "1"
        assertEquals(setOf(a, b), found("""{"sha256":"$a","x":["$b"]}"""))
        assertEquals(setOf(a), found("""\"sha256\":\"$a\""""))
        assertEquals(setOf(a), found("sha256:$a"))
        assertEquals(setOf(a), found(a))
        assertEquals(emptySet<String>(), found("a".repeat(63)))
        assertEquals(emptySet<String>(), found("a".repeat(65)))
        assertEquals(emptySet<String>(), found("A".repeat(64)))
        assertEquals(emptySet<String>(), found("x$a"))
        assertEquals(emptySet<String>(), found("${a}g"))
        assertEquals(setOf(b), found("${a}g $b"))
        // Only what opens as JSON is read when asked.
        assertEquals(setOf(a), found("  \n[\"$a\"]", jsonOnly = true))
        assertEquals(emptySet<String>(), found("RIFF $a", jsonOnly = true))
        // Across the read buffer's edge.
        val long = " ".repeat((1 shl 16) - 10) + a
        assertEquals(setOf(a), found("[$long]", jsonOnly = true))
    }
}
