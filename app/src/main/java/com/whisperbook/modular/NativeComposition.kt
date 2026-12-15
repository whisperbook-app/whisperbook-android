package com.whisperbook.modular

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONArray
import org.json.JSONObject

/**
 * Composition and local artifact resolution only. Processor semantics remain behind their C ABI.
 */
class NativeComposition(val context: Context) {
    /** Optional per-host diagnostics: action/collection names only, never request or book data. */
    internal var onConductorAction: ((String) -> Unit)? = null
    /** Invalidates presentation scheduling only; no accepted state or revision is stored here. */
    internal val presentationChanges = AtomicLong()
    val home = File(context.filesDir, "library").apply { mkdirs() }
    val store = File(home, "store").apply { mkdirs() }
    val database = File(home, "conductor.sqlite").path
    val bookFile = File(home, "current-book.json")

    private fun readBook(file: File): JSONObject {
        repeat(3) {
            val ref = ReadingViews.referenceObject(file.bufferedReader(), listOf("reading_ref"))
            val view = verifiedReadingView(ref)
            val sha = ref?.optString("sha256")
            val book = ReadingViews.book(file.bufferedReader(), sha, view, sha)
            val parsedRef = book.optJSONObject("reading_ref")
            if (
                (ref == null && parsedRef == null) ||
                    (ref != null && parsedRef != null && canonical(ref) == canonical(parsedRef))
            )
                return book
        }
        error("The open book changed while reading its metadata. Try again.")
    }

    private fun verifiedReadingView(ref: JSONObject?): JSONObject? =
        SharedReadingView.resolve(ref) { ReadingViews.reading(objectFile(ref!!).bufferedReader()) }

    /**
     * The open book, or null; a book being deleted is not open ([LibraryDeletion.openBookDeleted]).
     */
    fun current(): JSONObject? =
        if (bookFile.exists() && !deletion.openBookDeleted()) readBook(bookFile) else null

    fun currentBookId(): String? {
        if (!bookFile.exists()) return null
        return android.util.JsonReader(bookFile.bufferedReader()).use { reader ->
            reader.beginObject()
            while (reader.hasNext()) {
                if (reader.nextName() == "id") return@use reader.nextString()
                reader.skipValue()
            }
            null
        }
    }

    fun savedBook(id: String): JSONObject {
        require(id.matches(Regex("[A-Za-z0-9_-]+")))
        return readBook(File(booksHome, "$id.json"))
    }

    private val booksHome
        get() = File(home, "books").apply { mkdirs() }

    private fun ensureCurrentBookSaved() = withLibraryLock {
        val id = currentBookId() ?: return@withLibraryLock
        // A deleted book's record is never written back from its leftover open-book file.
        if (deletion.deleted(id)) return@withLibraryLock
        val saved = File(booksHome, "$id.json")
        if (!saved.exists()) {
            val temp = File(booksHome, ".$id.${UUID.randomUUID()}.tmp")
            try {
                bookFile.inputStream().use { input ->
                    java.io.FileOutputStream(temp).use { output ->
                        input.copyTo(output)
                        output.fd.sync()
                    }
                }
                check(temp.renameTo(saved))
            } finally {
                temp.delete()
            }
        }
    }

    /** Library presentation only. Opening a book still loads its complete private metadata. */
    fun bookSummaries(includeArchived: Boolean = false): List<JSONObject> {
        ensureCurrentBookSaved()
        return booksHome
            .listFiles()
            .orEmpty()
            .filter { it.extension == "json" && !deletion.deleted(it.nameWithoutExtension) }
            .mapNotNull { runCatching { ReadingViews.summary(it.bufferedReader()) }.getOrNull() }
            .map { it.put("archived", File(booksHome, "${it.getString("id")}.archived").exists()) }
            .filter { includeArchived || !it.optBoolean("archived") }
            .sortedByDescending { it.optLong("opened_at") }
    }

    fun books(includeArchived: Boolean = false): List<JSONObject> {
        ensureCurrentBookSaved()
        return booksHome
            .listFiles()
            .orEmpty()
            .filter { it.extension == "json" && !deletion.deleted(it.nameWithoutExtension) }
            .mapNotNull { runCatching { ReadingViews.book(it.bufferedReader()) }.getOrNull() }
            .map { it.put("archived", File(booksHome, "${it.getString("id")}.archived").exists()) }
            .filter { includeArchived || !it.optBoolean("archived") }
            .sortedByDescending { it.optLong("opened_at") }
    }

    fun openBook(id: String): JSONObject {
        require(id.matches(Regex("[A-Za-z0-9_-]+")))
        val book = savedBook(id).put("opened_at", System.currentTimeMillis())
        persist(book)
        File(home, "playlist.json").delete()
        File(home, "preparation.json").delete()
        return book
    }

    /**
     * Opens [id] again with [openedAt] as its place in the library, as it was before the benchmark
     * closed it ([BenchmarkRunner]). [persist] keeps the later `opened_at` of two records, so the
     * earlier one is written here directly. Null [openedAt] opens it as [openBook] does.
     */
    internal fun reopenBook(id: String, openedAt: Long?) {
        openBook(id)
        if (openedAt == null) return
        withLibraryLock {
            val saved = File(booksHome, "$id.json")
            // The stored record as it is: [readBook] would add the reading view to it.
            val encoded = JSONObject(saved.readText()).put("opened_at", openedAt).toString().toByteArray()
            atomic(saved, encoded)
            if (currentBookId() == id) atomic(bookFile, encoded)
        }
    }

    fun persist(book: JSONObject, activate: Boolean = true, importAttempt: String? = null) =
        withLibraryLock {
            val id = book.getString("id")
            require(id.matches(Regex("[A-Za-z0-9_-]+")))
            if (File(booksHome, "$id.archived").exists()) return@withLibraryLock
            // A late worker of a deleted book does not write it back.
            if (deletion.deleted(id)) return@withLibraryLock
            if (importAttempt != null)
                check(importAttemptActive(importAttempt) && (activate || currentBookId() == id)) {
                    "This import attempt ended before it could activate a book. Retry the import."
                }
            if (!book.has("opened_at")) book.put("opened_at", System.currentTimeMillis())
            val saved = File(booksHome, "$id.json")
            val previous = if (saved.exists()) readBook(saved) else null
            val merged =
                JSONObject(
                    BookMetadata.merge(
                        previous?.let { metadataRecord(it) },
                        metadataRecord(book),
                        ReaderLibrary.objects(
                                book.getJSONObject("reading").getJSONArray("chapters")
                            )
                            .map { it.getString("chapter_id") },
                    )
                )
            val encoded = merged.toString().toByteArray()
            atomic(saved, encoded)
            if (activate || currentBookId() == id) atomic(bookFile, encoded)
            // Rebase a long-running worker's local metadata onto the committed owner fields.
            book.keys().asSequence().toList().forEach { book.remove(it) }
            merged.keys().forEach { book.put(it, merged.get(it)) }
            if (importAttempt != null)
                atomic(
                    File(home, "imports/$importAttempt/status.json"),
                    runCatching {
                            JSONObject(File(home, "imports/$importAttempt/status.json").readText())
                        }
                        .getOrDefault(JSONObject())
                        .put("state", "ready")
                        .put("message", "Book ready")
                        .put("book_id", id)
                        .toString()
                        .toByteArray(),
                )
        }

    /**
     * Restart (ADR 0021): the book's record becomes [record], written as it is, not merged: a
     * record's route is written once, so the new route goes in here, before the rebuild merges the
     * rest onto it. [record] has no reading yet, so an open story is closed while it is rebuilt
     * (the reader cannot show a story without its reading); the rebuild opens it again.
     */
    internal fun replaceRecordForRestart(record: JSONObject) = withLibraryLock {
        val id = record.getString("id")
        require(id.matches(Regex("[A-Za-z0-9_-]+")))
        check(!deletion.deleted(id)) { "This story was deleted." }
        val encoded = record.toString().toByteArray()
        atomic(File(booksHome, "$id.json"), encoded)
        if (currentBookId() == id) bookFile.delete()
    }

    fun beginImportAttempt(id: String) = withLibraryLock {
        require(id.matches(Regex("[a-f0-9-]{36}")))
        atomic(
            File(home, "requested-import.json"),
            JSONObject().put("id", id).toString().toByteArray(),
        )
        atomic(
            File(home, "imports/$id/status.json"),
            JSONObject().put("state", "queued").toString().toByteArray(),
        )
    }

    fun importAttemptActive(id: String): Boolean =
        !File(home, "imports/$id/terminal").exists() &&
            runCatching {
                    JSONObject(File(home, "requested-import.json").readText()).optString("id") == id
                }
                .getOrDefault(false)

    /** Import UI state is scoped to the latest document request, never chapter preparation. */
    fun latestDocumentImport(): JSONObject? =
        runCatching {
                val id = JSONObject(File(home, "requested-import.json").readText()).getString("id")
                require(id.matches(Regex("[a-f0-9-]{36}")))
                val request = JSONObject(File(home, "imports/$id/request.json").readText())
                if (request.optString("mode") == "chapter") return@runCatching null
                JSONObject(File(home, "imports/$id/status.json").readText())
                    .put("attempt_id", id)
                    .put("name", request.optString("name"))
                    .put("media_type", request.optString("media_type"))
                    .put("retry_available", File(home, "imports/$id/source").exists())
            }
            .getOrNull()

    /**
     * Forgets import attempt [id] if it is the latest one, so the home no longer shows it: the
     * benchmark's sample import, stopped before it became a book ([BenchmarkRunner.restore]).
     */
    internal fun forgetDocumentImport(id: String) = withLibraryLock {
        require(id.matches(Regex("[a-f0-9-]{36}")))
        val requested = File(home, "requested-import.json")
        if (runCatching { JSONObject(requested.readText()).optString("id") }.getOrNull() == id) requested.delete()
        File(home, "imports/$id").deleteRecursively()
    }

    /**
     * Writes what the import is doing. [chapter] is the chapter being worked on, from one, and how
     * many the step goes through, for the steps that go through the book chapter by chapter.
     */
    fun reportDocumentImport(
        id: String,
        operation: String,
        event: JSONObject? = null,
        chapter: Pair<Int, Int>? = null,
    ) = withLibraryLock {
        if (!importAttemptActive(id)) return@withLibraryLock
        val request = JSONObject(File(home, "imports/$id/request.json").readText())
        if (request.optString("mode") == "chapter") return@withLibraryLock
        val message =
            when (operation) {
                "document.capture" -> "Saving the local source"
                "document.extract" -> "Extracting text from your book"
                "document.prepare" -> "Preparing the complete reading text"
                "cast.segment",
                "cast.mentions",
                "cast.reconcile" -> "Finding chapters and character proposals"
                "cast.attribute" -> "Understanding character speech"
                else -> "Opening your book"
            }
        val status =
            JSONObject().put("state", "preparing").put("phase", operation).put("message", message)
        val previous =
            runCatching { JSONObject(File(home, "imports/$id/status.json").readText()) }
                .getOrDefault(JSONObject())
        if (previous.has("pages_total"))
            status
                .put("pages_done", previous.optLong("pages_done"))
                .put("pages_total", previous.getLong("pages_total"))
        if (operation == "document.extract" && event != null && event.has("total"))
            status
                .put("done", event.optLong("done"))
                .put("total", event.getLong("total"))
                .put("pages_done", event.optLong("done"))
                .put("pages_total", event.getLong("total"))
        when {
            operation == "document.extract" && event != null && event.has("total") ->
                status
                    .put("count_unit", "page")
                    .put("count_done", event.optLong("done"))
                    .put("count_total", event.getLong("total"))
            chapter != null ->
                status
                    .put("count_unit", "chapter")
                    .put("count_done", chapter.first.toLong())
                    .put("count_total", chapter.second.toLong())
        }
        if (status.has("count_unit")) {
            // For the time left on the shelf: when this count began, and how many units were
            // finished then (pages done; chapters before the one being worked on). The same
            // step counting on keeps its start.
            val finished = status.getLong("count_done") - if (chapter != null) 1 else 0
            val sameStep =
                previous.optString("count_unit") == status.getString("count_unit") &&
                    previous.optLong("count_total") == status.getLong("count_total") &&
                    previous.optString("message") == message &&
                    previous.has("count_started_at")
            status
                .put(
                    "count_started_at",
                    if (sameStep) previous.getLong("count_started_at")
                    else System.currentTimeMillis(),
                )
                .put(
                    "count_started_done",
                    if (sameStep) previous.optLong("count_started_done") else finished,
                )
        }
        atomic(File(home, "imports/$id/status.json"), status.toString().toByteArray())
        onImportStatus?.invoke(status)
    }

    /** Told each step the import writes; the import worker turns it into its notice. */
    @Volatile var onImportStatus: ((JSONObject) -> Unit)? = null

    fun cancelDocumentImport(id: String): Boolean = withLibraryLock {
        val request =
            runCatching { JSONObject(File(home, "imports/$id/request.json").readText()) }
                .getOrNull() ?: return@withLibraryLock false
        if (request.optString("mode") == "chapter" || !importAttemptActive(id))
            return@withLibraryLock false
        val state =
            runCatching {
                    JSONObject(File(home, "imports/$id/status.json").readText()).optString("state")
                }
                .getOrDefault("")
        if (state !in setOf("queued", "preparing", "waiting")) return@withLibraryLock false
        atomic(File(home, "imports/$id/terminal"), byteArrayOf())
        atomic(
            File(home, "imports/$id/status.json"),
            JSONObject()
                .put("state", "cancelled")
                .put("message", "Import cancelled. Your saved books and recordings are unchanged.")
                .toString()
                .toByteArray(),
        )
        true
    }

    fun markImportStarted(id: String) = withLibraryLock {
        check(importAttemptActive(id)) { "This import request has ended." }
        atomic(
            File(home, "active-import.json"),
            JSONObject()
                .put("id", id)
                .put("pid", android.os.Process.myPid())
                .toString()
                .toByteArray(),
        )
    }

    fun terminateImportAttempt(id: String): Boolean = withLibraryLock {
        val active = importAttemptActive(id)
        atomic(File(home, "imports/$id/terminal"), byteArrayOf())
        val reportedState =
            runCatching {
                    JSONObject(File(home, "imports/$id/status.json").readText()).optString("state")
                }
                .getOrDefault("")
        if (reportedState !in setOf("cancelled", "error"))
            atomic(
                File(home, "imports/$id/status.json"),
                JSONObject()
                    .put("state", "error")
                    .put(
                        "message",
                        "Book preparation was interrupted. Import again to resume from verified local artifacts.",
                    )
                    .toString()
                    .toByteArray(),
            )
        active
    }

    fun archiveBook(id: String) = withLibraryLock {
        require(id.matches(Regex("[A-Za-z0-9_-]+")))
        atomic(File(booksHome, "$id.archived"), byteArrayOf())
        if (currentBookId() == id) {
            bookFile.delete()
            File(home, "playlist.json").delete()
            File(home, "preparation.json").delete()
        }
    }

    /** Deleting books for good and sweeping the store ([LibraryDeletion]). */
    internal val deletion: LibraryDeletion by lazy { LibraryDeletion(home, deletionHost) }

    private val deletionHost =
        object : LibraryDeletion.Host {
            override fun <T> locked(action: () -> T): T = withLibraryLock(action)

            override fun currentBookId(): String? = this@NativeComposition.currentBookId()

            override fun stopPreparation() {
                context.stopService(android.content.Intent(context, PreparationService::class.java))
                awaitExit(
                    "preparation",
                    "This story is still stopping its preparation. Try again in a moment.",
                )
            }

            override fun stopImport() {
                ChapterPipeline.cancelImport(this@NativeComposition)
                awaitExit("import", "This story's import is still stopping. Try again in a moment.")
            }

            private fun awaitExit(worker: String, message: String) {
                try {
                    kotlinx.coroutines.runBlocking { ChapterPipeline.awaitExit(context, worker) }
                } catch (_: kotlinx.coroutines.TimeoutCancellationException) {
                    error(message)
                }
            }

            override fun workersRunning(): Boolean = this@NativeComposition.workersRunning()

            override fun forget(bookId: String) {
                requireFeature(LibraryDeletion.CONDUCTOR_FEATURE)
                conductor(JSONObject().put("action", "forget_book").put("book_id", bookId))
            }

            override fun conductorDigests(): Set<String> {
                requireFeature(LibraryDeletion.CONDUCTOR_FEATURE)
                val list =
                    conductor(JSONObject().put("action", "referenced_digests"))
                        .getJSONArray("sha256")
                return (0 until list.length()).map { list.getString(it) }.toSet()
            }

            override fun remoteRoute(bookId: String): String? {
                // Nothing is read, and no client built, on a phone that never paired a server.
                if (!pairingExists()) return null
                val record = File(booksHome, "$bookId.json")
                if (!record.exists()) return null
                val route =
                    runCatching { StageRoute.parse(readBook(record).optJSONObject("route")) }
                        .getOrNull()
                        // A record that cannot be read may have gone to the server: it is asked,
                        // with the
                        // pairing now current, rather than left there.
                        ?: return serverFacts.paired()?.second
                if (route.remote.isEmpty()) return null
                return route.pairingId.orEmpty()
            }

            override fun forgetRemote(bookId: String, pairingId: String) {
                if (!pairingExists()) return
                val facts = serverFacts
                // A server this book was not sent to is not told anything.
                if (facts.paired()?.second != pairingId) return
                facts.deleteBook(bookId, pairingId)
            }

            override fun attemptRunning(attempt: String): Boolean =
                importAttemptActive(attempt) && workersRunning()

            override fun outsideFiles(): List<File> =
                File(context.noBackupFilesDir, "companion")
                    .walkTopDown()
                    .filter { it.isFile }
                    .toList()

            override fun modelDigests(): Set<String> = ModelPacks(context).allDigests()
        }

    /**
     * Whether a preparation, an import or a model setup runs in its worker now, or was just asked
     * for: a requested import still queued or preparing, or a preparation reported in the last two
     * minutes, whose worker may not have started yet.
     */
    internal fun workersRunning(): Boolean {
        if (
            listOf("preparation", "import", "modelsetup").any {
                ChapterPipeline.running(context, it)
            }
        )
            return true
        val recent = System.currentTimeMillis() - 2 * 60_000L
        val requested =
            runCatching {
                    JSONObject(File(home, "requested-import.json").readText()).getString("id")
                }
                .getOrNull()
        if (requested != null && importAttemptActive(requested)) {
            val status = File(home, "imports/$requested/status.json")
            val state =
                runCatching { JSONObject(status.readText()).optString("state") }.getOrDefault("")
            if (state in setOf("queued", "preparing", "waiting") && status.lastModified() > recent)
                return true
        }
        val preparation = File(home, "preparation.json")
        val preparing =
            runCatching { JSONObject(preparation.readText()).optString("state") == "preparing" }
                .getOrDefault(false)
        return preparing && preparation.lastModified() > recent
    }

    /**
     * Deletes [id] for good and gives its storage back ([LibraryDeletion.delete]). Its preparation
     * is stopped first when it is the open book. Blocking: call it off the main thread.
     */
    internal fun deleteBook(id: String): LibraryDeletion.Sweep {
        require(id.matches(Regex("[A-Za-z0-9_-]+")))
        return deletion.delete(id).also { presentationChanges.incrementAndGet() }
    }

    /** Every digest the Conductor's rows name (`referenced_digests`), as a sweep reads them. */
    internal fun deletionDigests(): Set<String> = deletionHost.conductorDigests()

    /** Finishes a deletion cut short and a sweep put off while a worker ran. Blocking. */
    internal fun sweepIfPending(): LibraryDeletion.Sweep? = deletion.resume()

    private fun <T> withLibraryLock(action: () -> T): T =
        synchronized(libraryLock) {
            java.io.RandomAccessFile(File(home, "library.lock"), "rw").use { file ->
                file.channel.lock().use { action() }
            }
        }

    fun restoreBook(id: String) {
        require(id.matches(Regex("[A-Za-z0-9_-]+")))
        File(booksHome, "$id.archived").delete()
    }

    fun storageBytes(): Long = home.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    fun requireStorage(bytesToWrite: Long = 0) {
        check(
            home.usableSpace >= STORAGE_RESERVE &&
                bytesToWrite.coerceAtLeast(0) <= home.usableSpace - STORAGE_RESERVE
        ) {
            "Device storage is low. Free space in Android settings, then retry. Existing books and recordings remain saved."
        }
    }

    /** Explicit listener acceptance of one source-evidenced proposal; never merges by name. */
    /** How many times this host reconciled a cast to accept characters (tests count them). */
    @Volatile internal var castReconciles = 0

    fun acceptCharacterProposal(bookId: String, candidateId: String): String =
        acceptCharacterProposals(bookId, listOf(candidateId)).single()

    /**
     * Accepts every candidate in [candidateIds] that the book has not bound, from one
     * reconciliation, and returns each one's logical character, in order. `cast.reconcile` builds
     * its candidates from the book's mention sets alone; the accepted cast only becomes the
     * proposal's base. So one reconciliation gives the candidates that one per character gave, and
     * one acceptance binds them all: the same characters, aliases and voices, from one reading of
     * the whole book's mentions instead of one per character (4–11 s each on a phone for a long
     * book; whisperbook-speaker-model, phase 4, step 5).
     */
    /**
     * What `cast.reconcile` is sent to accept characters: every mention set of [candidates], and
     * the accepted cast.
     */
    private fun reconcilePayload(candidates: JSONObject, accepted: JSONObject?): JSONObject =
        JSONObject()
            .put(
                "mention_sets",
                JSONArray(WindowPlanningInputs.mentionSets(objectFile(candidates).bufferedReader())),
            )
            .apply { accepted?.let { put("accepted_cast", it) } }

    /**
     * Fills the Cast library's caches in this process for the reconciliation that accepting
     * [bookId]'s next characters will run: its mention sets' closures verified and its reading book
     * decoded (`wb_cast_warm`, Cast 1.5.4). Writes nothing. The first reconciliation in a process
     * took 15–16 s on a phone for a long book, against 4–5 s once warm (whisperbook-speaker-model,
     * phase 4, step 5). Returns Cast's answer, `ok` false where the library has no warm-up.
     */
    internal fun warmCastReconcile(bookId: String): JSONObject {
        val saved = savedBook(bookId)
        // A server runs this book's Cast: nothing to warm in this process.
        if (Stage.CAST in StageRoute.parse(saved.optJSONObject("route")).remote)
            return JSONObject().put("ok", false)
        val candidates = saved.getJSONObject("candidates")
        val head = windowHeadOrNull(bookId)
        val accepted =
            head?.takeIf { it.optLong("cast_revision") > 0 }?.optJSONObject("cast_snapshot_ref")
        val request =
            JSONObject()
                .put("operation_id", "cast.reconcile")
                .put("payload", reconcilePayload(candidates, accepted))
        return NativeTiming.measure(context, "warm", operation = "cast.reconcile") {
            JSONObject(NativeBridge.warm("cast", store.path, request.toString()))
        }
    }

    fun acceptCharacterProposals(bookId: String, candidateIds: List<String>): List<String> {
        val book = savedBook(bookId)
        val originalRef = book.getJSONObject("candidates")
        val wanted =
            candidateIds.distinct().associateWith { candidateId ->
                WindowPlanningInputs.candidate(
                    objectFile(originalRef).bufferedReader(),
                    candidateId,
                ) ?: error("This character proposal is unavailable.")
            }
        repeat(3) { attempt ->
            val snapshot =
                observeForUi(bookId, boundedBeforeScript = true).getJSONObject("snapshot")
            fun change(kind: String, payload: JSONObject): JSONObject =
                if (WindowReader.isWindowView(snapshot)) commandBounded(bookId, kind, payload)
                else command(bookId, kind, payload)
            val head = windowHeadOrNull(bookId)
            val windowBindings =
                if (WindowReader.isWindowView(snapshot) && head != null)
                    windowItems(head, "candidate_bindings").toList()
                else emptyList()
            fun bound(candidateId: String): String? =
                windowBindings
                    .firstOrNull { it.getString("candidate_id") == candidateId }
                    ?.getString("logical_character_id")
                    ?: snapshot.getJSONObject("candidate_bindings").optString(candidateId).takeIf {
                        it.isNotEmpty()
                    }
            val unbound = wanted.filterKeys { bound(it) == null }
            if (unbound.isEmpty()) return candidateIds.map { bound(it)!! }
            val accepted =
                if (snapshot.optLong("cast_revision") > 0)
                    head?.getJSONObject("cast_snapshot_ref")
                        ?: putJson(snapshot.getJSONObject("cast_snapshot"))
                else null
            val grants =
                closure(listOfNotNull(originalRef, accepted))
                    .distinctBy { it.getString("sha256") }
                    .toMutableList()
            castReconciles++
            val proposal =
                invoke(
                        "cast",
                        "cast.reconcile",
                        reconcilePayload(originalRef, accepted),
                        grants,
                        pinnedProfile = baselineProfile("cast", JSONObject()),
                        route = StageRoute.parse(book.optJSONObject("route")),
                        localScope = bookId,
                        requiredFeatures = emptyList(),
                    )
                    .first { it.getString("schema_id") == "whisperbook.cast_candidates" }
            grants.addAll(closure(proposal))
            val reconciled =
                unbound.mapValues { (candidateId, candidate) ->
                    WindowPlanningInputs.firstCandidate(objectFile(proposal).bufferedReader()) {
                        it.getString("candidate_id") == candidateId ||
                            canonical(it.getJSONArray("evidence")) ==
                                canonical(candidate.getJSONArray("evidence"))
                    }
                        ?: error(
                            "The character proposal changed. Reopen the passage before accepting it."
                        )
                }
            change(
                "accept_artifacts",
                JSONObject()
                    .put("artifacts", JSONArray().put(proposal))
                    .put("input_artifacts", JSONArray(grants)),
            )
            val fresh = observeForUi(bookId, boundedBeforeScript = true).getJSONObject("snapshot")
            try {
                change(
                    "accept_cast",
                    JSONObject()
                        .put("proposal", proposal)
                        .put("base_revision", fresh.getLong("revision"))
                        .put(
                            "characters",
                            JSONArray(
                                unbound.map { (candidateId, candidate) ->
                                    JSONObject()
                                        .put(
                                            "candidate_id",
                                            reconciled
                                                .getValue(candidateId)
                                                .getString("candidate_id"),
                                        )
                                        .put("logical_character_id", "character-$candidateId")
                                        .put("aliases", candidate.getJSONArray("labels"))
                                }
                            ),
                        ),
                )
                val assignmentRef =
                    book.optJSONObject("voice_assignment")
                        ?: run {
                            val scripts = fresh.getJSONObject("script_refs")
                            scripts.keys().asSequence().firstOrNull()?.let {
                                artifact(scripts.getJSONObject(it))
                                    .optJSONObject("voice_assignment")
                            }
                        }
                val assignments =
                    assignmentRef
                        ?.let { ReaderLibrary.objects(artifact(it).optJSONArray("assignments")) }
                        .orEmpty()
                for (candidateId in unbound.keys) {
                    val suggestedVoice =
                        assignments
                            .firstOrNull { it.optString("candidate_id") == candidateId }
                            ?.optString("voice_id")
                    if (!suggestedVoice.isNullOrEmpty())
                        change(
                            "set_voice",
                            JSONObject()
                                .put("logical_character_id", "character-$candidateId")
                                .put("voice_id", suggestedVoice),
                        )
                }
                return candidateIds.map { bound(it) ?: "character-$it" }
            } catch (failure: IllegalStateException) {
                if (attempt == 2) throw failure
            }
        }
        error("The cast changed while accepting this proposal. Try again.")
    }

    /**
     * Each accepted candidate's binding, read afresh and keyed by the book's own candidate ids: a
     * window book's pages at the current head (each row names the cast_candidates it was accepted
     * under), a whole snapshot's map otherwise (under the book's candidates). Null when the library
     * moved while it was read.
     */
    internal fun candidateBindings(
        bookId: String,
        snapshot: JSONObject,
    ): Map<String, SamePerson.Bound>? =
        runCatching {
                val book = savedBook(bookId)
                val own = book.getJSONObject("candidates")
                val raw =
                    if (WindowReader.isWindowView(snapshot))
                        windowItems(windowHead(bookId), "candidate_bindings")
                            .associate {
                                it.getString("candidate_id") to
                                    SamePerson.Bound(
                                        it.getString("logical_character_id"),
                                        it.getString("candidate_id"),
                                        it.optJSONObject("cast_candidates") ?: own,
                                    )
                            }
                    else {
                        val bindings = snapshot.optJSONObject("candidate_bindings") ?: JSONObject()
                        bindings.keys().asSequence().associateWith {
                            SamePerson.Bound(bindings.getString(it), it, own)
                        }
                    }
                SamePerson.resolve(raw, artifact(own), own.getString("sha256")) { artifact(it) }
            }
            .getOrNull()

    /**
     * Rebinds the description [description] (the book's candidate id) to the character [target]
     * names from the bindings, and returns the logical id the description had. The whole read of the
     * bindings, the reconcile, `accept_artifacts` and `accept_cast` is one attempt, tried again when
     * the library moves under it or refuses a step; "Same person" and its undo both come here.
     */
    internal fun rebindDescription(
        bookId: String,
        description: String,
        target: (Map<String, SamePerson.Bound>) -> String,
    ): String =
        SamePerson.retrying(3, { CommandRetry.pauseAfter("accept_cast", it) }) {
            val snapshot =
                observeForUi(bookId, boundedBeforeScript = true).getJSONObject("snapshot")
            val bound =
                candidateBindings(bookId, snapshot) ?: throw WindowReader.RevisionChanged()
            val d = bound[description] ?: throw IllegalArgumentException("This character is not accepted yet.")
            rebindCandidate(bookId, d.castCandidates, d.candidateId, target(bound))
            d.logical
        }

    /**
     * One attempt of "Same person": binds the description's binding [candidateId] (the id it was
     * accepted under, in [castCandidates]) to the named character [logicalCharacterId] with one
     * `accept_cast`. The Conductor refuses a proposal whose base_cast is not the current accepted
     * cast (`stale_proposal`, seen on a real book), so the book's candidates are reconciled against
     * the accepted cast first, as accepting a character is, and the binding is sent over that
     * proposal under the id it has there. The Conductor then gives every line of the description
     * the named character and voice, and prepares the lines already prepared again. `character-D`
     * stays, bound to nothing, so binding it back is the same call with its own id.
     */
    internal fun rebindCandidate(
        bookId: String,
        castCandidates: JSONObject,
        candidateId: String,
        logicalCharacterId: String,
    ) {
        val book = savedBook(bookId)
        val originalRef = book.getJSONObject("candidates")
        val wanted =
            WindowPlanningInputs.candidate(objectFile(castCandidates).bufferedReader(), candidateId)
                ?: error("This character proposal is unavailable.")
        val snapshot = observeForUi(bookId, boundedBeforeScript = true).getJSONObject("snapshot")
        fun change(kind: String, payload: JSONObject): JSONObject =
            if (WindowReader.isWindowView(snapshot)) commandBounded(bookId, kind, payload)
            else command(bookId, kind, payload)
        val head = windowHeadOrNull(bookId)
        val accepted =
            if (snapshot.optLong("cast_revision") > 0)
                head?.getJSONObject("cast_snapshot_ref")
                    ?: putJson(snapshot.getJSONObject("cast_snapshot"))
            else null
        val grants =
            closure(listOfNotNull(originalRef, accepted))
                .distinctBy { it.getString("sha256") }
                .toMutableList()
        castReconciles++
        val proposal =
            invoke(
                    "cast",
                    "cast.reconcile",
                    reconcilePayload(originalRef, accepted),
                    grants,
                    pinnedProfile = baselineProfile("cast", JSONObject()),
                    route = StageRoute.parse(book.optJSONObject("route")),
                    localScope = bookId,
                    requiredFeatures = emptyList(),
                )
                .first { it.getString("schema_id") == "whisperbook.cast_candidates" }
        grants.addAll(closure(proposal))
        val reconciled =
            WindowPlanningInputs.firstCandidate(objectFile(proposal).bufferedReader()) {
                it.getString("candidate_id") == candidateId ||
                    canonical(it.getJSONArray("evidence")) ==
                        canonical(wanted.getJSONArray("evidence"))
            }
                ?: error("The character proposal changed. Reopen the passage before accepting it.")
        change(
            "accept_artifacts",
            JSONObject()
                .put("artifacts", JSONArray().put(proposal))
                .put("input_artifacts", JSONArray(grants)),
        )
        val fresh = observeForUi(bookId, boundedBeforeScript = true).getJSONObject("snapshot")
        SamePerson.rebind(
            send = { kind, payload -> change(kind, payload) },
            revision = { fresh.getLong("revision") },
            castCandidates = proposal,
            description = reconciled.getString("candidate_id"),
            namedLogicalId = logicalCharacterId,
        )
    }

    fun artifact(ref: JSONObject): JSONObject = JSONObject(objectFile(ref).readText())

    private val catalogPacks by lazy { ModelPacks(context) }

    /**
     * A catalog model file this phone does not hold (a remote stage's pack); a present file is
     * never one.
     */
    private fun absentCatalogModel(ref: JSONObject): Boolean {
        val sha = ref.optString("sha256")
        return ref.optString("schema_id") == "whisperbook.model_asset" &&
            sha.matches(Regex("[a-f0-9]{64}")) &&
            !File(store, "objects/$sha").exists() &&
            catalogPacks.catalogAsset(sha, ref.getLong("byte_length"))
    }

    private val grantDiscovery by lazy { GrantDiscovery(::objectFile) }

    /**
     * What [book] may be granted without holding the file: a model file of the pinned profile of a
     * stage its route runs remotely (its Cast profile; its Voice pack's catalog files), if absent
     * from the store and in a bundled catalog. A book with no route gets nothing, as ever.
     */
    internal fun unheldModels(book: JSONObject): (JSONObject) -> Boolean {
        val remote = StageRoute.parse(book.optJSONObject("route")).remote
        val pinned = mutableSetOf<Pair<String, Long>>()
        fun pin(assets: List<JSONObject>) =
            assets.forEach { pinned.add(it.getString("sha256") to it.getLong("byte_length")) }
        if (Stage.CAST in remote)
            pin(
                ReaderLibrary.objects(
                    book.optJSONObject("cast_profile")?.optJSONArray("model_assets")
                )
            )
        if (Stage.VOICE in remote) {
            val lang = book.getString("language")
            val activePack = catalogPacks.activeVoicePack(lang) ?: catalogPacks.packOrNull("voice")
            if (activePack != null) pin(activePack.refs)
        }
        if (pinned.isEmpty()) return { false }
        return { ref ->
            ref.optString("sha256") to ref.optLong("byte_length", -1) in pinned &&
                absentCatalogModel(ref)
        }
    }

    internal fun operationGrants(
        payload: JSONObject,
        unheld: (JSONObject) -> Boolean = { false },
    ): List<JSONObject> =
        NativeTiming.measure(context, "grants") {
            grantDiscovery.discover(ArtifactReferences.scan(payload.toString().reader()), unheld)
        }

    internal fun operationGrants(
        operation: String,
        payload: JSONObject,
        unheld: (JSONObject) -> Boolean = { false },
    ): List<JSONObject> =
        NativeTiming.measure(context, "grants", operation = operation) {
            DereferencedGrants.resolve(operation, payload, ::artifact) {
                grantDiscovery.discover(ArtifactReferences.scan(payload.toString().reader()), unheld)
            }
        }

    fun objectFile(ref: JSONObject): File {
        val sha = ref.getString("sha256")
        require(sha.matches(Regex("[a-f0-9]{64}")))
        val file = File(store, "objects/$sha")
        require(VerifiedObjects.process.verified(file, sha, ref.getLong("byte_length"))) {
            "Artifact integrity check failed"
        }
        return file
    }

    /**
     * Resolve only an explicitly accepted root's verified transitive closure, never the whole
     * store.
     */
    fun closure(root: JSONObject, unheld: (JSONObject) -> Boolean = { false }): List<JSONObject> {
        return NativeTiming.measure(context, "closure") {
            grantDiscovery.discover(ArtifactReferences.scan(root.toString().reader()), unheld)
        }
    }

    internal fun closure(
        roots: List<JSONObject>,
        unheld: (JSONObject) -> Boolean = { false },
    ): List<JSONObject> =
        NativeTiming.measure(context, "closure") { grantDiscovery.discover(roots, unheld) }

    fun put(bytes: ByteArray, schema: String, media: String, version: Int = 2): JSONObject {
        val sha = digest(bytes)
        val file = File(store, "objects/$sha")
        if (!file.exists()) atomic(file, bytes)
        else {
            require(file.readBytes().contentEquals(bytes))
            // Reused now: a sweep's grace period ([LibraryDeletion.GRACE_MS]) keeps it.
            file.setLastModified(System.currentTimeMillis())
        }
        return JSONObject()
            .put("schema_id", schema)
            .put("schema_version", version)
            .put("sha256", sha)
            .put("media_type", media)
            .put("byte_length", bytes.size)
    }

    /** Streams an artifact directly into CAS while hashing incrementally (zero full-file heap copy). */
    fun putStream(input: InputStream, schema: String, media: String, version: Int = 2): JSONObject {
        val objectsDir = File(store, "objects").apply { mkdirs() }
        val temp = File(objectsDir, ".stream.${UUID.randomUUID()}.tmp")
        val md = MessageDigest.getInstance("SHA-256")
        var total = 0L
        try {
            input.use { src ->
                FileOutputStream(temp).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = src.read(buf)
                        if (n < 0) break
                        md.update(buf, 0, n)
                        out.write(buf, 0, n)
                        total += n
                    }
                    out.flush()
                    out.fd.sync()
                }
            }
            val sha = md.digest().joinToString("") { "%02x".format(it) }
            val dest = File(objectsDir, sha)
            if (!dest.exists()) {
                check(temp.renameTo(dest)) { "Could not commit streamed CAS object." }
            } else {
                temp.delete()
                dest.setLastModified(System.currentTimeMillis())
            }
            return JSONObject()
                .put("schema_id", schema)
                .put("schema_version", version)
                .put("sha256", sha)
                .put("media_type", media)
                .put("byte_length", total)
        } finally {
            if (temp.exists()) temp.delete()
        }
    }

    /** Writes a JSON artifact under the version it states, which its reference must name too. */
    fun putJson(value: JSONObject): JSONObject =
        put(
            canonical(value).toByteArray(),
            value.getString("schema_id"),
            "application/json",
            jsonVersion(value),
        )

    /**
     * Projects one chapter from [readingData] into a normative Contracts v2.0
     * `whisperbook.chapter_slice` artifact matching `whisperbook-conductor/src/analysis.rs`
     * byte-for-byte (ADR 0023 O(chapter) memory).
     */
    internal fun chapterSlice(readingData: JSONObject, chapterId: String): JSONObject {
        val chapters = readingData.getJSONArray("chapters")
        var target: JSONObject? = null
        for (i in 0 until chapters.length()) {
            val c = chapters.getJSONObject(i)
            if (c.getString("chapter_id") == chapterId) {
                target = c
                break
            }
        }
        val chapter = target ?: error("Chapter not found in reading_book: $chapterId")
        val blockIds = chapter.getJSONArray("block_ids")
        val wanted = HashSet<String>(blockIds.length())
        for (i in 0 until blockIds.length()) wanted.add(blockIds.getString(i))
        val byId = HashMap<String, JSONObject>(wanted.size)
        val allBlocks = readingData.getJSONArray("blocks")
        for (i in 0 until allBlocks.length()) {
            val b = allBlocks.getJSONObject(i)
            val id = b.getString("block_id")
            if (id in wanted) byId[id] = b
        }
        val projected = JSONArray()
        val sliceKeys =
            listOf("block_id", "text", "role", "language", "language_ranges", "style_ranges")
        for (i in 0 until blockIds.length()) {
            val id = blockIds.getString(i)
            val src = byId[id] ?: error("Chapter $chapterId names absent block $id")
            val item = JSONObject()
            for (k in sliceKeys) {
                if (src.has(k) && !src.isNull(k)) item.put(k, src.get(k))
            }
            projected.put(item)
        }
        return putJson(
            JSONObject()
                .put("schema_id", "whisperbook.chapter_slice")
                .put("schema_version", 2)
                .put("chapter_id", chapterId)
                .put("title", chapter.getString("title"))
                .put("language", readingData.getString("language"))
                .put("extent", "chapter")
                .put("blocks", projected)
        )
    }

    /** Freeze one stage before a parallel region; execution performs no grant/catalog discovery. */
    internal fun preparedInvocation(
        module: String,
        operation: String,
        payload: JSONObject,
        inputs: List<JSONObject>,
        settings: JSONObject,
        pinnedProfile: JSONObject,
        route: StageRoute = StageRoute.LOCAL,
        localScope: String? = null,
    ): () -> List<JSONObject> {
        val frozenPayload = payload.toString()
        val frozenInputs = JSONArray(inputs).toString()
        val frozenSettings = settings.toString()
        val frozenProfile = pinnedProfile.toString()
        return {
            invoke(
                module,
                operation,
                JSONObject(frozenPayload),
                ReaderLibrary.objects(JSONArray(frozenInputs)),
                JSONObject(frozenSettings),
                pinnedProfile = JSONObject(frozenProfile),
                route = route,
                localScope = localScope,
            )
        }
    }

    /**
     * The stages this app can run itself, and the ones a paired server runs; tests replace them.
     */
    internal var localStages: Stages = LocalStages(this)
    private var remoteOverride: Stages? = null
    internal var remoteClientBuilds = 0
    private val realRemoteClient by lazy {
        remoteClientBuilds++
        CompanionClient(context)
    }
    private val realRemoteStages by lazy { RemoteStages(this, realRemoteClient) }
    /** Built on first remote use, so a book with no route never touches the companion's folder. */
    internal var remoteStages: Stages
        get() = remoteOverride ?: realRemoteStages
        set(value) {
            remoteOverride = value
        }

    /**
     * How many times routing asked about capability or the server; none for a book with no route.
     */
    internal var routingChecks = 0
    /**
     * Set by a service that waits for a server: a step that must wait is tried again, not failed.
     */
    @Volatile internal var serverWait: ServerWait? = null

    /** Asks the paired server what it holds again, as a retry after a wait must. */
    internal fun refreshServerCapabilities() {
        if (remoteOverride == null) realRemoteClient.refreshCapabilities()
    }

    /** What the paired server says it can do; tests replace it. */
    internal var serverFactsOverride: ServerFacts? = null
    private val realServerFacts by lazy { ClientFacts(realRemoteClient) }
    internal val serverFacts: ServerFacts
        get() = serverFactsOverride ?: realServerFacts

    /**
     * The server the listener may choose for a new import in [language], and what it would run:
     * every stage it holds the models for when it lets this phone own books, whatever this phone
     * holds ([RemoteImport.Offer.needed] marks what this phone cannot run, all "Add a story"
     * offers). Asks the server (blocking); null when there is no offer. Sends no book.
     */
    internal fun remoteOffer(language: String): RemoteImport.Offer? {
        if (!pairingExists()) return null
        val facts = serverFacts
        val paired = facts.paired() ?: return null
        try {
            facts.refresh()
            if (!facts.ownBooks()) return null
            val packs = ModelPacks(context)
            val castModule =
                CastRouting.module(
                    language,
                    packs::selected,
                    packs::installed,
                    CastRouting.npuDevice(CastRouting.deviceSoc()),
                    CastRouting.gpuDevice(CastRouting.deviceSocManufacturer()),
                )
            return RemoteImport.offer(
                ServerName.of(paired.first),
                language,
                paired.second,
                castLocal = castModule != null && packs.installed(castModule),
                voiceLocal =
                    packs.activeVoicePack(language)?.let { packs.installed(it.packId) }
                        ?: packs.installed(VoiceRouting.moduleForLanguage(language)),
                castHeld =
                    RemoteImport.castModule(language) {
                        facts.holds(packs.pinnedProfile(it, JSONObject()))
                    } != null,
                voiceHeld =
                    language == "en" &&
                        packs.modelCatalog.voicePacks(language).any { pack ->
                            facts.holds(packs.pinnedProfile(pack.packId, JSONObject()))
                        },
            )
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (isInterruption(e)) throw java.util.concurrent.CancellationException("Interrupted")
            return null
        }
    }

    /**
     * The route an import takes: [chosen], less each stage the server cannot run now, and the Cast
     * pack it runs (taken from what the server holds, never from this phone's packs). The server is
     * asked again first. Throws, with nothing sent, when the paired server is not the one chosen,
     * cannot own books, or cannot be reached.
     */
    internal fun settleRoute(chosen: StageRoute, language: String): Pair<StageRoute, String?> {
        if (chosen.remote.isEmpty()) return StageRoute.LOCAL to null
        val facts = serverFacts
        val paired =
            facts.paired()
                ?: error(
                    "No server is paired. Pair one in Settings, or keep this import on the phone."
                )
        val name = ServerName.of(paired.first)
        check(chosen.pairingId == paired.second) {
            "The paired server changed. Choose $name again, or keep this import on the phone."
        }
        // A route stored before the listener accepted the use restrictions (or resumed from disk)
        // never reaches the server: nothing is sent.
        if (Stage.VOICE in chosen.remote) {
            val accepted =
                runCatching {
                        VoiceLicenceAcceptances(context)
                            .isAccepted(chosen.pairingId.orEmpty(), VoiceLicence.sha256(context))
                    }
                    .getOrDefault(false)
            check(accepted) {
                "Accept Supertonic 3's use restrictions for $name before its voice is used. Choose $name again, or keep this import on the phone."
            }
        }
        try {
            facts.refresh()
            check(facts.ownBooks()) { "$name cannot take books from this phone." }
            val packs = ModelPacks(context)
            val castModule =
                if (Stage.CAST in chosen.remote)
                    RemoteImport.castModule(language) {
                        facts.holds(packs.pinnedProfile(it, JSONObject()))
                    }
                else null
            val voice =
                Stage.VOICE in chosen.remote &&
                    language == "en" &&
                    facts.holds(packs.pinnedProfile("voice", JSONObject()))
            // A stage the listener chose that the server cannot run now is not quietly moved here.
            val lacking =
                listOfNotNull(
                    "character".takeIf { Stage.CAST in chosen.remote && castModule == null },
                    "voice".takeIf { Stage.VOICE in chosen.remote && language == "en" && !voice },
                )
            check(lacking.isEmpty()) {
                "$name no longer holds the ${lacking.joinToString(" and ")} models for this import. Choose again, or keep it on the phone."
            }
            val stages =
                setOfNotNull(Stage.CAST.takeIf { castModule != null }, Stage.VOICE.takeIf { voice })
            return (RemoteImport.route(language, stages, paired.second) ?: StageRoute.LOCAL) to
                castModule
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (e: java.io.IOException) {
            if (isInterruption(e)) throw java.util.concurrent.CancellationException("Interrupted")
            // A token or certificate the server refuses needs a new pairing; another answer is the
            // server's refusal, named by its code; only no answer is "cannot reach".
            throw RemoteErrors.startFailure(
                name,
                RemoteErrors.statusOf(e),
                (e as? CompanionClient.HttpException)
                    ?.response
                    ?.optJSONObject("error")
                    ?.optString("code"),
                e,
            )
        }
    }

    /**
     * Before the paired server is forgotten or replaced by another client's pairing: asks it now to
     * delete every copy still owed to it. Returns how many stories' copies stay there; 0 when none
     * is paired or nothing is owed (then nothing is built or sent).
     */
    internal fun sendOwedDeletions(): Int {
        if (!pairingExists()) return 0
        val pairing = serverFacts.paired()?.second ?: return 0
        return deletion.sendOwed(pairing)
    }

    /** Whether a server was ever paired here (a file check; builds nothing). */
    private fun pairingExists(): Boolean =
        serverFactsOverride != null ||
            File(context.noBackupFilesDir, "companion/connection.enc").exists()

    /**
     * The paired server's host, for what the listener is told, or "the server" when none is paired.
     */
    internal fun serverNameForRoute(): String = pairedServerName()

    /**
     * Whether the paired server keeps a copy of a story's text: true unless it lists a job
     * retention (Companion 0.3.0 and later hold it only while they prepare it, ADR 0021), and true
     * when it cannot be asked, the cautious answer.
     */
    internal fun serverKeepsCopies(): Boolean =
        runCatching { !realRemoteClient.releasesJobs() }.getOrDefault(true)

    private fun pairedServerName(): String =
        runCatching { realRemoteClient.connectionSummary()?.endpoint }
            .getOrNull()
            ?.let { ServerName.of(it) } ?: "the server"

    /**
     * Where [module]'s next step of a book with [route] runs now. A book with no route is local
     * without asking anything.
     */
    internal fun stageWhere(module: String, route: StageRoute, pinnedProfile: JSONObject?): Where {
        val stage = Stage.values().firstOrNull { it.module == module }
        if (stage == null || stage !in route.remote) return Where.LOCAL
        return routeStage(stage, route, module, pinnedProfile, reachable = true)
    }

    /**
     * Where a routed [stage] runs now: on its server, or [Where.WAIT] for it. A server that no
     * longer accepts this pairing stops the step with [PairAgain], and a story of a server that is
     * no longer paired with [RouteUnpaired]: waiting would not help either. Nothing moves to this
     * phone on its own (ADR 0021, Q7).
     */
    private fun routeStage(
        stage: Stage,
        route: StageRoute,
        module: String,
        pinnedProfile: JSONObject?,
        reachable: Boolean,
    ): Where {
        // A story's stages go only to the server it was imported with: another server paired since
        // (or none) holds nothing of it, and waiting cannot bring that server back.
        if (!routePaired(route)) throw RouteUnpaired()
        return StageRouting.where(stage, route, reachable, serverHolds(stage, pinnedProfile))
    }

    /**
     * Whether [route] is the current pairing's: its pairing id is the paired server's. A pairing
     * that cannot be read is not it (nothing could be sent without it anyway): the step runs here,
     * or stops, instead of waiting for a server it cannot reach.
     */
    private fun routePaired(route: StageRoute): Boolean {
        val current =
            try {
                serverFacts.paired()
            } catch (e: java.util.concurrent.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (isInterruption(e))
                    throw java.util.concurrent.CancellationException("Interrupted")
                return false
            }
        return current != null && route.pairingId != null && current.second == route.pairingId
    }

    /**
     * Whether the paired server holds what the pinned profile needs: its model files, and for Voice
     * never a French voice. A server that cannot be asked holds nothing. Only asked for routed
     * stages.
     */
    private fun serverHolds(stage: Stage, pinnedProfile: JSONObject?): Boolean {
        routingChecks++
        if (
            stage == Stage.VOICE &&
                pinnedProfile?.optString("profile_id") == Offload.FRENCH_VOICE_PROFILE
        )
            return false
        val assets = pinnedProfile?.optJSONArray("model_assets")
        if (pinnedProfile == null || assets == null || assets.length() == 0) return true
        return try {
            serverFacts.holds(pinnedProfile)
        } catch (e: java.util.concurrent.CancellationException) {
            throw e
        } catch (e: Exception) {
            // Not a server that is away: one that refuses this pairing is never waited for.
            if (RemoteErrors.needsPairing(e)) throw PairAgain(pairedServerName(), e)
            if (!isInterruption(e)) return false
            // Stopping the service ends a wait: keep the interrupt for whoever is sleeping next.
            Thread.currentThread().interrupt()
            throw java.util.concurrent.CancellationException("Interrupted while asking the server")
        }
    }

    fun invoke(
        module: String,
        operation: String,
        payload: JSONObject,
        inputs: List<JSONObject> = emptyList(),
        settings: JSONObject = JSONObject(),
        route: StageRoute = StageRoute.LOCAL,
        localScope: String? = null,
        pinnedProfile: JSONObject? = null,
        documentObserver: NativeDocumentObserver? = null,
        requiredFeatures: List<String> = emptyList(),
        onNativeStart: ((Int) -> Unit)? = null,
        /**
         * The passage this step belongs to: the first step records where it ran, and a later one
         * runs there too, or throws [PassageMoved] ([StageRouting.continuing]).
         */
        place: PassagePlace? = null,
    ): List<JSONObject> =
        NativeTiming.measure(context, "stage", operation = operation) {
            val stage = Stage.values().firstOrNull { it.module == module }
            val profileId = pinnedProfile?.optString("profile_id") ?: ""
            fun decide(reachable: Boolean): Where {
                val alone =
                    if (stage == null || stage !in route.remote) Where.LOCAL
                    else routeStage(stage, route, module, pinnedProfile, reachable)
                val madeAt = place?.madeAt ?: return alone
                return StageRouting.continuing(madeAt, alone) ?: throw PassageMoved(madeAt, alone)
            }
            fun execute(where: Where): JSONObject {
                val local = where == Where.LOCAL
                val executionProfile =
                    if (pinnedProfile != null)
                        JSONObject(pinnedProfile.toString()).apply {
                            val existingSem =
                                optJSONObject("semantic_settings")
                                    ?: optJSONObject("settings")
                                    ?: JSONObject()
                            val merged = JSONObject(existingSem.toString())
                            settings.keys().forEach { key ->
                                if (key != "num_threads" && key != "accelerator") {
                                    merged.put(key, settings.get(key))
                                }
                            }
                            remove("settings")
                            put("semantic_settings", merged)
                            if (local && module in setOf("voice", "cast")) {
                                val accel =
                                    when (optString("profile_id")) {
                                        CastRouting.NPU_PROFILE -> "npu"
                                        CastRouting.GPU_PROFILE -> "gpu"
                                        else -> "cpu"
                                    }
                                put("runtime_hints", PipelineGovernor.of(context).runtimeHints(accelerator = accel))
                            }
                        }
                    else if (local) profile(module, settings) else baselineProfile(module, settings)
                val granted =
                    (inputs +
                            (executionProfile.getJSONArray("model_assets").let { array ->
                                (0 until array.length()).map { array.getJSONObject(it) }
                            }))
                        .distinctBy { canonical(it) }
                val invocation =
                    JSONObject()
                        .put("execution_id", UUID.randomUUID().toString())
                        .put("attempt_id", UUID.randomUUID().toString())
                        .put(
                            "request",
                            JSONObject()
                                .put("operation_id", operation)
                                .put("operation_version", 2)
                                .put("payload", payload)
                                .put("input_artifacts", JSONArray(granted))
                                .put("required_features", JSONArray(requiredFeatures))
                                .put("execution_profile", executionProfile),
                        )
                val call =
                    StageCall(
                        localScope,
                        executionProfile.getString("profile_id"),
                        documentObserver,
                        onNativeStart,
                        pairingId =
                            route.pairingId.takeIf { stage != null && stage in route.remote },
                    )
                val started = android.os.SystemClock.elapsedRealtime()
                val result =
                    (if (local) localStages else remoteStages).execute(
                        module,
                        invocation,
                        granted,
                        call,
                    )
                // How long the stage took, here or on the server; never what it read or made.
                PhoneTelemetry.record(
                    context,
                    TelemetryName.STAGE_DURATION,
                    (android.os.SystemClock.elapsedRealtime() - started).toDouble(),
                ) {
                    it.copy(
                        component = module,
                        operationId = operation,
                        profileId = executionProfile.optString("profile_id"),
                    )
                }
                if (place != null && place.madeAt == null) place.madeAt = where
                return result
            }
            fun routed(): JSONObject {
                var where = decide(reachable = true)
                if (where == Where.WAIT) throw WaitingForServer(pairedServerName())
                return if (where == Where.REMOTE)
                    try {
                        execute(where)
                    } catch (e: ServerUnreachable) {
                        where = decide(reachable = false)
                        if (where == Where.WAIT) throw WaitingForServer(ServerName.of(e.server))
                        execute(where)
                    }
                else execute(where)
            }
            val waiter = serverWait
            val result = if (waiter != null) waiter.run(::routed) else routed()
            if (module == "voice" && operation in setOf("voice.synthesize", "voice.render")) {
                val observations = result.optJSONArray("quality_observations")
                val flagged =
                    ReaderLibrary.objects(observations).firstOrNull {
                        it.optString("code") in
                            setOf(
                                "mostly_silent_audio",
                                "near_full_scale_audio",
                                "implausible_duration",
                            )
                    }
                check(flagged == null) { "audio_quality: ${flagged?.optString("message")}" }
            }
            val refs = result.getJSONArray("output_refs")
            (0 until refs.length()).map { refs.getJSONObject(it) }
        }

    fun command(bookId: String, kind: String, payload: JSONObject = JSONObject()): JSONObject {
        if (kind != "open_book" && windowHeadOrNull(bookId)?.optString("script_mode") == "windowed")
            return commandBounded(bookId, kind, payload)
        when (kind) {
            "set_chapter_selection" -> requireFeature("conductor.chapter_selection.v1")
            "undo_correction" -> requireFeature("conductor.undo_correction.v1")
        }
        repeat(CommandRetry.ATTEMPTS) { attempt ->
            val revision =
                if (kind == "open_book") 0
                else observeForUi(bookId).getJSONObject("snapshot").getLong("revision")
            val receipt =
                conductor(
                    JSONObject()
                        .put("action", "command")
                        .put(
                            "command",
                            JSONObject()
                                .put("command_id", UUID.randomUUID().toString())
                                .put("book_id", bookId)
                                .put("expected_revision", revision)
                                .put("type", kind)
                                .put("payload", payload),
                        )
                )
            if (receipt.optBoolean("accepted")) return receipt
            val error = receipt.optJSONObject("error")
            val revisionConflict =
                CommandRetry.isRevisionConflict(
                    error?.optString("code"),
                    error?.optString("message"),
                )
            if (!revisionConflict || attempt == CommandRetry.ATTEMPTS - 1)
                throw IllegalStateException(
                    error?.optString("message") ?: "The library rejected this change."
                )
            CommandRetry.pauseAfter(kind, attempt)
        }
        error("The library changed while this action was being applied. Try again.")
    }

    /** UI-only bounded acknowledgement; worker/public command receipt behavior is unchanged. */
    internal fun commandForUi(
        bookId: String,
        kind: String,
        payload: JSONObject = JSONObject(),
    ): JSONObject {
        val head = windowHeadOrNull(bookId)
        return if (
            head != null &&
                (head.optString("script_mode") == "windowed" ||
                    head.getJSONObject("counts").getLong("utterances") == 0L)
        )
            commandBounded(bookId, kind, payload)
        else command(bookId, kind, payload)
    }

    fun work(bookId: String): JSONObject =
        conductor(JSONObject().put("action", "work").put("book_id", bookId))

    fun observe(bookId: String, cursor: Long = 0): JSONObject =
        conductor(
                JSONObject().put("action", "observe").put("book_id", bookId).put("cursor", cursor)
            )
            .also {
                val version = it.getJSONObject("snapshot").optInt("schema_version", 1)
                check(version in 1..2) { "This library snapshot requires a newer app." }
                if (version == 2) requireFeature("conductor.snapshot.v2")
            }

    fun observeForUi(
        bookId: String,
        cursor: Long = 0,
        windowCursor: JSONObject? = null,
        windowCollection: String = "utterances",
        chapterCursor: JSONObject? = null,
        auxiliaryCursor: JSONObject? = null,
        auxiliaryCollection: String? = null,
        knownHead: JSONObject? = null,
        boundedBeforeScript: Boolean = false,
        readingLead: Int = 0,
        keptStart: Long? = null,
        keptCount: Int = 0,
    ): JSONObject {
        knownHead?.let {
            require(
                it.optString("view_type") == "conductor.book_head" &&
                    it.optInt("schema_version") == 2 &&
                    it.getString("book_id") == bookId
            )
        }
        val head = knownHead ?: windowHeadOrNull(bookId)
        if (
            head != null &&
                (head.optString("script_mode") == "windowed" ||
                    (boundedBeforeScript &&
                        head.getJSONObject("counts").getLong("utterances") == 0L))
        )
            return JSONObject()
                .put(
                    "snapshot",
                    WindowReader(this)
                        .read(
                            head,
                            windowCursor,
                            windowCollection,
                            chapterCursor,
                            auxiliaryCursor,
                            auxiliaryCollection,
                            lead = readingLead,
                            keptStart = keptStart,
                            keptCount = keptCount,
                        ),
                )
        // UI callers consume the snapshot, not the accumulated event history. Keep the public
        // observe() path unchanged; a command racing this head can still return its newer events.
        val eventCursor = maxOf(cursor, head?.getLong("event_cursor") ?: cursor)
        return conductor(
                JSONObject()
                    .put("action", "observe")
                    .put("book_id", bookId)
                    .put("cursor", eventCursor),
                readingView = true,
            )
            .also {
                val version = it.getJSONObject("snapshot").optInt("schema_version", 1)
                check(version in 1..2) { "This library snapshot requires a newer app." }
                if (version == 2) requireFeature("conductor.snapshot.v2")
            }
    }

    internal fun windowHeadOrNull(bookId: String): JSONObject? =
        if (supportsFeature(WindowReader.FEATURE)) windowHead(bookId) else null

    internal fun windowHead(bookId: String): JSONObject {
        requireFeature(WindowReader.FEATURE)
        return conductor(
                JSONObject()
                    .put("action", "head")
                    .put("book_id", bookId)
                    .put("snapshot_versions", JSONArray().put(2))
                    .put("max_bytes", WindowReader.MAX_BYTES),
                bounded = true,
            )
            .also {
                check(
                    it.optString("view_type") == "conductor.book_head" &&
                        it.optInt("schema_version") == 2
                )
                check(it.has("planning_locator")) {
                    "This bounded reader requires an updated library."
                }
            }
    }

    internal fun windowPage(
        head: JSONObject,
        collection: String,
        chapter: String? = null,
        offset: Long = 0,
        maxItems: Int = 64,
        anchorLogicalId: String? = null,
    ): JSONObject =
        windowPageAt(
            head.getString("book_id"),
            head.getLong("revision"),
            collection,
            chapter,
            offset,
            maxItems,
            anchorLogicalId,
        )

    /** Revision can also come from an authoritative reset response; no synthetic head is needed. */
    internal fun windowPageAt(
        bookId: String,
        revision: Long,
        collection: String,
        chapter: String? = null,
        offset: Long = 0,
        maxItems: Int = 64,
        anchorLogicalId: String? = null,
    ): JSONObject {
        if (anchorLogicalId != null) {
            require(collection == "utterances" && offset == 0L)
            requireFeature(WindowReader.ANCHOR_FEATURE)
        }
        return conductor(
                JSONObject()
                    .put("action", "page")
                    .put("book_id", bookId)
                    .put("revision", revision)
                    .put("collection", collection)
                    .put("max_items", maxItems)
                    .put("max_bytes", WindowReader.MAX_BYTES)
                    .apply {
                        chapter?.let { put("chapter_id", it) }
                        anchorLogicalId?.let { put("anchor_logical_utterance_id", it) }
                        if (offset != 0L)
                            put(
                                "cursor",
                                JSONObject()
                                    .put("book_id", bookId)
                                    .put("revision", revision)
                                    .put("collection", collection)
                                    .put("chapter_id", chapter ?: JSONObject.NULL)
                                    .put("offset", offset),
                            )
                    },
                bounded = true,
            )
            .also {
                check(it.optString("view_type") == "conductor.book_page")
                check(it.getString("book_id") == bookId && it.getString("collection") == collection)
                check(it.getJSONArray("items").length() <= 64)
            }
    }

    internal fun observeForPlayback(bookId: String, currentId: String): JSONObject {
        val head = windowHeadOrNull(bookId)
        if (head?.optString("script_mode") != "windowed") return observeForUi(bookId)
        return JSONObject()
            .put("snapshot", WindowReader(this).read(head, anchorLogicalId = currentId))
    }

    /**
     * Lazy traversal retains one wire-bounded page; callers must discard work on revision reset.
     */
    internal fun windowItems(
        head: JSONObject,
        collection: String,
        chapter: String? = null,
    ): Sequence<JSONObject> = sequence {
        var offset = 0L
        do {
            val page = windowPage(head, collection, chapter, offset)
            if (
                page.optBoolean("reset_required") ||
                    page.getLong("revision") != head.getLong("revision")
            )
                throw WindowReader.RevisionChanged()
            for (row in ReaderLibrary.objects(page.getJSONArray("items"))) yield(row)
            val more = page.getBoolean("has_more")
            if (!more) break
            val next = page.getJSONObject("next_cursor").getLong("offset")
            check(next > offset) { "The library did not advance its page cursor." }
            offset = next
        } while (true)
    }

    internal fun commandBounded(
        bookId: String,
        kind: String,
        payload: JSONObject = JSONObject(),
    ): JSONObject {
        repeat(CommandRetry.ATTEMPTS) { attempt ->
            val command =
                JSONObject()
                    .put("command_id", UUID.randomUUID().toString())
                    .put("book_id", bookId)
                    .put("expected_revision", windowHead(bookId).getLong("revision"))
                    .put("type", kind)
                    .put("payload", payload)
            val receipt = sendBoundedCommand(command)
            if (receipt.optBoolean("accepted")) return receipt
            val rejection = receipt.optJSONObject("error")
            val revisionConflict =
                CommandRetry.isRevisionConflict(
                    rejection?.optString("code"),
                    rejection?.optString("message"),
                )
            if (!revisionConflict || attempt == CommandRetry.ATTEMPTS - 1)
                error(rejection?.optString("message") ?: "The library rejected this change.")
            CommandRetry.pauseAfter(kind, attempt)
        }
        error("The library changed while this action was being applied. Try again.")
    }

    private fun sendBoundedCommand(command: JSONObject): JSONObject =
        conductor(
            JSONObject()
                .put("action", "command_bounded")
                .put("command", command)
                .put("max_bytes", WindowReader.MAX_BYTES),
            bounded = true,
        )

    private var conductorFeatures: Set<String>? = null
    private var conductorDescription: JSONObject? = null

    private fun conductorCapabilities(): JSONObject =
        conductorDescription
            ?: conductor(JSONObject().put("action", "describe")).also { conductorDescription = it }

    internal fun supportsConductorOperationFeature(
        operation: String,
        feature: String,
        profile: JSONObject,
    ): Boolean = operationSupportsFeature(conductorCapabilities(), operation, feature, profile)

    internal fun supportsFeature(feature: String): Boolean {
        if (conductorFeatures == null) {
            val capabilities = conductorCapabilities()
            val v2Builtins =
                if (DereferencedGrants.isCompatibleWireVersion(capabilities.optString("wire_version")))
                    setOf(
                        "conductor.snapshot.v2",
                        "conductor.chapter_selection.v1",
                        "conductor.undo_correction.v1",
                        "conductor.script_windows.v1",
                        "conductor.utterance_anchor.v1",
                        "conductor.forget_book.v1",
                        "conductor.unheld_model_assets.v1",
                        "conductor.passages.v1",
                        "grants.dereferenced.v1",
                    )
                else emptySet()
            val operations = capabilities.optJSONArray("operations") ?: JSONArray()
            conductorFeatures =
                v2Builtins +
                    (0 until operations.length())
                        .flatMap { i ->
                            val values =
                                operations.getJSONObject(i).optJSONArray("features") ?: JSONArray()
                            (0 until values.length()).map { values.getString(it) }
                        }
                        .toSet()
        }
        return feature in conductorFeatures.orEmpty()
    }

    /** Live-book CAS compaction (`compact_book` in Conductor v2) followed by orphan CAS sweep. */
    fun compactBook(bookId: String, retainUndoTakes: Long = 1L): JSONObject {
        val report =
            conductor(
                JSONObject()
                    .put("action", "compact_book")
                    .put("book_id", bookId)
                    .put("retain_undo_takes", retainUndoTakes)
            )
        runCatching { deletion.sweep() }
        return report
    }

    /** Persists a bookmark with an optional note in Conductor v2 (`add_bookmark`). */
    fun addBookmark(bookId: String, anchor: JSONObject, note: String? = null): JSONObject {
        val bookmark =
            JSONObject()
                .put("bookmark_id", UUID.randomUUID().toString())
                .put("anchor", anchor)
                .put("created_at", java.time.Instant.now().toString())
                .apply { if (!note.isNullOrBlank()) put("note", note.trim()) }
        return command(bookId, "add_bookmark", JSONObject().put("bookmark", bookmark))
    }

    /** Removes a bookmark by id in Conductor v2 (`remove_bookmark`). */
    fun removeBookmark(bookId: String, bookmarkId: String): JSONObject =
        command(bookId, "remove_bookmark", JSONObject().put("bookmark_id", bookmarkId))

    /**
     * Generates a short ephemeral voice audition audio file via `voice.preview` (Contracts v2.0).
     */
    fun previewVoice(
        book: JSONObject,
        voiceId: String,
        sampleText: String,
        language: String,
        speed: Double = 1.0,
    ): File {
        val libraryRef = book.optJSONObject("voice_library")
            ?: error("Prepare a passage first so the voice library is available.")
        val packs = ModelPacks(context)
        val voiceProfile =
            if (packs.installed("voice")) packs.profile("voice", JSONObject())
            else baselineProfile("voice", JSONObject())
        val payload =
            JSONObject()
                .put("voice_library", libraryRef)
                .put("voice_id", voiceId)
                .put("text", sampleText.take(240))
                .put("language", language)
                .put("speed", speed)
        val outputs =
            invoke(
                module = "voice",
                operation = "voice.preview",
                payload = payload,
                inputs = listOf(libraryRef),
                pinnedProfile = voiceProfile,
                route = StageRoute.parse(book.optJSONObject("route")),
                localScope = book.getString("id"),
            )
        val audioRef =
            outputs.firstOrNull { it.getString("schema_id") == "whisperbook.audio_bytes" }
                ?: error("Voice preview did not produce audio.")
        return objectFile(audioRef)
    }

    /**
     * Exports all ready chapters of [bookId] into a single M4B / Opus / WAV audiobook via
     * `voice.export` (Contracts v2.0) and returns the CAS audio file.
     */
    fun exportAudiobook(
        bookId: String,
        format: String = "m4b",
        onProgress: (String) -> Unit = {},
    ): File {
        require(format in setOf("m4b", "opus", "wav")) { "Unsupported export format: $format" }
        onProgress("Collecting chapters and audio takes…")
        val book = savedBook(bookId)
        val snapshot = observeForUi(bookId).getJSONObject("snapshot")
        val scriptRefsObj = snapshot.optJSONObject("script_refs") ?: JSONObject()
        val chapterOrder =
            ReaderLibrary.objects(book.getJSONObject("reading").getJSONArray("chapters"))
                .map { it.getString("chapter_id") }
        val scripts = mutableListOf<JSONObject>()
        val takes = mutableListOf<JSONObject>()
        val timings = mutableListOf<JSONObject>()
        val utterances = ReaderLibrary.objects(snapshot.optJSONArray("utterances"))
        val byScriptUtterance = utterances.associateBy { it.optString("script_utterance_id") }

        for (cid in chapterOrder) {
            val sref = scriptRefsObj.optJSONObject(cid) ?: continue
            val scriptDoc = artifact(sref)
            val scriptUts = ReaderLibrary.objects(scriptDoc.optJSONArray("utterances"))
            val chapterTakes = mutableListOf<JSONObject>()
            val chapterTimings = mutableListOf<JSONObject>()
            var complete = true
            for (u in scriptUts) {
                val logical = byScriptUtterance[u.getString("utterance_id")]
                val takeRef = logical?.optJSONObject("adopted_take")
                val timingRef = logical?.optJSONObject("adopted_timing")
                if (takeRef == null || timingRef == null) {
                    complete = false
                    break
                }
                chapterTakes += takeRef
                chapterTimings += timingRef
            }
            if (complete && scriptUts.isNotEmpty()) {
                scripts += sref
                takes += chapterTakes
                timings += chapterTimings
            }
        }
        check(scripts.isNotEmpty()) {
            "No complete prepared chapters are ready to export yet. Wait for at least one chapter to finish preparing."
        }
        onProgress("Muxing ${scripts.size} chapter(s) as ${format.uppercase()}…")
        val effectiveFormat =
            if (format == "m4b" && !voiceSupportsOpus()) "wav" else format
        val title = book.optString("title").ifBlank { book.optString("name", "Whisperbook") }
        val payload =
            JSONObject()
                .put("scripts", JSONArray(scripts))
                .put("takes", JSONArray(takes))
                .put("timings", JSONArray(timings))
                .put("format", effectiveFormat)
                .put("metadata", JSONObject().put("title", title).put("author", "Whisperbook"))
        val grants = operationGrants("voice.export", payload)
        val packs = ModelPacks(context)
        val voiceProfile =
            if (packs.installed("voice")) packs.profile("voice", JSONObject())
            else baselineProfile("voice", JSONObject())
        val outputs =
            invoke(
                module = "voice",
                operation = "voice.export",
                payload = payload,
                inputs = grants,
                pinnedProfile = voiceProfile,
                route = StageRoute.parse(book.optJSONObject("route")),
                localScope = bookId,
            )
        val audioRef =
            outputs.firstOrNull { it.getString("schema_id") == "whisperbook.audio_bytes" }
                ?: error("Audiobook export did not produce an audio file.")
        return objectFile(audioRef)
    }

    internal fun voiceSupportsOpus(): Boolean {
        val caps = voiceCapabilities(store.path) as? Map<*, *> ?: return false
        val ops = caps["operations"] as? List<*> ?: return false
        return ops.any { op ->
            val features = (op as? Map<*, *>)?.get("features") as? List<*>
            features?.contains("audio.opus") == true
        }
    }

    private fun requireFeature(feature: String) {
        check(supportsFeature(feature)) {
            "The installed library does not support this action. Update the app."
        }
    }

    private fun conductor(
        request: JSONObject,
        readingView: Boolean = false,
        bounded: Boolean = false,
    ): JSONObject =
        NativeTiming.measure(
            context,
            "conductor",
            action = request.optString("action"),
            collection = request.optString("collection"),
        ) {
            NativeBridge.conductorRoundTrip {
                request.put("schema_version", 2).put("store_path", store.path)
                if (request.optString("action") in setOf("command", "command_bounded"))
                    presentationChanges.incrementAndGet()
                onConductorAction?.invoke(
                    request.getString("action") +
                        if (request.optString("action") == "page")
                            ":${request.getString("collection")}"
                        else ""
                )
                val response =
                    NativeTiming.measure(
                        context,
                        "conductor_native",
                        action = request.optString("action"),
                        collection = request.optString("collection"),
                    ) {
                        NativeBridge.conductorCall(database, request.toString())
                    }
                if (bounded) WindowReader.requireWireBound(response)
                val result =
                    if (request.optString("action") == "observe" && readingView) {
                        val ref =
                            ReadingViews.referenceObject(
                                response.reader(),
                                listOf("result", "snapshot", "reading_book"),
                            )
                        ReadingViews.observation(
                            response,
                            ref?.optString("sha256"),
                            verifiedReadingView(ref),
                        )
                    } else JSONObject(response)
                check(result.optBoolean("ok")) {
                    result.optJSONObject("error")?.optString("message") ?: "Library unavailable"
                }
                result.getJSONObject("result")
            }
        }

    fun profile(module: String, settings: JSONObject): JSONObject =
        if (module in listOf("voice", "cast") && ModelPacks(context).selected(module))
            ModelPacks(context).profile(module, settings)
        else baselineProfile(module, settings)

    /**
     * The Cast profile for a new book in [language]: prefers a ready, accepted external hardware
     * plugin APK (ADR 0024: Hexagon v73 HTP on SM8735, then Adreno GPU on Qualcomm SoCs) before
     * falling back to Core's pure-permissive CPU packs ([CastRouting.module]).
     */
    fun castProfile(language: String): JSONObject {
        if (language == "en") {
            val preferred =
                buildList {
                    if (CastRouting.npuDevice(CastRouting.deviceSoc())) add(CastRouting.NPU_PROFILE)
                    if (CastRouting.gpuDevice(CastRouting.deviceSocManufacturer())) add(CastRouting.GPU_PROFILE)
                }
            runCatching { PluginDiscovery(context).findReadyProfile("cast.attribute", preferred) }
                .getOrNull()
                ?.let { return it }
        }
        val packs = ModelPacks(context)
        val module =
            CastRouting.module(
                language,
                packs::selected,
                packs::installed,
                CastRouting.npuDevice(CastRouting.deviceSoc()),
                CastRouting.gpuDevice(CastRouting.deviceSocManufacturer()),
            )
        return if (module == null) baselineProfile("cast", JSONObject())
        else packs.profile(module, JSONObject())
    }

    private fun baselineProfile(module: String, settings: JSONObject): JSONObject {
        val actualSettings = JSONObject()
        settings.keys().forEach { key ->
            if (key != "num_threads" && key != "accelerator") {
                actualSettings.put(key, settings.get(key))
            }
        }
        val profileId =
            when (module) {
                "voice" -> VoiceRouting.SYSTEM_TTS_PROFILE
                "conductor" -> "conductor-v2"
                "cast" -> CastRouting.RULES_PROFILE
                else -> "default"
            }
        val adapterVersion = VoiceRouting.defaultAdapterVersion(module)
        if (module == "voice")
            actualSettings.put(
                "text_normalization",
                voiceTextNormalization(store.path, profileId, adapterVersion),
            )
        return JSONObject()
            .put("profile_id", profileId)
            .put("adapter_id", "whisperbook-$module")
            .put("adapter_version", adapterVersion)
            .put("model_assets", JSONArray())
            .put("semantic_settings", actualSettings)
            .apply {
                if (module in setOf("voice", "cast")) {
                    put("runtime_hints", PipelineGovernor.of(context).runtimeHints())
                }
            }
    }

    fun importText(name: String, text: String, language: String): JSONObject =
        importDocument(name, text.toByteArray(), "text/plain", language)

    /**
     * Streams a staged book file from disk without loading large EPUB/PDFs into a heap ByteArray.
     */
    fun importDocumentFile(
        name: String,
        sourceFile: File,
        mediaType: String,
        language: String,
        importAttempt: String? = null,
        chosenRoute: StageRoute = StageRoute.LOCAL,
        restartOf: String? = null,
    ): JSONObject {
        if (mediaType == "text/plain") {
            return importDocument(
                name,
                sourceFile.readBytes(),
                mediaType,
                language,
                importAttempt,
                chosenRoute,
                restartOf,
            )
        }
        var owed = false
        val attempt = importAttempt ?: "direct"
        try {
            val book =
                importDocumentRun(
                    name = name,
                    bytes = null,
                    sourceFile = sourceFile,
                    mediaType = mediaType,
                    language = language,
                    importAttempt = importAttempt,
                    chosenRoute = chosenRoute,
                    restartOf = restartOf,
                ) { id, pairing ->
                    deletion.owe(id, pairing, attempt)
                    owed = true
                }
            if (owed) runCatching { deletion.settle(book.getString("id")) }
            return book
        } catch (e: Exception) {
            if (owed) runCatching { deletion.endAttempt(attempt) }
            throw e
        }
    }

    fun importDocument(
        name: String,
        bytes: ByteArray,
        mediaType: String,
        language: String,
        importAttempt: String? = null,
        chosenRoute: StageRoute = StageRoute.LOCAL,
        restartOf: String? = null,
    ): JSONObject {
        var owed = false
        val attempt = importAttempt ?: "direct"
        try {
            val book =
                importDocumentRun(
                    name,
                    bytes,
                    null,
                    mediaType,
                    language,
                    importAttempt,
                    chosenRoute,
                    restartOf,
                ) { id, pairing ->
                    deletion.owe(id, pairing, attempt)
                    owed = true
                }
            if (owed) runCatching { deletion.settle(book.getString("id")) }
            return book
        } catch (e: Exception) {
            if (owed) runCatching { deletion.endAttempt(attempt) }
            throw e
        }
    }

    private fun importDocumentRun(
        name: String,
        bytes: ByteArray?,
        sourceFile: File?,
        mediaType: String,
        language: String,
        importAttempt: String?,
        chosenRoute: StageRoute,
        restartOf: String?,
        remoteBook: (bookId: String, pairingId: String) -> Unit,
    ): JSONObject {
        val (route, remoteCast) = settleRoute(chosenRoute, language)
        RemoteProfiles.requireUnheldSupport(route) {
            supportsFeature(RemoteProfiles.UNHELD_MODELS_FEATURE)
        }
        val sourceSize = bytes?.size?.toLong() ?: sourceFile!!.length()
        requireStorage(sourceSize * 2)
        val sourceDigest = bytes?.let { digest(it) } ?: digest(sourceFile!!)
        val attemptFile = File(home, "pending-import.json")
        val fingerprint =
            digest(
                canonical(
                        JSONObject()
                            .put("source_digest", sourceDigest)
                            .put("name", name)
                            .put("language", language)
                            .apply {
                                if (chosenRoute.remote.isEmpty()) put("target", JSONObject.NULL)
                                else put("route", chosenRoute.json())
                            }
                    )
                    .toByteArray()
            )
        val pending = runCatching { JSONObject(attemptFile.readText()) }.getOrNull()
        val bookId =
            restartOf
                ?: if (pending?.optString("fingerprint") == fingerprint)
                    pending.getString("book_id")
                else UUID.randomUUID().toString()
        atomic(
            attemptFile,
            JSONObject()
                .put("fingerprint", fingerprint)
                .put("book_id", bookId)
                .toString()
                .toByteArray(),
        )
        if (route.remote.isNotEmpty()) route.pairingId?.let { remoteBook(bookId, it) }
        val all = mutableListOf<JSONObject>()
        val castProfile =
            if (remoteCast != null) ModelPacks(context).pinnedProfile(remoteCast, JSONObject())
            else castProfile(language)
        fun requireActiveImport() {
            if (importAttempt != null)
                check(importAttemptActive(importAttempt)) { "This import request has ended." }
        }
        fun run(
            module: String,
            operation: String,
            payload: JSONObject,
            chapter: Pair<Int, Int>? = null,
        ): JSONObject {
            requireActiveImport()
            importAttempt?.let { reportDocumentImport(it, operation, chapter = chapter) }
            val stepGrants = DereferencedGrants.resolve(operation, payload, ::artifact) { all }
            val outputs =
                invoke(
                    module,
                    operation,
                    payload,
                    stepGrants,
                    route = route,
                    localScope = bookId,
                    pinnedProfile = if (module == "cast") castProfile else null,
                    requiredFeatures = emptyList(),
                    documentObserver =
                        if (module == "document" && importAttempt != null)
                            object : NativeDocumentObserver {
                                override fun onEvent(event: String) {
                                    val value = JSONObject(event)
                                    if (value.optString("type") == "progress")
                                        reportDocumentImport(importAttempt, operation, value)
                                }

                                override fun isCancelled() = !importAttemptActive(importAttempt)
                            }
                        else null,
                )
            requireActiveImport()
            all.addAll(outputs)
            val schema =
                when (operation) {
                    "document.capture" -> "source_snapshot"
                    "document.extract" -> "raw_book"
                    "document.prepare" -> "reading_book"
                    "cast.segment" -> "segmentation"
                    "cast.mentions" -> "mentions"
                    "cast.reconcile" -> "cast_candidates"
                    "cast.attribute" -> "attribution"
                    else -> error("Unknown import operation")
                }
            return outputs.first { it.getString("schema_id") == "whisperbook.$schema" }
        }
        val capture =
            JSONObject()
                .put("source_name", name)
                .put("media_type", mediaType)
                .put("language", language)
        if (mediaType == "text/plain") {
            val rawBytes = bytes ?: sourceFile!!.readBytes()
            val text =
                runCatching {
                        Charsets.UTF_8.newDecoder()
                            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                            .decode(java.nio.ByteBuffer.wrap(rawBytes))
                            .toString()
                    }
                    .getOrElse {
                        error("This text file is not UTF-8. Save a UTF-8 copy and import it again.")
                    }
            capture.put("content_utf8", text)
        } else {
            val sourceBytes =
                if (sourceFile != null)
                    putStream(sourceFile.inputStream(), "whisperbook.source_bytes", mediaType)
                else put(bytes!!, "whisperbook.source_bytes", mediaType)
            all.add(sourceBytes)
            capture.put("content_artifact", sourceBytes)
        }
        val source = run("document", "document.capture", capture)
        val raw = run("document", "document.extract", JSONObject().put("source_snapshot", source))
        val reading =
            run(
                "document",
                "document.prepare",
                JSONObject().put("raw_book", raw).put("language", language),
            )
        val readingData =
            verifiedReadingView(reading) ?: error("Reading artifact reference is incompatible")
        val chapters = readingData.getJSONArray("chapters")
        // A long book selects about one listening session of chapters from its start; only those
        // are prepared until the listener asks for the next set.
        val session =
            if (supportsFeature(SessionPlanner.FEATURE))
                ListeningSession.defaultSelection(
                    SessionPlanner.chapterLengths(readingData),
                    null,
                    SessionPlanner.policy(this),
                )
            else null
        val chapterSlices = mutableListOf<JSONObject>()
        val segments = mutableListOf<JSONObject>()
        val mentionSets = mutableListOf<JSONObject>()
        for (i in 0 until chapters.length()) {
            val chapter = chapters.getJSONObject(i).getString("chapter_id")
            val place = (i + 1) to chapters.length()
            val sliceRef = chapterSlice(readingData, chapter)
            all.add(sliceRef)
            chapterSlices.add(sliceRef)
            val segmentation =
                run(
                    "cast",
                    "cast.segment",
                    JSONObject().put("chapter_slice", sliceRef).put("chapter_id", chapter),
                    place,
                )
            segments.add(segmentation)
            mentionSets.add(
                run(
                    "cast",
                    "cast.mentions",
                    JSONObject().put("chapter_slice", sliceRef).put("segmentation", segmentation),
                    place,
                )
            )
        }
        val candidates =
            run("cast", "cast.reconcile", JSONObject().put("mention_sets", JSONArray(mentionSets)))
        val chapterSegments =
            JSONArray(
                segments.mapIndexed { index, ref ->
                    JSONObject()
                        .put("chapter_id", chapters.getJSONObject(index).getString("chapter_id"))
                        .put("chapter_slice", chapterSlices[index])
                        .put("segmentation", ref)
                }
            )
        val chapterIds =
            (0 until chapters.length()).map { chapters.getJSONObject(it).getString("chapter_id") }
        // A ranker attributes only the first chapter here; the rules path, every chapter of a book
        // that is not long, and the chosen session of a long one. The rest wait for their turn.
        val rankerProgressive =
            castProfile.getString("profile_id") !in setOf("default", CastRouting.RULES_PROFILE) &&
                segments.size > 1
        val sessionProgressive =
            !rankerProgressive && session != null && session.size < segments.size
        val progressive = rankerProgressive || sessionProgressive
        val attributedIds =
            when {
                rankerProgressive -> chapterIds.take(1).toSet()
                sessionProgressive -> session!!.toSet()
                else -> chapterIds.toSet()
            }
        val attributed = chapterIds.indices.filter { chapterIds[it] in attributedIds }
        val chapterPlans =
            JSONArray(
                attributed.mapIndexed { place, index ->
                    val sliceRef = chapterSlices[index]
                    val segmentation = segments[index]
                    val attribution =
                        run(
                            "cast",
                            "cast.attribute",
                            JSONObject()
                                .put("chapter_slice", sliceRef)
                                .put("segmentation", segmentation)
                                .put("cast_candidates", candidates),
                            if (attributed.size > 1) (place + 1) to attributed.size else null,
                        )
                    JSONObject()
                        .put("chapter_id", chapterIds[index])
                        .put("chapter_slice", sliceRef)
                        .put("segmentation", segmentation)
                        .put("attribution", attribution)
                }
            )
        requireActiveImport()
        val existing = runCatching { observeForUi(bookId) }.getOrNull()
        VoiceReadingPolicy.profileToOpen(existing) {
                val packs = ModelPacks(context)
                val activeVoice = packs.activeVoicePack(language)
                when {
                    activeVoice != null -> packs.pinnedProfile(activeVoice.packId, JSONObject())
                    RemoteProfiles.catalogOnly(route, Stage.VOICE) ->
                        packs.pinnedProfile(VoiceRouting.moduleForLanguage(language), JSONObject())
                    else -> baselineProfile("voice", JSONObject())
                }
            }
            ?.let { profile ->
                command(
                    bookId,
                    "open_book",
                    JSONObject()
                        .put("source_snapshot", source)
                        .put("profile", profile)
                        .put("input_artifacts", JSONArray(all)),
                )
            }
        requireActiveImport()
        command(
            bookId,
            "accept_artifacts",
            JSONObject()
                .put("artifacts", JSONArray().put(reading))
                .put("input_artifacts", JSONArray(all)),
        )
        if (session != null) {
            requireActiveImport()
            SessionPlanner.select(this, bookId, session)
        }
        val book =
            JSONObject()
                .put("id", bookId)
                .put("name", name)
                // The title the book's own text gives (reading_book.title); absent when it gives
                // none.
                .put("title", readingData.optString("title").trim().ifEmpty { null })
                .put("language", language)
                .put("source", source)
                .put("reading_ref", reading)
                .put("reading", readingData)
                .put("chapter_plans", chapterPlans)
                .put("chapter_segments", chapterSegments)
                .put(
                    "pending_chapters",
                    JSONArray(
                        if (progressive) chapterIds.filter { it !in attributedIds }
                        else emptyList<String>()
                    ),
                )
                .put("progressive_analysis", progressive)
                .put("listening_session", SessionPlanner.record(session))
                .put("candidates", candidates)
                .put("cast_profile", castProfile)
                .put("grants", JSONArray(all))
        if (route != StageRoute.LOCAL) book.put("route", route.json())
        persist(book, importAttempt = importAttempt)
        attemptFile.delete()
        return book
    }

    fun pendingChapter(book: JSONObject, snapshot: JSONObject): String? {
        val pending = book.optJSONArray("pending_chapters") ?: return null
        val ids = (0 until pending.length()).map { pending.getString(it) }.toSet()
        if (WindowReader.isWindowView(snapshot)) {
            val head = snapshot.getJSONObject("window_head")
            val selected =
                windowItems(head, "chapters")
                    .filter { it.getBoolean("selected") }
                    .map { it.getString("chapter_id") }
                    .toSet()
            val order =
                ReaderLibrary.objects(book.getJSONObject("reading").getJSONArray("chapters")).map {
                    it.getString("chapter_id")
                }
            val current =
                (head.optJSONObject("planning_locator") ?: head.optJSONObject("playback_locator"))
                    ?.optString("chapter_id")
            val at = current?.let { order.indexOf(it).coerceAtLeast(0) } ?: 0
            return ChapterOrder.nextPending(
                order.drop(at) + order.take(at),
                ids,
                selected,
                book.optString("requested_chapter_id"),
            )
        }
        val selection = snapshot.optJSONArray("chapter_selection")
        val selected =
            if (selection == null) null
            else (0 until selection.length()).map { selection.getString(it) }.toSet()
        val order =
            ReaderLibrary.objects(book.getJSONObject("reading").getJSONArray("chapters")).map {
                it.getString("chapter_id")
            }
        val current =
            ReaderLibrary.objects(snapshot.optJSONArray("utterances"))
                .firstOrNull {
                    it.optString("logical_utterance_id") ==
                        snapshot.optJSONObject("playback")?.optString("logical_utterance_id")
                }
                ?.optString("chapter_id")
        val at = current?.let { order.indexOf(it).coerceAtLeast(0) } ?: 0
        return ChapterOrder.nextPending(
            order.drop(at) + order.take(at),
            ids,
            selected,
            book.optString("requested_chapter_id"),
        )
    }

    fun prioritizeChapter(bookId: String, chapterId: String) {
        presentationChanges.incrementAndGet()
        val head = windowHeadOrNull(bookId)
        if (
            head != null &&
                (head.optString("script_mode") == "windowed" ||
                    head.getJSONObject("counts").getLong("utterances") == 0L)
        ) {
            setWindowChapterIncluded(bookId, chapterId, true)
            requestChapterMetadata(bookId, chapterId)
            return
        }
        val snapshot = observeForUi(bookId).getJSONObject("snapshot")
        val chapters =
            ReaderLibrary.objects(snapshot.getJSONObject("reading").getJSONArray("chapters")).map {
                it.getString("chapter_id")
            }
        require(chapterId in chapters) { "This chapter is unavailable." }
        val selected = snapshot.optJSONArray("chapter_selection")
        if (
            selected != null &&
                (0 until selected.length()).none { selected.getString(it) == chapterId }
        )
            command(
                bookId,
                "set_chapter_selection",
                JSONObject()
                    .put(
                        "chapter_ids",
                        JSONArray(
                            (0 until selected.length()).map { selected.getString(it) } + chapterId
                        ),
                    ),
            )
        requestChapterMetadata(bookId, chapterId)
    }

    private fun requestChapterMetadata(bookId: String, chapterId: String) = withLibraryLock {
        check(currentBookId() == bookId) { "A different book is open." }
        val previous = JSONObject(File(booksHome, "$bookId.json").readText())
        val fresh =
            JSONObject(
                BookMetadata.request(
                    metadataRecord(previous),
                    chapterId,
                    UUID.randomUUID().toString(),
                )
            )
        atomic(File(booksHome, "$bookId.json"), fresh.toString().toByteArray())
        atomic(bookFile, fresh.toString().toByteArray())
    }

    internal fun setWindowChapterIncluded(bookId: String, chapterId: String, included: Boolean) {
        repeat(CommandRetry.ATTEMPTS) { attempt ->
            try {
                val head = windowHead(bookId)
                var found = false
                var changed = false
                val selected =
                    windowItems(head, "chapters")
                        .filter { row ->
                            if (row.getString("chapter_id") == chapterId) {
                                found = true
                                changed = row.getBoolean("selected") != included
                                included
                            } else row.getBoolean("selected")
                        }
                        .map { it.getString("chapter_id") }
                        .toList()
                require(found) { "This chapter is unavailable." }
                if (!changed) return
                val receipt =
                    sendBoundedCommand(
                        JSONObject()
                            .put("command_id", UUID.randomUUID().toString())
                            .put("book_id", bookId)
                            .put("expected_revision", head.getLong("revision"))
                            .put("type", "set_chapter_selection")
                            .put("payload", JSONObject().put("chapter_ids", JSONArray(selected)))
                    )
                if (receipt.optBoolean("accepted")) return
                val rejection = receipt.optJSONObject("error")
                val last = attempt == CommandRetry.ATTEMPTS - 1
                if (
                    !CommandRetry.isRevisionConflict(
                        rejection?.optString("code"),
                        rejection?.optString("message"),
                    ) || last
                )
                    error(
                        rejection?.optString("message")
                            ?: "The library rejected this chapter selection."
                    )
            } catch (changed: WindowReader.RevisionChanged) {
                if (attempt == CommandRetry.ATTEMPTS - 1) throw changed
            }
            CommandRetry.pauseAfter("set_chapter_selection", attempt)
        }
    }

    internal fun windowCorrection(bookId: String, correctionId: String): JSONObject? {
        repeat(3) {
            val head = windowHead(bookId)
            try {
                return windowItems(head, "corrections").firstOrNull {
                    it.getJSONObject("correction").getString("correction_id") == correctionId
                }
            } catch (_: WindowReader.RevisionChanged) {}
        }
        throw WindowReader.RevisionChanged()
    }

    /** Exact command journaling closes the Conductor-commit/metadata-clear crash window. */
    fun consumeChapterRequest(
        bookId: String,
        chapterId: String,
        token: String?,
        logicalUtteranceId: String,
    ): Boolean = withLibraryLock {
        if (currentBookId() != bookId) return@withLibraryLock false
        val saved = File(booksHome, "$bookId.json")
        var pending = metadataRecord(JSONObject(saved.readText()))
        if (BookMetadata.consume(pending, chapterId, token) == null) return@withLibraryLock false
        repeat(3) { attempt ->
            val boundedHead = windowHeadOrNull(bookId)
            val proposed =
                if (pending["requested_chapter_command"] is Map<*, *>) emptyMap()
                else
                    mapOf(
                        "command_id" to UUID.randomUUID().toString(),
                        "book_id" to bookId,
                        "expected_revision" to
                            (boundedHead?.getLong("revision")
                                ?: observeForUi(bookId)
                                    .getJSONObject("snapshot")
                                    .getLong("revision")),
                        "type" to "set_listening_position",
                        "payload" to
                            mapOf("logical_utterance_id" to logicalUtteranceId, "sample_frame" to 0),
                    )
            pending =
                BookMetadata.journalConsumption(pending, chapterId, token, proposed)
                    ?: return@withLibraryLock false
            writeOwnedMetadata(bookId, JSONObject(pending))
            val envelope = JSONObject(pending).getJSONObject("requested_chapter_command")
            val receipt =
                if (windowHeadOrNull(bookId)?.optString("script_mode") == "windowed")
                    sendBoundedCommand(envelope)
                else conductor(JSONObject().put("action", "command").put("command", envelope))
            if (receipt.optBoolean("accepted")) {
                val consumed =
                    BookMetadata.consume(pending, chapterId, token) ?: return@withLibraryLock false
                writeOwnedMetadata(bookId, JSONObject(consumed))
                return@withLibraryLock true
            }
            val error = receipt.optJSONObject("error")
            val conflict =
                CommandRetry.isRevisionConflict(
                    error?.optString("code"),
                    error?.optString("message"),
                )
            if (!conflict || attempt == 2)
                throw IllegalStateException(
                    error?.optString("message") ?: "The library rejected this chapter request."
                )
            // The old rejected receipt is durable: rotate ID/revision only after observing it.
            pending =
                BookMetadata.retireRejectedCommand(pending, envelope.getString("command_id"))
                    ?: return@withLibraryLock false
            writeOwnedMetadata(bookId, JSONObject(pending))
        }
        false
    }

    fun cancelChapterRequest(bookId: String): Boolean = withLibraryLock {
        val saved = File(booksHome, "$bookId.json")
        if (!saved.exists()) return@withLibraryLock false
        val previous = metadataRecord(JSONObject(saved.readText()))
        val cancelled = BookMetadata.cancelRequest(previous)
        if (cancelled == previous) return@withLibraryLock false
        writeOwnedMetadata(bookId, JSONObject(cancelled))
        true
    }

    private fun writeOwnedMetadata(bookId: String, value: JSONObject) {
        atomic(File(booksHome, "$bookId.json"), value.toString().toByteArray())
        if (currentBookId() == bookId) atomic(bookFile, value.toString().toByteArray())
    }

    private fun metadataRecord(value: JSONObject): Map<String, Any?> =
        value.keys().asSequence().associateWith { key ->
            // Reading is an immutable private view; preserve its tree instead of recursively
            // copying it.
            if (key == "reading") value.get(key) else metadataValue(value.get(key))
        }

    private fun metadataValue(value: Any?): Any? =
        when {
            value == null || value === JSONObject.NULL -> null
            value is JSONObject -> metadataRecord(value)
            value is JSONArray -> (0 until value.length()).map { metadataValue(value.get(it)) }
            else -> value
        }

    /**
     * One neural chapter at a time; it does not mutate accepted voices, scripts or listening state.
     */
    fun preparePendingChapter(bookId: String, importAttempt: String): Boolean {
        check(currentBookId() == bookId && importAttemptActive(importAttempt)) {
            "This chapter request ended."
        }
        requireStorage(8L * 1024 * 1024)
        val book = current()!!
        val chapterId =
            pendingChapter(book, observeForUi(bookId).getJSONObject("snapshot")) ?: return false
        val chapter =
            ReaderLibrary.objects(book.getJSONArray("chapter_segments")).first {
                it.getString("chapter_id") == chapterId
            }
        val profile = book.getJSONObject("cast_profile")
        val profileId = profile.getString("profile_id")
        val pack = CastRouting.moduleForProfile(profileId)
        val route = StageRoute.parse(book.optJSONObject("route"))
        val pluginReady =
            pack != null &&
                pack !in ModelPacks.MODULES &&
                PluginDiscovery(context).findUsablePluginFor("cast.attribute", profileId) != null
        // A remote-Cast book's pack is on the server; an external plugin holds its own weights.
        check(
            pack == null ||
                Stage.CAST in route.remote ||
                pluginReady ||
                (pack in ModelPacks.MODULES && ModelPacks(context).installed(pack))
        ) {
            "Install this book’s pinned character-understanding pack in Models or its external plugin before continuing."
        }
        val grants = ReaderLibrary.objects(book.getJSONArray("grants")).toMutableList()
        val sliceRef =
            chapter.optJSONObject("chapter_slice")
                ?: chapterSlice(artifact(book.getJSONObject("reading_ref")), chapterId).also {
                    grants.add(it)
                }
        val attrPayload =
            JSONObject()
                .put("chapter_slice", sliceRef)
                .put("segmentation", chapter.getJSONObject("segmentation"))
                .put("cast_candidates", book.getJSONObject("candidates"))
        val attrGrants = operationGrants("cast.attribute", attrPayload)
        val output =
            invoke(
                "cast",
                "cast.attribute",
                attrPayload,
                attrGrants,
                pinnedProfile = profile,
                route = route,
                localScope = bookId,
            )
        grants.addAll(output)
        val attribution = output.first { it.getString("schema_id") == "whisperbook.attribution" }
        check(currentBookId() == bookId && importAttemptActive(importAttempt)) {
            "This chapter request ended."
        }
        // Merge into current metadata so a UI priority change made during inference is retained.
        val fresh = current()!!
        val plans =
            ReaderLibrary.objects(fresh.getJSONArray("chapter_plans")).filter {
                it.getString("chapter_id") != chapterId
            } +
                JSONObject()
                    .put("chapter_id", chapterId)
                    .put("segmentation", chapter.getJSONObject("segmentation"))
                    .put("attribution", attribution)
        val order =
            ReaderLibrary.objects(fresh.getJSONObject("reading").getJSONArray("chapters")).map {
                it.getString("chapter_id")
            }
        fresh
            .put(
                "chapter_plans",
                JSONArray(plans.sortedBy { order.indexOf(it.getString("chapter_id")) }),
            )
            .put(
                "pending_chapters",
                JSONArray(
                    ReaderLibrary.objects(fresh.optJSONArray("chapter_segments"))
                        .map { it.getString("chapter_id") }
                        .filter { id -> plans.none { it.getString("chapter_id") == id } }
                ),
            )
            .put(
                "grants",
                JSONArray(
                    (ReaderLibrary.objects(fresh.getJSONArray("grants")) + grants).distinctBy {
                        it.getString("sha256")
                    }
                ),
            )
        persist(fresh, activate = false, importAttempt = importAttempt)
        return true
    }

    companion object {
        private val libraryLock = Any()
        private var voiceCapabilities: Any? = null
        private var voiceCapabilitiesLoaded = false

        /**
         * The loaded voice processor's `describe` document as plain maps/lists, asked once per
         * process. Null when the processor does not answer a capability document.
         */
        @Synchronized
        fun voiceCapabilities(path: String): Any? {
            if (!voiceCapabilitiesLoaded) {
                voiceCapabilities =
                    runCatching {
                            val response = JSONObject(NativeBridge.describe("voice"))
                            if (response.has("operations")) plain(response) else null
                        }
                        .getOrNull()
                voiceCapabilitiesLoaded = true
            }
            return voiceCapabilities
        }

        private fun plain(value: Any?): Any? =
            when (value) {
                is JSONObject -> value.keys().asSequence().associateWith { plain(value.get(it)) }
                is JSONArray -> (0 until value.length()).map { plain(value.get(it)) }
                JSONObject.NULL -> null
                else -> value
            }

        fun voiceTextNormalization(storePath: String, profileId: String, adapterVersion: String) =
            VoiceReadingPolicy.textNormalization(
                voiceCapabilities(storePath),
                profileId,
                adapterVersion,
            )

        const val STORAGE_RESERVE = 128L * 1024 * 1024

        /** An optional processor feature is scoped to an exact operation and selected profile. */
        internal fun operationSupportsFeature(
            capabilities: JSONObject,
            operation: String,
            feature: String,
            profile: JSONObject,
        ): Boolean {
            val descriptor =
                ReaderLibrary.objects(capabilities.optJSONArray("operations")).firstOrNull {
                    it.optString("operation_id") == operation &&
                        it.optJSONArray("operation_versions")?.let { versions ->
                            (0 until versions.length()).any { index -> versions.optInt(index) == 2 }
                        } == true
                } ?: return false
            fun hasFeature(value: JSONObject) =
                value.optJSONArray("features")?.let { features ->
                    (0 until features.length()).any { features.getString(it) == feature }
                } == true
            return hasFeature(descriptor) &&
                ReaderLibrary.objects(descriptor.optJSONArray("profiles")).any {
                    it.optString("profile_id") == profile.getString("profile_id") &&
                        it.optString("adapter_id") == profile.getString("adapter_id") &&
                        it.optString("adapter_version") == profile.getString("adapter_version") &&
                        hasFeature(it)
                }
        }

        fun digest(file: File): String {
            val hash = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buffer = ByteArray(256 * 1024)
                while (true) {
                    val size = input.read(buffer)
                    if (size < 0) break
                    hash.update(buffer, 0, size)
                }
            }
            return hash.digest().joinToString("") { "%02x".format(it) }
        }

        fun digest(bytes: ByteArray) =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
                "%02x".format(it)
            }

        fun envelope(schema: String) =
            JSONObject().put("schema_id", "whisperbook.$schema").put("schema_version", 2)

        /**
         * The version a JSON artifact states, 2 when it states none (Contracts v2.0).
         */
        fun jsonVersion(value: JSONObject): Int = statedVersion(value.opt("schema_version"))

        /** [jsonVersion] of the `schema_version` member's value, null when there is none. */
        fun statedVersion(stated: Any?): Int {
            if (stated == null) return 2
            require(stated is Int && stated >= 1) {
                "An artifact's schema_version must be a positive integer"
            }
            return stated
        }

        private fun quote(value: String): String = buildString {
            append('"')
            value.forEach { char ->
                when (char) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\b' -> append("\\b")
                    '\t' -> append("\\t")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\u000c' -> append("\\f")
                    else ->
                        if (char.code < 32) append("\\u%04x".format(char.code)) else append(char)
                }
            }
            append('"')
        }

        fun canonical(value: Any?): String =
            when (value) {
                is JSONObject ->
                    value.keys().asSequence().toList().sorted().joinToString(",", "{", "}") {
                        quote(it) + ":" + canonical(value.get(it))
                    }
                is JSONArray ->
                    (0 until value.length()).joinToString(",", "[", "]") {
                        canonical(value.get(it))
                    }
                is String -> quote(value)
                null,
                JSONObject.NULL -> "null"
                else -> value.toString()
            }

        fun atomic(file: File, bytes: ByteArray) {
            file.parentFile?.mkdirs()
            val temp = File(file.parentFile, ".${file.name}.${UUID.randomUUID()}.tmp")
            java.io.FileOutputStream(temp).use {
                it.write(bytes)
                it.flush()
                it.fd.sync()
            }
            check(temp.renameTo(file))
        }
    }
}
