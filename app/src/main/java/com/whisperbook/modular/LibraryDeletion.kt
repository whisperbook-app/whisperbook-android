package com.whisperbook.modular

import java.io.File

/**
 * Deleting a book for good, and giving its storage back (1.5.33).
 *
 * A book is its record (`books/<id>.json`), the open-book files when it is the open one, its
 * listening offer (`sessions/<id>.json`), the import folders that made it, its rows in the
 * Conductor's database, and objects in the artifact store. The store (`store/objects/<sha256>`) is
 * content-addressed and shared: two copies of the same book share their objects, and the model
 * packs live there too. So the book's own files and rows go first, and then the store is swept:
 * every object that nothing remaining names, directly or through the JSON objects it names, goes.
 *
 * What is kept, and why (when unsure, an object is kept):
 * - Marks: every digest (a lone run of 64 lowercase hexadecimal characters) in every JSON file
 *   under the library except the objects themselves (other books' records, archived ones included,
 *   the open book, the preparation and playlist, sessions, imports, model selections, store
 *   profiles), in the companion's job cache, what the Conductor's remaining rows name, and every
 *   object of every model catalog, installed or not. Marks are followed through each marked object
 *   that is JSON.
 * - No object is deleted while a preparation, an import or a model setup is running, nor one
 *   written (or reused, see [NativeComposition.put]) less than [GRACE_MS] ago.
 * - Only files named by a digest are deleted, never a temporary file or anything outside
 *   `store/objects`.
 *
 * Pure file work, so host tests run it: the Conductor, the worker processes and the model catalogs
 * come in through [Host].
 */
internal class LibraryDeletion(
    private val home: File,
    private val host: Host,
    /** Runs the telling of servers off the caller's thread: a local deletion never waits on one. */
    private val background: (() -> Unit) -> Unit = { task ->
        Thread(task, "forget-remote").apply { isDaemon = true }.start()
    },
    /** Where a failure of the background telling is noted; it never reaches the caller. */
    private val log: (String, Throwable) -> Unit = { message, error ->
        runCatching { android.util.Log.w("LibraryDeletion", message, error) }
    },
    private val now: () -> Long = System::currentTimeMillis,
) {
    interface Host {
        /** Runs [action] holding the library lock that book records are written under. */
        fun <T> locked(action: () -> T): T

        /** The open book's id, or null. */
        fun currentBookId(): String?

        /**
         * Stops the open book's preparation and returns once its worker has exited; throws when it
         * does not exit.
         */
        fun stopPreparation()

        /**
         * Cancels the requested import and returns once its worker has exited; throws otherwise.
         */
        fun stopImport()

        /** Whether a preparation, an import or a model setup is running or about to. */
        fun workersRunning(): Boolean

        /** The Conductor forgets [bookId]'s rows (`forget_book`). */
        fun forget(bookId: String)

        /** Every digest the Conductor's remaining rows name (`referenced_digests`). */
        fun conductorDigests(): Set<String>

        /** Every object of every model catalog. */
        fun modelDigests(): Set<String>

        /**
         * Files outside the library that may name objects, read whole rather than as JSON: the
         * companion's cache of remote jobs, a SQLite file.
         */
        fun outsideFiles(): List<File> = emptyList()

        /**
         * The pairing id of the route that sent [bookId] to a server, or null when the book never
         * went to one. Reads local files only; called before the book's record goes.
         */
        fun remoteRoute(bookId: String): String? = null

        /**
         * Removes the server's copy of [bookId] when the current pairing is [pairingId]; returns
         * without sending when the phone is unpaired or paired otherwise (nothing to tell). Throws
         * when the server cannot be told; it is asked again later. May block: never called under
         * the library lock or while a deletion runs.
         */
        fun forgetRemote(bookId: String, pairingId: String) {}

        /** Whether the import attempt [attempt] still runs (its worker is alive and it is the requested one). */
        fun attemptRunning(attempt: String): Boolean = false
    }

    /**
     * What a sweep did. [deferred]: a worker was running, so it deleted nothing and will run again.
     */
    data class Sweep(
        val deferred: Boolean,
        val marked: Int = 0,
        val deleted: Int = 0,
        val freedBytes: Long = 0,
        val keptRecent: Int = 0,
    )

    private val books = File(home, "books")
    private val objects = File(home, "store/objects")
    private val pendingSweep = File(home, SWEEP_PENDING)
    private val pendingRemote = File(home, PENDING_REMOTE)

    /** Whether [bookId] was deleted (its tombstone is there). */
    fun deleted(bookId: String) = File(books, "$bookId$TOMBSTONE").exists()

    /**
     * Whether the open book is being deleted: its tombstone is there and its open-book file not yet
     * gone (a deletion cut short, finished by [resume]). Such a book is not opened.
     */
    fun openBookDeleted(): Boolean = host.currentBookId()?.let { deleted(it) } ?: false

    /**
     * Deletes [bookId] for good: stops its preparation when it is the open book, and the import
     * that targets it, then removes its files and its Conductor rows, then sweeps the store. A
     * tombstone is written first, so a deletion cut short is finished by [resume], and a late write
     * of the book's record is refused ([NativeComposition.persist]).
     */
    fun delete(bookId: String): Sweep {
        val sweep = deleteLocally(bookId)
        tellServers()
        return sweep
    }

    private fun deleteLocally(bookId: String): Sweep =
        synchronized(ONE_AT_A_TIME) {
            require(bookId.matches(ID)) { "Not a book id" }
            if (host.currentBookId() == bookId) host.stopPreparation()
            if (requestedImportTargets(bookId)) host.stopImport()
            host.locked {
                atomicWrite(File(books, "$bookId$TOMBSTONE"), ByteArray(0))
                atomicWrite(pendingSweep, ByteArray(0))
            }
            // Before the record goes: the route says whether the book went to a server. Only noted
            // here; the server is told after the local deletion, never inside it.
            queueRemote(bookId)
            finish(bookId)
            sweepNow(dryRun = false)
        }

    /**
     * Owes the server named [pairingId] the removal of [bookId], a copy an import with a remote
     * route makes before the phone keeps a record of it. The entry is marked active for [attempt]:
     * it is never sent while that attempt runs. The same import started again marks the same entry
     * for its own attempt; nothing is dropped.
     */
    fun owe(bookId: String, pairingId: String, attempt: String) {
        require(bookId.matches(ID) && pairingId.matches(PAIRING) && attempt.matches(PAIRING)) {
            "Not a book, pairing or attempt id"
        }
        require(attempt.isNotEmpty()) { "An attempt id is required" }
        host.locked { writePendingRemote(pendingRemote() + (bookId to Owed(pairingId, attempt))) }
    }

    /** The book's record is saved: its server copy is kept, so what an attempt owed for it goes. */
    fun settle(bookId: String) {
        host.locked {
            val owed = pendingRemote()
            if (owed[bookId]?.attempt != null) writePendingRemote(owed - bookId)
        }
    }

    /**
     * [attempt] has ended without a saved book (failure, cancel, kill, timeout): what it owed can
     * be sent, in the background.
     */
    fun endAttempt(attempt: String) {
        host.locked { unmark { it == attempt } }
        tellServers()
    }

    /** Clears the active mark of every entry whose attempt satisfies [ended]. */
    private fun unmark(ended: (String) -> Boolean) {
        val owed = pendingRemote()
        val changed =
            owed.mapValues { (_, o) -> if (o.attempt != null && ended(o.attempt)) o.copy(attempt = null) else o }
        if (changed != owed) writePendingRemote(changed)
    }

    /**
     * Before the pairing [pairingId] is forgotten or replaced (a disconnect, or a pairing as another
     * client): asks now, on the caller's thread, for every copy still owed. Returns how many
     * stories' copies stay on that server: those it could not be told of, and those an import still
     * works on. Takes no lock when nothing is owed.
     */
    fun sendOwed(pairingId: String): Int {
        if (!pendingRemote.exists()) return 0
        // An attempt that is no longer running owes its copy now, as at a resume.
        runCatching { host.locked { unmark { !host.attemptRunning(it) } } }
        sendPending()
        return pendingRemote().values.count { it.pairing == pairingId }
    }

    /** Notes that [bookId]'s server copy is still to be removed, with the pairing it was sent to. */
    private fun queueRemote(bookId: String) {
        val pairing = host.remoteRoute(bookId) ?: return
        host.locked { writePendingRemote(pendingRemote() + (bookId to Owed(pairing, null))) }
    }

    /** A server copy owed for deletion; [attempt] is the import attempt still working on it, if any. */
    private data class Owed(val pairing: String, val attempt: String?)

    /** One `book id, tab, pairing id` per line, with `tab, attempt id` after it while one is active. */
    private fun pendingRemote(): Map<String, Owed> =
        runCatching {
                pendingRemote
                    .readLines()
                    .mapNotNull { line ->
                        val parts = line.split('\t')
                        if (
                            parts.size in 2..3 &&
                                parts[0].matches(ID) &&
                                parts[1].matches(PAIRING) &&
                                (parts.size == 2 || parts[2].matches(PAIRING) && parts[2].isNotEmpty())
                        )
                            parts[0] to Owed(parts[1], parts.getOrNull(2))
                        else null
                    }
                    .toMap()
            }
            .getOrDefault(emptyMap())

    private fun writePendingRemote(entries: Map<String, Owed>) {
        if (entries.isEmpty()) pendingRemote.delete()
        else
            atomicWrite(
                pendingRemote,
                entries
                    .toSortedMap()
                    .entries
                    .joinToString("\n") {
                        "${it.key}\t${it.value.pairing}" + (it.value.attempt?.let { a -> "\t$a" } ?: "")
                    }
                    .toByteArray(),
            )
    }

    /** Starts telling the servers of every deletion still owed, off this thread. */
    private fun tellServers() {
        if (pendingRemote().values.none { it.attempt == null }) return
        background { sendPending() }
    }

    /**
     * Asks each owed server to forget its copy. An entry goes when the host sent it, or found
     * nothing to send (another pairing, no pairing); it stays when the server could not be told.
     * Outside the deletion lock: a server that does not answer holds up only this thread.
     */
    private fun sendPending() =
        synchronized(REMOTE_ONE_AT_A_TIME) {
            // A failure here (a write that cannot finish) must not end the process: the list stays
            // as it was and the next resume asks again.
            try {
                for ((id, owed) in pendingRemote()) {
                    // Still working (an import attempt runs), or taken back since the list was read.
                    if (owed.attempt != null || pendingRemote()[id] != owed) continue
                    // A book the phone kept is not removed from the server its route still names (an
                    // attempt that saved it and ended before its entry went). A book restarted
                    // elsewhere (ADR 0021) no longer names that server: its old copy goes.
                    if (
                        File(books, "$id.json").exists() &&
                            !deleted(id) &&
                            host.remoteRoute(id) == owed.pairing
                    ) {
                        host.locked { writePendingRemote(pendingRemote() - id) }
                        continue
                    }
                    if (runCatching { host.forgetRemote(id, owed.pairing) }.isSuccess)
                        host.locked {
                            // Marked again meanwhile (the import started again): it stays.
                            if (pendingRemote()[id] == owed) writePendingRemote(pendingRemote() - id)
                        }
                }
            } catch (e: Exception) {
                log("The server was not told of a deletion", e)
            }
        }

    /**
     * Finishes every deletion that was cut short, then the sweep it still owes. A finished book
     * owes one even when its first sweep ran: that sweep kept what the book's leftover files named.
     */
    fun resume(): Sweep? =
        synchronized(ONE_AT_A_TIME) {
            // An attempt that is no longer running (killed, cancelled, timed out) owes its copy now.
            // Nothing owed (a phone that never sent a book to a server): no lock is taken (check 1).
            if (pendingRemote.exists()) host.locked { unmark { !host.attemptRunning(it) } }
            val unfinished =
                books
                    .listFiles()
                    .orEmpty()
                    .filter { it.name.endsWith(TOMBSTONE) }
                    .map { it.name.removeSuffix(TOMBSTONE) }
                    .filter { File(books, "$it.json").exists() || File(books, "$it.archived").exists() }
            if (unfinished.isNotEmpty())
                host.locked { if (!pendingSweep.exists()) atomicWrite(pendingSweep, ByteArray(0)) }
            unfinished.forEach {
                queueRemote(it)
                finish(it)
            }
            if (pendingSweep.exists()) sweepNow(dryRun = false) else null
        }.also { tellServers() }

    /**
     * The Conductor's rows, then the book's files; its record last, so [resume] finds a deletion
     * cut short.
     */
    private fun finish(bookId: String) {
        host.forget(bookId)
        host.locked {
            // The open book's id as the app reads it, at any size. [field] reads only small files,
            // and a long book's open-book file is not one (12.6 MB on the phone): with it, deleting
            // the open long book left that file, and the book stayed open without its rows.
            if (host.currentBookId() == bookId)
                listOf(CURRENT_BOOK, "playlist.json", "preparation.json").forEach {
                    File(home, it).delete()
                }
            if (field(File(home, PAUSED), "book_id") == bookId) File(home, PAUSED).delete()
            GenerationPause.lift(home, bookId)
            File(home, "sessions/$bookId.json").delete()
            if (field(File(home, PENDING_IMPORT), "book_id") == bookId)
                File(home, PENDING_IMPORT).delete()
            val attempts =
                File(home, "imports").listFiles().orEmpty().filter { attempt ->
                    field(File(attempt, "status.json"), "book_id") == bookId ||
                        field(File(attempt, "request.json"), "book_id") == bookId
                }
            attempts.forEach { it.deleteRecursively() }
            val gone = attempts.map { it.name }.toSet()
            listOf(REQUESTED_IMPORT, ACTIVE_IMPORT).forEach { name ->
                if (field(File(home, name), "id")?.let { it in gone } == true)
                    File(home, name).delete()
            }
            File(books, "$bookId.archived").delete()
            File(books, "$bookId.json").delete()
        }
    }

    /**
     * Restart (ADR 0021): asks the server [bookId]'s route sent a copy to, now, to delete it.
     * Returns whether nothing of it is left there. When the server cannot be told, the copy is
     * owed as for a deletion if [owe] (the restart goes elsewhere), and not otherwise (it goes back
     * to that same server, whose new copy a late deletion must not remove: the caller stops).
     */
    fun releaseForRestart(bookId: String, owe: Boolean): Boolean {
        require(bookId.matches(ID)) { "Not a book id" }
        val pairing = host.remoteRoute(bookId) ?: return true
        if (runCatching { host.forgetRemote(bookId, pairing) }.isSuccess) return true
        if (owe) host.locked { writePendingRemote(pendingRemote() + (bookId to Owed(pairing, null))) }
        return false
    }

    /**
     * Restart (ADR 0021): the book's Conductor rows and its working files go, as for a deletion,
     * but its record, its source and its id stay, and no tombstone is written.
     */
    fun clearForRestart(bookId: String) =
        synchronized(ONE_AT_A_TIME) {
            require(bookId.matches(ID)) { "Not a book id" }
            if (host.currentBookId() == bookId) host.stopPreparation()
            host.forget(bookId)
            host.locked {
                if (host.currentBookId() == bookId)
                    listOf("playlist.json", "preparation.json").forEach { File(home, it).delete() }
                if (field(File(home, PAUSED), "book_id") == bookId) File(home, PAUSED).delete()
                GenerationPause.lift(home, bookId)
                File(home, "sessions/$bookId.json").delete()
                if (field(File(home, PENDING_IMPORT), "book_id") == bookId)
                    File(home, PENDING_IMPORT).delete()
            }
        }

    /** Whether the import requested now, still running, makes or prepares [bookId]. */
    private fun requestedImportTargets(bookId: String): Boolean {
        val attempt = field(File(home, REQUESTED_IMPORT), "id") ?: return false
        if (File(home, "imports/$attempt/terminal").exists()) return false
        val request = File(home, "imports/$attempt/request.json")
        return field(request, "book_id") == bookId ||
            (field(request, "mode") != "chapter" &&
                field(File(home, PENDING_IMPORT), "book_id") == bookId)
    }

    /**
     * Mark and sweep of `store/objects`. Deferred, deleting nothing, while a worker runs; the
     * pending mark stays, and the next [resume] sweeps.
     */
    fun sweep(dryRun: Boolean = false): Sweep = synchronized(ONE_AT_A_TIME) { sweepNow(dryRun) }

    private fun sweepNow(dryRun: Boolean): Sweep {
        if (host.workersRunning()) return deferred()
        val marks = HashSet<String>()
        marks += host.conductorDigests()
        marks += host.modelDigests()
        home
            .walkTopDown()
            .onEnter { it != objects }
            .filter { it.isFile }
            .forEach { digestsInJson(it, marks) }
        host
            .outsideFiles()
            .filter { it.isFile }
            .forEach { file -> runCatching { file.inputStream().use { digests(it, marks) } } }
        // Follow the marks through every marked object that is JSON.
        val queue = ArrayDeque(marks)
        while (queue.isNotEmpty()) {
            val found = HashSet<String>()
            digestsInJson(File(objects, queue.removeFirst()), found)
            found.forEach { if (marks.add(it)) queue.addLast(it) }
        }
        val cutoff = now() - GRACE_MS
        val candidates =
            objects.listFiles().orEmpty().filter { it.isFile && it.name.matches(DIGEST) }
        var deleted = 0
        var freed = 0L
        var recent = 0
        val unmarked = candidates.filter { it.name !in marks }
        for (chunk in unmarked.chunked(CHECK_EVERY)) {
            val outcome =
                host.locked {
                    // A worker that started while marks were read may rely on an unmarked object.
                    if (host.workersRunning()) return@locked false
                    for (file in chunk) {
                        if (file.lastModified() >= cutoff) {
                            recent++
                            continue
                        }
                        val length = file.length()
                        if (dryRun || file.delete()) {
                            deleted++
                            freed += length
                        }
                    }
                    true
                }
            if (!outcome) return deferred()
        }
        if (!dryRun) pendingSweep.delete()
        return Sweep(
            deferred = false,
            marked = marks.size,
            deleted = deleted,
            freedBytes = freed,
            keptRecent = recent,
        )
    }

    private fun deferred(): Sweep {
        host.locked { if (!pendingSweep.exists()) atomicWrite(pendingSweep, ByteArray(0)) }
        return Sweep(deferred = true)
    }

    companion object {
        /** The Conductor's capability for `forget_book` and `referenced_digests` (1.4.6). */
        const val CONDUCTOR_FEATURE = "conductor.forget_book.v1"
        /**
         * One deletion or sweep at a time in a process: the app, Settings and a delete may each
         * start one.
         */
        private val ONE_AT_A_TIME = Any()

        /** One telling of servers at a time; never held while a deletion runs. */
        private val REMOTE_ONE_AT_A_TIME = Any()
        private val PAIRING = Regex("[A-Za-z0-9-]*")

        /** An object written or reused this recently is never swept. */
        const val GRACE_MS = 15 * 60_000L
        const val SWEEP_PENDING = "sweep-pending"
        private const val PENDING_REMOTE = "pending-remote-deletions"
        const val TOMBSTONE = ".deleted"
        private const val CHECK_EVERY = 256
        private const val CURRENT_BOOK = "current-book.json"
        private const val PAUSED = "paused-preparation.json"
        private const val PENDING_IMPORT = "pending-import.json"
        private const val REQUESTED_IMPORT = "requested-import.json"
        private const val ACTIVE_IMPORT = "active-import.json"
        private val ID = Regex("[A-Za-z0-9_-]+")
        private val DIGEST = Regex("[a-f0-9]{64}")

        /** One top-level string field of a small JSON file the app wrote (1 MiB at most), or null. */
        internal fun field(file: File, name: String): String? {
            if (!file.isFile || file.length() > 1 shl 20) return null
            val text = runCatching { file.readText() }.getOrNull() ?: return null
            return Regex("\"" + Regex.escape(name) + "\"\\s*:\\s*\"([^\"\\\\]*)\"")
                .find(text)
                ?.groupValues
                ?.get(1)
        }

        /** Adds every digest in [file] to [out] when [file] is JSON (it opens with `{` or `[`). */
        internal fun digestsInJson(file: File, out: MutableSet<String>) {
            if (!file.isFile) return
            runCatching { file.inputStream().use { digests(it, out, jsonOnly = true) } }
        }

        /**
         * Adds to [out] every run of exactly 64 lowercase hexadecimal characters that no other
         * ASCII letter or digit touches: the Conductor's own rule (`referenced_digests`). With
         * [jsonOnly], nothing unless the first byte that is not white space is `{` or `[`. Read in
         * blocks, so a long book's reading is never held whole.
         */
        internal fun digests(
            input: java.io.InputStream,
            out: MutableSet<String>,
            jsonOnly: Boolean = false,
        ) {
            val buffer = ByteArray(1 shl 16)
            val run = StringBuilder(64)
            var runLength = 0
            var spoiled = false // the run's first character follows a letter or digit
            var previousWord = false
            var opened = !jsonOnly
            fun accept(b: Int): Boolean {
                if (!opened) {
                    if (b == ' '.code || b == '\n'.code || b == '\r'.code || b == '\t'.code)
                        return true
                    if (b != '{'.code && b != '['.code) return false
                    opened = true
                }
                val hex = b in '0'.code..'9'.code || b in 'a'.code..'f'.code
                val word = hex || b in 'A'.code..'Z'.code || b in 'g'.code..'z'.code
                if (hex) {
                    if (runLength == 0) spoiled = previousWord
                    if (runLength < 64) run.append(b.toChar())
                    runLength++
                } else {
                    if (runLength == 64 && !spoiled && !word) out.add(run.toString())
                    run.setLength(0)
                    runLength = 0
                }
                previousWord = word
                return true
            }
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                for (i in 0 until read) if (!accept(buffer[i].toInt() and 0xff)) return
            }
            accept(-1)
        }

        private fun atomicWrite(file: File, bytes: ByteArray) {
            file.parentFile?.mkdirs()
            val temp = File(file.parentFile, ".${file.name}.${java.util.UUID.randomUUID()}.tmp")
            java.io.FileOutputStream(temp).use {
                it.write(bytes)
                it.fd.sync()
            }
            check(temp.renameTo(file))
        }
    }
}
