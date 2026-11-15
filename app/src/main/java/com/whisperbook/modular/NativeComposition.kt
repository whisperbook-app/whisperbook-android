package com.whisperbook.modular

import android.content.Context
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

object NativeBridge {
    init {
        System.loadLibrary("whisperbook_bridge")
    }

    external fun call(module: String, path: String, request: String): String

    private val conductorRoundTripLock = Any()
    fun <T> conductorRoundTrip(action: () -> T): T = synchronized(conductorRoundTripLock) { action() }

    external fun callDocument(
        path: String,
        request: String,
        observer: NativeDocumentObserver,
    ): String
}

interface NativeDocumentObserver {
    fun onEvent(event: String)
    fun isCancelled(): Boolean
}

/**
 * Composition and local artifact resolution only. Processor semantics remain behind their C ABI.
 */
class NativeComposition(val context: Context) {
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
            if ((ref == null && parsedRef == null) ||
                (ref != null && parsedRef != null && canonical(ref) == canonical(parsedRef))) return book
        }
        error("The open book changed while reading its metadata. Try again.")
    }

    private fun verifiedReadingView(ref: JSONObject?): JSONObject? = SharedReadingView.resolve(ref) {
        ReadingViews.reading(objectFile(ref!!).bufferedReader())
    }

    fun current(): JSONObject? = if (bookFile.exists()) readBook(bookFile) else null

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
            } finally { temp.delete() }
        }
    }

    /** Library presentation only. Opening a book still loads its complete private metadata. */
    fun bookSummaries(includeArchived: Boolean = false): List<JSONObject> {
        ensureCurrentBookSaved()
        return booksHome.listFiles().orEmpty().filter { it.extension == "json" }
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
            .filter { it.extension == "json" }
            .mapNotNull { runCatching { ReadingViews.book(it.bufferedReader()) }.getOrNull() }
            .map { it.put("archived", File(booksHome, "${it.getString("id")}.archived").exists()) }
            .filter { includeArchived || !it.optBoolean("archived") }
            .sortedByDescending { it.optLong("opened_at") }
    }

    fun openBook(id: String): JSONObject {
        require(id.matches(Regex("[A-Za-z0-9_-]+")))
        val book =
            savedBook(id)
                .put("opened_at", System.currentTimeMillis())
        persist(book)
        File(home, "playlist.json").delete()
        File(home, "preparation.json").delete()
        return book
    }

    fun persist(book: JSONObject, activate: Boolean = true, importAttempt: String? = null) =
        withLibraryLock {
            val id = book.getString("id")
            require(id.matches(Regex("[A-Za-z0-9_-]+")))
            if (File(booksHome, "$id.archived").exists()) return@withLibraryLock
            if (importAttempt != null)
                check(
                    importAttemptActive(importAttempt) &&
                        (activate || currentBookId() == id)
                ) {
                    "This import attempt ended before it could activate a book. Retry the import."
                }
            if (!book.has("opened_at")) book.put("opened_at", System.currentTimeMillis())
            val saved = File(booksHome, "$id.json")
            val previous = if (saved.exists()) readBook(saved) else null
            val merged =
                JSONObject(
                    BookMetadata.merge(
                        previous?.let { metadataRecord(it) }, metadataRecord(book),
                        ReaderLibrary.objects(book.getJSONObject("reading").getJSONArray("chapters")).map { it.getString("chapter_id") },
                    )
                )
            val encoded = merged.toString().toByteArray()
            atomic(saved, encoded)
            if (activate || currentBookId() == id)
                atomic(bookFile, encoded)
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

    fun reportDocumentImport(id: String, operation: String, event: JSONObject? = null) =
        withLibraryLock {
            if (!importAttemptActive(id)) return@withLibraryLock
            val request = JSONObject(File(home, "imports/$id/request.json").readText())
            if (request.optString("mode") == "chapter") return@withLibraryLock
            val message =
                when (operation) {
                    "document.capture" -> "Saving the local source"
                    "document.extract" -> "Extracting text from your book"
                    "document.prepare" -> "Preparing the complete reading text"
                    "cast.segment", "cast.mentions", "cast.reconcile" ->
                        "Finding chapters and character proposals"
                    "cast.attribute" -> "Understanding character speech"
                    else -> "Opening your book"
                }
            val status =
                JSONObject()
                    .put("state", "preparing")
                    .put("phase", operation)
                    .put("message", message)
            val previous =
                runCatching { JSONObject(File(home, "imports/$id/status.json").readText()) }
                    .getOrDefault(JSONObject())
            if (previous.has("pages_total"))
                status.put("pages_done", previous.optLong("pages_done"))
                    .put("pages_total", previous.getLong("pages_total"))
            if (operation == "document.extract" && event != null && event.has("total"))
                status.put("done", event.optLong("done")).put("total", event.getLong("total"))
                    .put("pages_done", event.optLong("done"))
                    .put("pages_total", event.getLong("total"))
            atomic(File(home, "imports/$id/status.json"), status.toString().toByteArray())
        }

    fun cancelDocumentImport(id: String): Boolean = withLibraryLock {
        val request =
            runCatching { JSONObject(File(home, "imports/$id/request.json").readText()) }
                .getOrNull() ?: return@withLibraryLock false
        if (request.optString("mode") == "chapter" || !importAttemptActive(id))
            return@withLibraryLock false
        val state =
            runCatching { JSONObject(File(home, "imports/$id/status.json").readText()).optString("state") }
                .getOrDefault("")
        if (state !in setOf("queued", "preparing")) return@withLibraryLock false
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
        val cancelled =
            runCatching {
                    JSONObject(File(home, "imports/$id/status.json").readText()).optString("state") ==
                        "cancelled"
                }
                .getOrDefault(false)
        if (!cancelled) atomic(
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
    fun acceptCharacterProposal(bookId: String, candidateId: String): String {
        val book =
            books(includeArchived = true).firstOrNull { it.getString("id") == bookId }
                ?: error("This saved book is unavailable.")
        val originalRef = book.getJSONObject("candidates")
        val original = artifact(originalRef)
        val candidate =
            ReaderLibrary.objects(original.getJSONArray("candidates")).firstOrNull {
                it.getString("candidate_id") == candidateId
            } ?: error("This character proposal is unavailable.")
        repeat(3) { attempt ->
            val snapshot = observeForUi(bookId).getJSONObject("snapshot")
            snapshot
                .getJSONObject("candidate_bindings")
                .optString(candidateId)
                .takeIf { it.isNotEmpty() }
                ?.let {
                    return it
                }
            val accepted =
                if (snapshot.optLong("cast_revision") > 0)
                    putJson(snapshot.getJSONObject("cast_snapshot"))
                else null
            val grants =
                (closure(originalRef) + (accepted?.let { closure(it) } ?: emptyList()))
                    .distinctBy { it.getString("sha256") }
                    .toMutableList()
            val proposal =
                invoke(
                        "cast",
                        "cast.reconcile",
                        JSONObject()
                            .put("mention_sets", original.getJSONArray("mention_sets"))
                            .apply { accepted?.let { put("accepted_cast", it) } },
                        grants,
                        pinnedProfile = baselineProfile("cast", JSONObject()),
                    )
                    .first { it.getString("schema_id") == "whisperbook.cast_candidates" }
            grants.addAll(closure(proposal))
            val reconciled =
                ReaderLibrary.objects(artifact(proposal).getJSONArray("candidates")).firstOrNull {
                    it.getString("candidate_id") == candidateId ||
                        canonical(it.getJSONArray("evidence")) ==
                            canonical(candidate.getJSONArray("evidence"))
                }
                    ?: error(
                        "The character proposal changed. Reopen the passage before accepting it."
                    )
            command(
                bookId,
                "accept_artifacts",
                JSONObject()
                    .put("artifacts", JSONArray().put(proposal))
                    .put("input_artifacts", JSONArray(grants)),
            )
            val fresh = observeForUi(bookId).getJSONObject("snapshot")
            val logicalId = "character-$candidateId"
            try {
                command(
                    bookId,
                    "accept_cast",
                    JSONObject()
                        .put("proposal", proposal)
                        .put("base_revision", fresh.getLong("revision"))
                        .put(
                            "characters",
                            JSONArray()
                                .put(
                                    JSONObject()
                                        .put("candidate_id", reconciled.getString("candidate_id"))
                                        .put("logical_character_id", logicalId)
                                        .put("aliases", candidate.getJSONArray("labels"))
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
                val suggestedVoice =
                    assignmentRef?.let { ref ->
                        ReaderLibrary.objects(artifact(ref).optJSONArray("assignments"))
                            .firstOrNull { it.optString("candidate_id") == candidateId }
                            ?.optString("voice_id")
                    }
                if (!suggestedVoice.isNullOrEmpty())
                    command(
                        bookId,
                        "set_voice",
                        JSONObject()
                            .put("logical_character_id", logicalId)
                            .put("voice_id", suggestedVoice),
                    )
                return logicalId
            } catch (failure: IllegalStateException) {
                if (attempt == 2) throw failure
            }
        }
        error("The cast changed while accepting this proposal. Try again.")
    }

    fun artifact(ref: JSONObject): JSONObject = JSONObject(objectFile(ref).readText())

    fun objectFile(ref: JSONObject): File {
        val sha = ref.getString("sha256")
        require(sha.matches(Regex("[a-f0-9]{64}")))
        val file = File(store, "objects/$sha")
        require(file.length() == ref.getLong("byte_length") && digest(file) == sha) {
            "Artifact integrity check failed"
        }
        return file
    }

    /**
     * Resolve only an explicitly accepted root's verified transitive closure, never the whole
     * store.
     */
    fun closure(root: JSONObject): List<JSONObject> {
        val result = linkedMapOf<String, JSONObject>()
        fun visit(value: Any?) {
            when (value) {
                is JSONObject ->
                    if (
                        value.has("sha256") &&
                            value.has("byte_length") &&
                            value.has("media_type") &&
                            value.has("schema_id")
                    ) {
                        val sha = value.getString("sha256")
                        if (!result.containsKey(sha)) {
                            val file = objectFile(value)
                            result[sha] = value
                            if (value.getString("media_type") == "application/json")
                                ArtifactReferences.scan(file.bufferedReader()).forEach { visit(it) }
                        }
                    } else value.keys().forEach { visit(value.get(it)) }
                is JSONArray -> for (i in 0 until value.length()) visit(value.get(i))
            }
        }
        visit(root)
        return result.values.toList()
    }

    fun put(bytes: ByteArray, schema: String, media: String): JSONObject {
        val sha = digest(bytes)
        val file = File(store, "objects/$sha")
        if (!file.exists()) atomic(file, bytes) else require(file.readBytes().contentEquals(bytes))
        return JSONObject()
            .put("schema_id", schema)
            .put("schema_version", 1)
            .put("sha256", sha)
            .put("media_type", media)
            .put("byte_length", bytes.size)
    }

    fun putJson(value: JSONObject): JSONObject =
        put(canonical(value).toByteArray(), value.getString("schema_id"), "application/json")

    fun invoke(
        module: String,
        operation: String,
        payload: JSONObject,
        inputs: List<JSONObject> = emptyList(),
        settings: JSONObject = JSONObject(),
        offload: OffloadTarget? = null,
        localScope: String? = null,
        pinnedProfile: JSONObject? = null,
        documentObserver: NativeDocumentObserver? = null,
    ): List<JSONObject> {
        // A companion choice never replaces a selected local neural profile.
        val target =
            if (
                module == "cast" &&
                    (pinnedProfile?.optString("profile_id")?.let { it != "default" }
                        ?: ModelPacks(context).selected("cast"))
            )
                null
            else offload
        val executionProfile =
            if (pinnedProfile != null)
                JSONObject(pinnedProfile.toString()).apply {
                    val merged = JSONObject(getJSONObject("settings").toString())
                    settings.keys().forEach { merged.put(it, settings.get(it)) }
                    put("settings", merged)
                }
            else if (target == null) profile(module, settings)
            else baselineProfile(module, settings)
        val granted =
            (inputs +
                    (executionProfile.getJSONArray("model_assets").let { array ->
                        (0 until array.length()).map { array.getJSONObject(it) }
                    }))
                .distinctBy { it.getString("sha256") }
        val invocation =
            JSONObject()
                .put("execution_id", UUID.randomUUID().toString())
                .put("attempt_id", UUID.randomUUID().toString())
                .put(
                    "request",
                    JSONObject()
                        .put("operation_id", operation)
                        .put("operation_version", 1)
                        .put("payload", payload)
                        .put("input_artifacts", JSONArray(granted))
                        .put("required_features", JSONArray())
                        .put("execution_profile", executionProfile),
                )
        if (target != null) {
            require(module == "document" || module == "cast") {
                "Only document and cast stages can use a companion."
            }
            val client = CompanionClient(context)
            target.requireMatching(client)
            val request = invocation.getJSONObject("request")
            val scope = localScope ?: error("A local book scope is required for companion work.")
            val result =
                client.execute(
                    "$scope:$operation:${digest(canonical(request).toByteArray())}",
                    request,
                    inputBytes = { objectFile(it).readBytes() },
                    expectedTarget = target,
                    storeBytes = { ref, bytes ->
                        val actual =
                            put(bytes, ref.getString("schema_id"), ref.getString("media_type"))
                        require(canonical(actual) == canonical(ref)) {
                            "Companion artifact identity changed."
                        }
                    },
                )
            val refs = result.getJSONArray("output_refs")
            return (0 until refs.length()).map { refs.getJSONObject(it) }
        }
        val events =
            if (module == "conductor") {
                val wrapper =
                    JSONObject()
                        .put("schema_version", 1)
                        .put("action", "execute")
                        .put("store_path", store.path)
                        .put("invocation", invocation)
                NativeBridge.conductorRoundTrip {
                    val response = JSONObject(NativeBridge.call(module, database, wrapper.toString()))
                    check(response.optBoolean("ok")) {
                        response.optJSONObject("error")?.optString("message") ?: "Planning failed"
                    }
                    val array = response.getJSONArray("result")
                    (0 until array.length()).map { array.getJSONObject(it) }
                }
            } else {
                val response = NativeDeadline.run(this, module) {
                        if (module == "document" && documentObserver != null)
                            NativeBridge.callDocument(store.path, invocation.toString(), documentObserver)
                        else NativeBridge.call(module, store.path, invocation.toString())
                    }
                val parsed = response
                    .lineSequence()
                    .filter { it.isNotBlank() }
                    .map { JSONObject(it) }
                    .toList()
                parsed
            }
        events
            .firstOrNull { it.optString("type") == "failed" || it.has("error") }
            ?.let {
                throw IllegalStateException(
                    it.optJSONObject("error")?.optString("message") ?: "Preparation failed"
                )
            }
        val completed =
            events.lastOrNull { it.optString("type") == "completed" }
                ?: error("Processor did not complete")
        if (module == "voice" && operation == "voice.synthesize") {
            val observations =
                completed.getJSONObject("result").optJSONArray("quality_observations")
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
        val refs = completed.getJSONObject("result").getJSONArray("output_refs")
        return (0 until refs.length()).map { refs.getJSONObject(it) }
    }

    fun command(bookId: String, kind: String, payload: JSONObject = JSONObject()): JSONObject {
        when (kind) {
            "set_chapter_selection" -> requireFeature("conductor.chapter_selection.v1")
            "undo_correction" -> requireFeature("conductor.undo_correction.v1")
        }
        repeat(3) { attempt ->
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
                error?.optString("code") == "revision_conflict" ||
                    error?.optString("message")?.startsWith("revision_conflict:") == true
            if (!revisionConflict || attempt == 2)
                throw IllegalStateException(
                    error?.optString("message") ?: "The library rejected this change."
                )
        }
        error("The library changed while this action was being applied. Try again.")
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

    fun observeForUi(bookId: String, cursor: Long = 0): JSONObject =
        conductor(JSONObject().put("action", "observe").put("book_id", bookId).put("cursor", cursor), readingView = true)
            .also {
                val version = it.getJSONObject("snapshot").optInt("schema_version", 1)
                check(version in 1..2) { "This library snapshot requires a newer app." }
                if (version == 2) requireFeature("conductor.snapshot.v2")
            }

    private var conductorFeatures: Set<String>? = null

    private fun requireFeature(feature: String) {
        if (conductorFeatures == null) {
            val capabilities = conductor(JSONObject().put("action", "describe"))
            val operations = capabilities.getJSONArray("operations")
            conductorFeatures =
                (0 until operations.length())
                    .flatMap { i ->
                        val values =
                            operations.getJSONObject(i).optJSONArray("features") ?: JSONArray()
                        (0 until values.length()).map { values.getString(it) }
                    }
                    .toSet()
        }
        check(feature in conductorFeatures.orEmpty()) {
            "The installed library does not support this action. Update the app."
        }
    }

    private fun conductor(request: JSONObject, readingView: Boolean = false): JSONObject = NativeBridge.conductorRoundTrip {
        request.put("schema_version", 1).put("store_path", store.path)
        val response = NativeBridge.call("conductor", database, request.toString())
        val result =
            if (request.optString("action") == "observe" && readingView) {
                val ref = ReadingViews.referenceObject(response.reader(), listOf("result", "snapshot", "reading_book"))
                ReadingViews.observation(response, ref?.optString("sha256"), verifiedReadingView(ref))
            }
            else JSONObject(response)
        check(result.optBoolean("ok")) {
            result.optJSONObject("error")?.optString("message") ?: "Library unavailable"
        }
        result.getJSONObject("result")
    }

    fun profile(module: String, settings: JSONObject): JSONObject =
        if (module in listOf("voice", "cast") && ModelPacks(context).selected(module))
            ModelPacks(context).profile(module, settings)
        else baselineProfile(module, settings)

    private fun baselineProfile(module: String, settings: JSONObject): JSONObject {
        val actualSettings = JSONObject(settings.toString())
        val profileId = if (module == "voice") "android-system-tts-v1" else "default"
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
            .put("settings", actualSettings)
    }

    fun importText(name: String, text: String, language: String): JSONObject =
        importDocument(name, text.toByteArray(), "text/plain", language)

    fun importDocument(
        name: String,
        bytes: ByteArray,
        mediaType: String,
        language: String,
        offload: OffloadTarget? = null,
        importAttempt: String? = null,
    ): JSONObject {
        requireStorage(bytes.size.toLong() * 2)
        val attemptFile = File(home, "pending-import.json")
        val fingerprint =
            digest(
                canonical(
                        JSONObject()
                            .put("source_digest", digest(bytes))
                            .put("name", name)
                            .put("language", language)
                            .put("target", offload?.json() ?: JSONObject.NULL)
                    )
                    .toByteArray()
            )
        val pending = runCatching { JSONObject(attemptFile.readText()) }.getOrNull()
        val bookId =
            if (pending?.optString("fingerprint") == fingerprint) pending.getString("book_id")
            else UUID.randomUUID().toString()
        atomic(
            attemptFile,
            JSONObject()
                .put("fingerprint", fingerprint)
                .put("book_id", bookId)
                .toString()
                .toByteArray(),
        )
        val all = mutableListOf<JSONObject>()
        val castProfile = profile("cast", JSONObject())
        fun requireActiveImport() {
            if (importAttempt != null)
                check(importAttemptActive(importAttempt)) { "This import request has ended." }
        }
        fun run(module: String, operation: String, payload: JSONObject): JSONObject {
            requireActiveImport()
            importAttempt?.let { reportDocumentImport(it, operation) }
            val outputs =
                invoke(
                    module,
                    operation,
                    payload,
                    all,
                    offload = offload,
                    localScope = bookId,
                    pinnedProfile = if (module == "cast") castProfile else null,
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
            val text =
                runCatching {
                        Charsets.UTF_8.newDecoder()
                            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                            .decode(java.nio.ByteBuffer.wrap(bytes))
                            .toString()
                    }
                    .getOrElse {
                        error("This text file is not UTF-8. Save a UTF-8 copy and import it again.")
                    }
            capture.put("content_utf8", text)
        } else {
            val sourceBytes = put(bytes, "whisperbook.source_bytes", mediaType)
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
        val readingData = verifiedReadingView(reading) ?: error("Reading artifact reference is incompatible")
        val chapters = readingData.getJSONArray("chapters")
        val segments = mutableListOf<JSONObject>()
        val mentionSets = mutableListOf<JSONObject>()
        for (i in 0 until chapters.length()) {
            val chapter = chapters.getJSONObject(i).getString("chapter_id")
            val segmentation =
                run(
                    "cast",
                    "cast.segment",
                    JSONObject().put("reading_book", reading).put("chapter_id", chapter),
                )
            segments.add(segmentation)
            mentionSets.add(
                run(
                    "cast",
                    "cast.mentions",
                    JSONObject().put("reading_book", reading).put("segmentation", segmentation),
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
                        .put("segmentation", ref)
                }
            )
        val progressive = castProfile.getString("profile_id") != "default" && segments.size > 1
        val chapterPlans =
            JSONArray(
                segments.take(if (progressive) 1 else segments.size).mapIndexed {
                    index,
                    segmentation ->
                    val attribution =
                        run(
                            "cast",
                            "cast.attribute",
                            JSONObject()
                                .put("reading_book", reading)
                                .put("segmentation", segmentation)
                                .put("cast_candidates", candidates),
                        )
                    JSONObject()
                        .put("chapter_id", chapters.getJSONObject(index).getString("chapter_id"))
                        .put("segmentation", segmentation)
                        .put("attribution", attribution)
                }
            )
        requireActiveImport()
        val existing = runCatching { observeForUi(bookId) }.getOrNull()
        VoiceReadingPolicy.profileToOpen(existing) {
                if (ModelPacks(context).selected(VoiceRouting.moduleForLanguage(language)))
                    ModelPacks(context)
                        .pinnedProfile(VoiceRouting.moduleForLanguage(language), JSONObject())
                else baselineProfile("voice", JSONObject())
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
        val book =
            JSONObject()
                .put("id", bookId)
                .put("name", name)
                .put("language", language)
                .put("source", source)
                .put("reading_ref", reading)
                .put("reading", readingData)
                .put("chapter_plans", chapterPlans)
                .put("chapter_segments", chapterSegments)
                .put(
                    "pending_chapters",
                    JSONArray(
                        if (progressive)
                            ReaderLibrary.objects(chapterSegments).drop(1).map {
                                it.getString("chapter_id")
                            }
                        else emptyList<String>()
                    ),
                )
                .put("progressive_analysis", progressive)
                .put("candidates", candidates)
                .put("cast_profile", castProfile)
                .put("grants", JSONArray(all))
        offload?.let { book.put("companion", it.json()) }
        persist(book, importAttempt = importAttempt)
        attemptFile.delete()
        return book
    }

    fun pendingChapter(book: JSONObject, snapshot: JSONObject): String? {
        val pending = book.optJSONArray("pending_chapters") ?: return null
        val ids = (0 until pending.length()).map { pending.getString(it) }.toSet()
        val selection = snapshot.optJSONArray("chapter_selection")
        val selected =
            if (selection == null) null
            else (0 until selection.length()).map { selection.getString(it) }.toSet()
        val order =
            ReaderLibrary.objects(book.getJSONObject("reading").getJSONArray("chapters")).map {
                it.getString("chapter_id")
            }
        val current = ReaderLibrary.objects(snapshot.optJSONArray("utterances")).firstOrNull {
            it.optString("logical_utterance_id") == snapshot.optJSONObject("playback")?.optString("logical_utterance_id")
        }?.optString("chapter_id")
        val at = current?.let { order.indexOf(it).coerceAtLeast(0) } ?: 0
        return ChapterOrder.nextPending(
            order.drop(at) + order.take(at),
            ids,
            selected,
            book.optString("requested_chapter_id"),
        )
    }

    fun prioritizeChapter(bookId: String, chapterId: String) {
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
        withLibraryLock {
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
            val proposed =
                if (pending["requested_chapter_command"] is Map<*, *>) emptyMap()
                else
                    mapOf(
                        "command_id" to UUID.randomUUID().toString(),
                        "book_id" to bookId,
                        "expected_revision" to
                            observeForUi(bookId).getJSONObject("snapshot").getLong("revision"),
                        "type" to "set_listening_position",
                        "payload" to
                            mapOf("logical_utterance_id" to logicalUtteranceId, "sample_frame" to 0),
                    )
            pending =
                BookMetadata.journalConsumption(pending, chapterId, token, proposed)
                    ?: return@withLibraryLock false
            writeOwnedMetadata(bookId, JSONObject(pending))
            val envelope = JSONObject(pending).getJSONObject("requested_chapter_command")
            val receipt = conductor(JSONObject().put("action", "command").put("command", envelope))
            if (receipt.optBoolean("accepted")) {
                val consumed =
                    BookMetadata.consume(pending, chapterId, token) ?: return@withLibraryLock false
                writeOwnedMetadata(bookId, JSONObject(consumed))
                return@withLibraryLock true
            }
            val error = receipt.optJSONObject("error")
            val conflict =
                error?.optString("code") == "revision_conflict" ||
                    error?.optString("message")?.startsWith("revision_conflict:") == true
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
            // Reading is an immutable private view; preserve its tree instead of recursively copying it.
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
        check(ModelPacks(context).installed("cast")) {
            "Install this book’s pinned character-understanding pack in Models before continuing."
        }
        val grants = ReaderLibrary.objects(book.getJSONArray("grants")).toMutableList()
        val output =
            invoke(
                "cast",
                "cast.attribute",
                JSONObject()
                    .put("reading_book", book.getJSONObject("reading_ref"))
                    .put("segmentation", chapter.getJSONObject("segmentation"))
                    .put("cast_candidates", book.getJSONObject("candidates")),
                grants,
                pinnedProfile = profile,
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
                            val request =
                                JSONObject().put("schema_version", 1).put("action", "describe")
                            val response =
                                JSONObject(NativeBridge.call("voice", path, request.toString()))
                            when {
                                response.optBoolean("ok") -> response.getJSONObject("result")
                                response.has("operations") -> response
                                else -> null
                            }?.let { plain(it) }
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
            JSONObject().put("schema_id", "whisperbook.$schema").put("schema_version", 1)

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
