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
}

/**
 * Composition and local artifact resolution only. Processor semantics remain behind their C ABI.
 */
class NativeComposition(val context: Context) {
    val home = File(context.filesDir, "library").apply { mkdirs() }
    val store = File(home, "store").apply { mkdirs() }
    val database = File(home, "conductor.sqlite").path
    val bookFile = File(home, "current-book.json")

    fun current(): JSONObject? = if (bookFile.exists()) JSONObject(bookFile.readText()) else null

    fun persist(book: JSONObject) {
        atomic(bookFile, book.toString().toByteArray())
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
                                visit(JSONObject(file.readText()))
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
    ): List<JSONObject> {
        // A companion choice never replaces a selected local neural profile.
        val target = if (module == "cast" && ModelPacks(context).selected("cast")) null else offload
        val executionProfile =
            if (target == null) profile(module, settings) else baselineProfile(module, settings)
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
                val response = JSONObject(NativeBridge.call(module, database, wrapper.toString()))
                check(response.optBoolean("ok")) {
                    response.optJSONObject("error")?.optString("message") ?: "Planning failed"
                }
                val array = response.getJSONArray("result")
                (0 until array.length()).map { array.getJSONObject(it) }
            } else
                NativeDeadline.run(this, module) {
                        NativeBridge.call(module, store.path, invocation.toString())
                    }
                    .lineSequence()
                    .filter { it.isNotBlank() }
                    .map { JSONObject(it) }
                    .toList()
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
        val refs = completed.getJSONObject("result").getJSONArray("output_refs")
        return (0 until refs.length()).map { refs.getJSONObject(it) }
    }

    fun command(bookId: String, kind: String, payload: JSONObject = JSONObject()): JSONObject {
        repeat(3) { attempt ->
            val revision =
                if (kind == "open_book") 0
                else observe(bookId).getJSONObject("snapshot").getLong("revision")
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

    private fun conductor(request: JSONObject): JSONObject {
        request.put("schema_version", 1).put("store_path", store.path)
        val result = JSONObject(NativeBridge.call("conductor", database, request.toString()))
        check(result.optBoolean("ok")) {
            result.optJSONObject("error")?.optString("message") ?: "Library unavailable"
        }
        return result.getJSONObject("result")
    }

    fun profile(module: String, settings: JSONObject): JSONObject =
        if (module in listOf("voice", "cast") && ModelPacks(context).selected(module))
            ModelPacks(context).profile(module, settings)
        else baselineProfile(module, settings)

    private fun baselineProfile(module: String, settings: JSONObject) =
        JSONObject()
            .put("profile_id", if (module == "voice") "android-system-tts-v1" else "default")
            .put("adapter_id", "whisperbook-$module")
            .put("adapter_version", "0.1.0")
            .put("model_assets", JSONArray())
            .put("settings", settings)

    fun importText(name: String, text: String, language: String): JSONObject =
        importDocument(name, text.toByteArray(), "text/plain", language)

    fun importDocument(
        name: String,
        bytes: ByteArray,
        mediaType: String,
        language: String,
        offload: OffloadTarget? = null,
    ): JSONObject {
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
        fun run(module: String, operation: String, payload: JSONObject): JSONObject {
            val outputs =
                invoke(module, operation, payload, all, offload = offload, localScope = bookId)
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
        val readingData = artifact(reading)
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
        val chapterPlans =
            JSONArray(
                segments.mapIndexed { index, segmentation ->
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
        if (runCatching { observe(bookId) }.isFailure)
            command(
                bookId,
                "open_book",
                JSONObject()
                    .put("source_snapshot", source)
                    .put(
                        "profile",
                        if (ModelPacks(context).installed("voice")) profile("voice", JSONObject())
                        else baselineProfile("voice", JSONObject()),
                    )
                    .put("input_artifacts", JSONArray(all)),
            )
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
                .put("candidates", candidates)
                .put("grants", JSONArray(all))
        offload?.let { book.put("companion", it.json()) }
        persist(book)
        attemptFile.delete()
        return book
    }

    companion object {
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
