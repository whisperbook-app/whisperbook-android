package com.whisperbook.modular

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import android.util.Base64
import java.io.BufferedReader
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.RandomAccessFile
import java.math.BigDecimal
import java.net.URI
import java.net.URLEncoder
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import org.json.JSONArray
import org.json.JSONObject

/**
 * Companion v2.0.0 HTTPS adapter (ADR 0028).
 *
 * Key upgrades over v1:
 * - `/v2/` routes + `GET /healthz`
 * - Batch dedup via `POST /v2/artifacts/exists`
 * - Streaming `PUT` and `GET /v2/artifacts/{sha256}` (zero whole-file RAM buffers)
 * - Live SSE (`Accept: text/event-stream`) with long-poll fallback (`?wait_ms=25000`)
 * - `POST /v2/executions/{id}/cancel` shorthand
 * - SPKI SHA-256 + leaf DER SHA-256 certificate pinning
 * - Opt-in blind E2EE sync plane (`/v2/sync/{vault_id}/deltas`) using local AES-256-GCM
 * - RFC 8785 canonicalization supporting finite floating-point settings (e.g. `speed: 1.0`)
 */
class CompanionClient(context: Context) {
    private val appContext = context.applicationContext ?: context
    private val root = File(context.noBackupFilesDir, "companion").apply { mkdirs() }
    private val credentials = AtomicFile(File(root, "connection.enc"))
    private val databaseFile = File(root, "remote-executions.sqlite")
    private val knownPairings = AtomicFile(File(root, "pairings-known.json"))
    private val syncSettingsFile = AtomicFile(File(root, "sync-config.json"))

    data class ConnectionSummary(
        val endpoint: String,
        val certificateSha256: String,
        val clientId: String,
        val bookIds: List<String>,
        val selectedBookId: String?,
        val pairingId: String = "",
    )

    data class SyncConfig(
        val enabled: Boolean = false,
        val vaultId: String = "",
        val lastCursor: Long = 0L,
    )

    data class SyncDelta(
        val cursor: Long,
        val deltaId: String,
        val deviceId: String,
        val payload: JSONObject,
    )

    class RemoteExecutionException(val error: JSONObject, val receipt: JSONObject) :
        IOException(error.optString("message", "Remote execution failed"))

    class HttpException(val status: Int, val response: JSONObject) :
        IOException(
            response.optJSONObject("error")?.optString("message") ?: "Companion HTTP $status"
        )

    private data class Connection(
        val endpoint: String,
        val pin: String,
        val token: String,
        val clientId: String,
        val bookIds: List<String>,
        val selectedBookId: String?,
        val pairingId: String,
    ) {
        fun summary() =
            ConnectionSummary(endpoint, pin, clientId, bookIds, selectedBookId, pairingId)

        fun journalScope(): String =
            sha256("$endpoint\n$pin\n$clientId".toByteArray(Charsets.UTF_8))

        fun forBook(bookId: String?): Connection =
            if (bookId == null) this
            else copy(selectedBookId = bookId, bookIds = (bookIds + bookId).distinct())

        fun scope(): String =
            sha256("$endpoint\n$pin\n$clientId\n$selectedBookId".toByteArray(Charsets.UTF_8))
    }

    private data class Job(
        val id: String,
        val request: String,
        val digest: String,
        val cursor: Long,
    )

    fun isPaired(): Boolean = loadConnection()?.let { it.selectedBookId in it.bookIds } ?: false

    fun connectionSummary(): ConnectionSummary? = loadConnection()?.summary()

    /** Quick reachability probe via `GET /healthz`. */
    fun healthz(): Boolean {
        val c = loadConnection() ?: return false
        return runCatching {
                val res = jsonRequest(c.endpoint, c.pin, null, "GET", "/healthz")
                res.optBoolean("ok", true)
            }
            .getOrDefault(false)
    }

    /** Pairs using a parsed `whisperbook://pair?...` URI. */
    fun pairUri(rawUri: String, bookId: String? = null): ConnectionSummary {
        val parsed = PairingUri.parse(rawUri)
        return pair(parsed.endpoint, parsed.pinSha256, parsed.token, parsed.clientId, bookId)
    }

    fun pair(
        endpoint: String,
        certificateOrSpkiSha256: String,
        oneTimeToken: String,
        clientId: String,
        bookId: String? = null,
    ): ConnectionSummary {
        val normalized = validateEndpoint(endpoint)
        val pin = validatePin(certificateOrSpkiSha256)
        require(oneTimeToken.length >= 16 && clientId.isNotBlank()) {
            "A pairing token and client ID are required"
        }
        val response =
            jsonRequest(
                normalized,
                pin,
                null,
                "POST",
                "/v2/pair",
                JSONObject().put("pairing_token", oneTimeToken).put("client_id", clientId),
            )
        require(response.getString("client_id") == clientId) {
            "Pairing returned a different client identity"
        }
        val token = response.getString("token")
        require(token.length >= 16) { "Pairing returned an invalid bearer token" }
        val books = strings(response.getJSONArray("book_ids"))
        require(books.all { it.isNotBlank() } && books.distinct().size == books.size)
        val selected = bookId?.takeIf { it in books } ?: books.singleOrNull()
        val connection = savePaired(normalized, pin, token, clientId, books, selected)
        if (bookId != null && bookId !in books)
            error("This pairing does not grant the selected book; choose an authorized book")
        return connection.summary()
    }

    private fun savePaired(
        endpoint: String,
        pin: String,
        token: String,
        clientId: String,
        books: List<String>,
        selected: String?,
    ): Connection {
        val current = runCatching { loadConnection() }.getOrNull()
        val currentEntry = current?.let { Offload.Pairing(it.clientId, it.pin) to it.pairingId }
        val next = Offload.Pairing(clientId, pin)
        val pairingId =
            Offload.pairingIdFor(readKnownPairings() + listOfNotNull(currentEntry), next) {
                UUID.randomUUID().toString()
            }
        runCatching { rememberPairings(listOfNotNull(currentEntry) + (next to pairingId)) }
        return Connection(endpoint, pin, token, clientId, books, selected, pairingId)
            .also(::saveConnection)
    }

    private fun readKnownPairings(): List<Pair<Offload.Pairing, String>> =
        runCatching {
                val array = JSONArray(String(knownPairings.readFully(), Charsets.UTF_8))
                (0 until array.length()).map {
                    val entry = array.getJSONObject(it)
                    Offload.Pairing(
                        entry.getString("client_id"),
                        entry.getString("certificate_sha256"),
                    ) to entry.getString("pairing_id")
                }
            }
            .getOrDefault(emptyList())

    private fun rememberPairings(pairings: List<Pair<Offload.Pairing, String>>) {
        val latest =
            pairings
                .filter { it.second.isNotEmpty() }
                .foldRight(emptyList<Pair<Offload.Pairing, String>>()) { entry, later ->
                    if (later.any { Offload.samePairing(it.first, entry.first) }) later
                    else listOf(entry) + later
                }
        val kept =
            (readKnownPairings().filterNot { (known, _) ->
                    latest.any { Offload.samePairing(known, it.first) }
                } + latest)
                .takeLast(KNOWN_PAIRINGS)
        val array =
            JSONArray(
                kept.map { (pairing, id) ->
                    JSONObject()
                        .put("client_id", pairing.clientId)
                        .put("certificate_sha256", pairing.pin.lowercase())
                        .put("pairing_id", id)
                }
            )
        val out = knownPairings.startWrite()
        try {
            out.write(array.toString().toByteArray(Charsets.UTF_8))
            knownPairings.finishWrite(out)
        } catch (e: Exception) {
            knownPairings.failWrite(out)
            throw e
        }
    }

    fun selectBook(bookId: String): ConnectionSummary {
        val connection = requireConnection(false)
        require(bookId in connection.bookIds) { "The paired client has no grant for that book" }
        return connection.copy(selectedBookId = bookId).also(::saveConnection).summary()
    }

    fun disconnect() = credentialIo {
        loaded = null
        credentials.delete()
    }

    fun capabilities(): JSONObject {
        val c = requireConnection(false)
        return jsonRequest(c.endpoint, c.pin, c.token, "GET", "/v2/capabilities")
    }

    /** Fetch Companion's Model Library catalog (`GET /v2/packs`, ADR 0030). */
    fun listPacks(): JSONObject {
        val c = requireConnection(false)
        return jsonRequest(c.endpoint, c.pin, c.token, "GET", "/v2/packs")
    }

    /**
     * Trigger a catalog-ID-only download/install on Companion (`POST /v2/packs/{packId}/install`).
     * Never sends a URL; requires `packs.allow_remote_management = true` on Companion.
     */
    fun installPack(packId: String, acceptLicense: Boolean = false): JSONObject {
        val c = requireConnection(false)
        val encoded = URLEncoder.encode(packId, "UTF-8").replace("+", "%20")
        val body = JSONObject().put("accept_license", acceptLicense)
        val res =
            jsonRequest(
                c.endpoint,
                c.pin,
                c.token,
                "POST",
                "/v2/packs/$encoded/install",
                body = body,
                readTimeoutMs = 300_000,
            )
        refreshCapabilities()
        return res
    }

    /** Remove an installed pack on Companion (`DELETE /v2/packs/{packId}`). */
    fun removePack(packId: String): JSONObject {
        val c = requireConnection(false)
        val encoded = URLEncoder.encode(packId, "UTF-8").replace("+", "%20")
        val res = jsonRequest(c.endpoint, c.pin, c.token, "DELETE", "/v2/packs/$encoded")
        refreshCapabilities()
        return res
    }

    private class CapabilityCache(
        val key: String,
        val document: JSONObject?,
        val failure: IOException?,
        val at: Long,
    )

    @Volatile internal var clock: () -> Long = System::currentTimeMillis
    @Volatile internal var capabilityAttempts = 0
    @Volatile private var capabilityCache: CapabilityCache? = null

    fun refreshCapabilities() {
        capabilityCache = null
    }

    private fun cachedCapabilities(c: Connection): JSONObject {
        val key = sha256("${c.endpoint}\n${c.pin}\n${c.token}".toByteArray(Charsets.UTF_8))
        capabilityCache
            ?.takeIf { it.key == key && (it.failure == null || clock() - it.at < FAILURE_TTL_MS) }
            ?.let {
                return it.document ?: throw it.failure!!
            }
        capabilityAttempts++
        val document =
            try {
                jsonRequest(c.endpoint, c.pin, c.token, "GET", "/v2/capabilities")
            } catch (e: IOException) {
                if (!isInterruption(e)) capabilityCache = CapabilityCache(key, null, e, clock())
                throw e
            }
        capabilityCache = CapabilityCache(key, document, null, clock())
        return document
    }

    fun residentModelAssets(): Map<String, Set<String>> =
        residentModelAssets(cachedCapabilities(requireConnection(false)))

    private fun residentModelAssets(capabilities: JSONObject): Map<String, Set<String>> {
        val modules = capabilities.optJSONArray("modules") ?: return emptyMap()
        val result = mutableMapOf<String, Set<String>>()
        for (i in 0 until modules.length()) {
            val module = modules.getJSONObject(i)
            val assets = module.optJSONArray("resident_model_assets") ?: continue
            result[module.getString("adapter_id")] =
                (0 until assets.length())
                    .map { assets.getJSONObject(it).getString("sha256") }
                    .toSet()
        }
        return result
    }

    fun holds(profile: JSONObject): Boolean {
        val shas = assetShas(profile)
        if (shas.isEmpty()) return true
        return Offload.holds(residentModelAssets()[profile.getString("adapter_id")], shas)
    }

    fun releasesJobs(): Boolean =
        Offload.releasesJobs(limitNames(cachedCapabilities(requireConnection(false))))

    fun relaysTelemetry(): Boolean =
        hasFeature(cachedCapabilities(requireConnection(false)), "telemetry_relay")

    fun supportsSyncPlane(): Boolean =
        hasFeature(cachedCapabilities(requireConnection(false)), "e2ee_sync")

    private fun hasFeature(capabilities: JSONObject, name: String): Boolean {
        val features = capabilities.optJSONArray("features") ?: return false
        return (0 until features.length()).any { features.optString(it) == name }
    }

    fun relayTelemetry(records: List<String>): Int {
        require(records.size in 1..500)
        val c = requireConnection(false)
        val body = JSONObject().put("records", JSONArray(records.map { JSONObject(it) }))
        return jsonRequest(c.endpoint, c.pin, c.token, "POST", "/v2/telemetry", body)
            .getInt("accepted")
    }

    fun ownBooks(): Boolean = ownBooks(cachedCapabilities(requireConnection(false)))

    private fun ownBooks(capabilities: JSONObject): Boolean =
        hasFeature(capabilities, "client_books")

    fun createBook(bookId: String) {
        val c = requireConnection(false)
        createBookFor(c, bookId)
    }

    private fun createBookFor(c: Connection, bookId: String) {
        val response =
            jsonRequest(
                c.endpoint,
                c.pin,
                c.token,
                "POST",
                "/v2/books",
                JSONObject().put("book_id", bookId),
            )
        require(
            response.getString("book_id") == bookId && response.getString("state") == "active"
        ) {
            "Companion did not create the book"
        }
        createdBooks.add(c.journalScope() + "\n" + bookId)
    }

    fun deleteBook(bookId: String, expectedPairing: String? = null) {
        val c = requireConnection(false)
        if (expectedPairing != null && c.pairingId != expectedPairing) return
        try {
            jsonRequest(c.endpoint, c.pin, c.token, "DELETE", "/v2/books/${component(bookId)}")
        } catch (e: HttpException) {
            if (e.status != 404) throw e
        }
        forgetBookState(c, bookId)
    }

    private fun forgetBookState(c: Connection, bookId: String) {
        createdBooks.remove(c.journalScope() + "\n" + bookId)
        clearJournal(c, bookId)
        clearJobs(c, bookId)
    }

    internal fun forgetBookState(bookId: String) = forgetBookState(requireConnection(false), bookId)

    private fun clearJobs(c: Connection, bookId: String) = database {
        val scope = c.forBook(bookId).scope()
        it.execSQL("DELETE FROM jobs WHERE scope=?", arrayOf(scope))
        it.execSQL("DELETE FROM controls WHERE scope=?", arrayOf(scope))
    }

    private val createdBooks: MutableSet<String> =
        java.util.Collections.synchronizedSet(mutableSetOf())

    private fun assetShas(profile: JSONObject): List<String> {
        val assets = profile.optJSONArray("model_assets") ?: return emptyList()
        return (0 until assets.length()).map { assets.getJSONObject(it).getString("sha256") }
    }

    private fun journalFor(c: Connection): UploadJournal {
        val scope = c.journalScope()
        val book = c.selectedBookId!!
        return object : UploadJournal {
            override fun uploaded(): Set<String> = database { db ->
                db.rawQuery(
                        "SELECT sha256 FROM uploads WHERE scope=? AND book=?",
                        arrayOf(scope, book),
                    )
                    .use { cursor ->
                        buildSet { while (cursor.moveToNext()) add(cursor.getString(0)) }
                    }
            }

            override fun record(sha: String) = database {
                it.execSQL(
                    "INSERT OR IGNORE INTO uploads(scope,book,sha256) VALUES(?,?,?)",
                    arrayOf(scope, book, sha),
                )
            }

            override fun clear() = clearJournal(c, book)
        }
    }

    private fun clearJournal(c: Connection, bookId: String) = database {
        it.execSQL(
            "DELETE FROM uploads WHERE scope=? AND book=?",
            arrayOf(c.journalScope(), bookId),
        )
    }

    /** Batch-checks which digests already exist in Companion's CAS (`POST /v2/artifacts/exists`). */
    private fun queryExistingArtifacts(c: Connection, digests: List<String>): Set<String> {
        if (digests.isEmpty()) return emptySet()
        val result = mutableSetOf<String>()
        for (chunk in digests.distinct().chunked(512)) {
            val response =
                jsonRequest(
                    c.endpoint,
                    c.pin,
                    c.token,
                    "POST",
                    "/v2/artifacts/exists",
                    JSONObject()
                        .put("book_id", c.selectedBookId)
                        .put("sha256", JSONArray(chunk)),
                )
            val existing = response.optJSONArray("existing") ?: continue
            for (i in 0 until existing.length()) result.add(existing.getString(i))
        }
        return result
    }

    fun upload(reference: JSONObject, bytes: ByteArray) =
        uploadBytesFor(requireConnection(), reference, bytes)

    private fun uploadBytesFor(c: Connection, reference: JSONObject, bytes: ByteArray) {
        verifyBytes(reference, bytes)
        val headers = artifactHeaders(reference)
        val response =
            request(c.endpoint, c.pin, c.token, "PUT", artifactPath(c, reference), bytes, headers)
        val returned = JSONObject(response.toString(Charsets.UTF_8)).getJSONObject("artifact")
        require(referenceKey(returned) == referenceKey(reference)) {
            "Host changed the uploaded artifact reference"
        }
    }

    /** Streaming `PUT /v2/artifacts/{sha256}` directly from disk (zero full-file RAM copy). */
    private fun uploadFileFor(c: Connection, reference: JSONObject, file: File) {
        validateReference(reference)
        require(file.isFile && file.length() == reference.getLong("byte_length")) {
            "Local artifact length mismatch before upload"
        }
        val path = artifactPath(c, reference)
        val connection = openPinned(c.endpoint, c.pin, c.token, "PUT", path, artifactHeaders(reference))
        try {
            connection.doOutput = true
            connection.setFixedLengthStreamingMode(file.length())
            file.inputStream().use { src ->
                connection.outputStream.use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = src.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                    }
                    out.flush()
                }
            }
            val bytes = readResponseBytes(connection)
            val returned = JSONObject(bytes.toString(Charsets.UTF_8)).getJSONObject("artifact")
            require(referenceKey(returned) == referenceKey(reference)) {
                "Host changed the uploaded artifact reference"
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun artifactHeaders(reference: JSONObject) =
        mapOf(
            "x-artifact-schema-id" to reference.getString("schema_id"),
            "x-artifact-schema-version" to reference.getInt("schema_version").toString(),
            "x-artifact-media-type" to reference.getString("media_type"),
            "x-artifact-byte-length" to reference.getLong("byte_length").toString(),
        )

    fun download(reference: JSONObject): ByteArray {
        val c = requireConnection()
        validateReference(reference)
        return request(c.endpoint, c.pin, c.token, "GET", artifactPath(c, reference)).also {
            verifyBytes(reference, it)
        }
    }

    /** Streaming download into [consumer] without buffering large audio blobs on heap. */
    private fun downloadStreamFor(
        c: Connection,
        reference: JSONObject,
        consumer: (InputStream) -> Unit,
    ) {
        validateReference(reference)
        val connection = openPinned(c.endpoint, c.pin, c.token, "GET", artifactPath(c, reference))
        try {
            val status = connection.responseCode
            if (status !in 200..299) {
                val bytes = connection.errorStream?.use { it.readBytes() } ?: ByteArray(0)
                throw httpErrorFromBytes(status, bytes)
            }
            connection.inputStream.use { input -> consumer(input) }
        } finally {
            connection.disconnect()
        }
    }

    /**
     * Streaming Companion v2 execution: batch dedup check (`POST /v2/artifacts/exists`),
     * streaming file uploads, live SSE (`Accept: text/event-stream`) with long-poll fallback
     * (`?wait_ms=25000`), and streaming artifact materialization.
     */
    fun executeStreaming(
        localKey: String,
        request: JSONObject,
        inputFile: (JSONObject) -> File,
        storeStream: (JSONObject, InputStream) -> Unit,
        onEvent: (JSONObject) -> Unit = {},
        bookId: String? = null,
        expectedPairing: String? = null,
    ): JSONObject {
        val paired = requireConnection(bookId == null)
        if (expectedPairing != null && paired.pairingId != expectedPairing)
            throw IOException("The paired server changed")
        val c = paired.forBook(bookId)
        val capabilities = cachedCapabilities(c)
        val residentAll = residentModelAssets(capabilities)
        val holds = { adapter: String, shas: List<String> ->
            Offload.holds(residentAll[adapter], shas)
        }
        validateOffloadRequest(request, holds)
        val immutableRequest = JSONObject(canonical(request))
        val job = job(c, localKey, immutableRequest)
        val inputs = immutableRequest.getJSONArray("input_artifacts")
        val references =
            (0 until inputs.length()).associate {
                inputs.getJSONObject(it).let { ref -> ref.getString("sha256") to ref }
            }
        val resident =
            residentAll[immutableRequest.getJSONObject("execution_profile").getString("adapter_id")]
                ?: emptySet()
        val ownBook = bookId != null && ownBooks(capabilities)
        val journal = journalFor(c)
        val submitted =
            Offload.submit(
                references.keys.toList(),
                resident,
                journal,
                upload = { sha ->
                    val reference = references.getValue(sha)
                    uploadFileFor(c, reference, inputFile(reference))
                },
                prepare = { retry ->
                    if (ownBook && (retry || c.journalScope() + "\n" + bookId !in createdBooks))
                        createBookFor(c, bookId!!)
                    // Batch dedup via POST /v2/artifacts/exists so we never re-upload blobs the host already holds!
                    val missing = Offload.inputsToUpload(references.keys.toList(), journal.uploaded(), resident)
                    if (missing.isNotEmpty()) {
                        runCatching { queryExistingArtifacts(c, missing) }
                            .getOrDefault(emptySet())
                            .forEach { journal.record(it) }
                    }
                },
                send = {
                    jsonRequest(
                        c.endpoint,
                        c.pin,
                        c.token,
                        "POST",
                        "/v2/executions",
                        JSONObject()
                            .put("execution_id", job.id)
                            .put("book_id", c.selectedBookId)
                            .put("request", JSONObject(job.request)),
                    )
                },
                lost = {
                    it is HttpException &&
                        Offload.isLostArtifact(
                            it.status,
                            it.response.optJSONObject("error")?.optString("code"),
                        )
                },
            )
        verifyReceipt(c, job, submitted)
        if (Offload.historyRestarted(job.cursor, submitted.getLong("next_cursor")))
            resetCursor(c, localKey)
        saveReceipt(c, localKey, submitted, null)
        var lastRetried = 0
        while (true) {
            if (Thread.currentThread().isInterrupted)
                throw InterruptedException(
                    "Offload interrupted; remote execution remains resumable"
                )
            val receipt = observeSseOrLongPoll(c, localKey, onEvent)
            val snapshot = receipt.getJSONObject("snapshot")
            when (snapshot.getString("state")) {
                "queued",
                "running" -> continue
                "completed" -> {
                    val result = snapshot.getJSONObject("result")
                    require(
                        canonical(
                            semanticProfileOnly(
                                result
                                    .getJSONObject("implementation_provenance")
                                    .getJSONObject("execution_profile")
                            )
                        ) == canonical(semanticProfileOnly(immutableRequest.getJSONObject("execution_profile")))
                    ) {
                        "Remote execution changed the requested profile"
                    }
                    materializeStreaming(c, immutableRequest, result, holds, storeStream)
                    Offload.release(
                        serverReleases = Offload.releasesJobs(limitNames(capabilities)),
                        delete = {
                            jsonRequest(
                                c.endpoint,
                                c.pin,
                                c.token,
                                "DELETE",
                                "/v2/executions/${component(job.id)}",
                            )
                        },
                        gone = { it is HttpException && it.status == 404 },
                        forget = { forgetJob(c, localKey) },
                    )
                    return result
                }
                "failed",
                "cancelled" -> {
                    val error = snapshot.getJSONObject("error")
                    val attempt = Offload.attemptOf(snapshot.optString("attempt_id"))
                    when (
                        Offload.afterFailure(
                            cancelled = snapshot.getString("state") == "cancelled",
                            retryable = error.optBoolean("retryable", false),
                            attempt = attempt,
                            lastRetried = lastRetried,
                            maxAttempts =
                                capabilities.optJSONObject("limits")?.optInt("max_attempts", 0) ?: 0,
                        )
                    ) {
                        Offload.AfterFailure.RETRY -> {
                            controlFor(c, localKey, "retry-$attempt", "retry")
                            lastRetried = attempt
                            continue
                        }
                        Offload.AfterFailure.FORGET -> forgetJob(c, localKey)
                        Offload.AfterFailure.KEEP -> Unit
                    }
                    throw RemoteExecutionException(error, receipt)
                }
                else -> error("Unknown companion execution state")
            }
        }
    }

    /** Convenience ByteArray overload preserved for unit tests and in-memory callers. */
    fun execute(
        localKey: String,
        request: JSONObject,
        inputBytes: (JSONObject) -> ByteArray,
        storeBytes: (JSONObject, ByteArray) -> Unit,
        onEvent: (JSONObject) -> Unit = {},
        bookId: String? = null,
        expectedPairing: String? = null,
    ): JSONObject {
        val tempDir = File(root, "tmp-exec-${UUID.randomUUID()}").apply { mkdirs() }
        return try {
            executeStreaming(
                localKey = localKey,
                request = request,
                inputFile = { ref ->
                    val f = File(tempDir, ref.getString("sha256"))
                    if (!f.exists()) f.writeBytes(inputBytes(ref))
                    f
                },
                storeStream = { ref, input -> storeBytes(ref, input.readBytes()) },
                onEvent = onEvent,
                bookId = bookId,
                expectedPairing = expectedPairing,
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }

    /**
     * Streams live events via SSE (`Accept: text/event-stream`), falling back transparently to
     * server-held long-poll (`?wait_ms=25000`) if the connection drops or proxy buffers SSE.
     */
    private fun observeSseOrLongPoll(
        c: Connection,
        localKey: String,
        onEvent: (JSONObject) -> Unit,
    ): JSONObject {
        val job = existingJob(c, localKey)
        val ssePath = "/v2/executions/${component(job.id)}/events?cursor=${job.cursor}"
        val connection =
            openPinned(
                c.endpoint,
                c.pin,
                c.token,
                "GET",
                ssePath,
                mapOf("Accept" to "text/event-stream", "Cache-Control" to "no-cache"),
                readTimeoutMs = 35_000,
            )
        try {
            val status = connection.responseCode
            if (status !in 200..299) {
                val errBytes = connection.errorStream?.use { it.readBytes() } ?: ByteArray(0)
                throw httpErrorFromBytes(status, errBytes)
            }
            val contentType = connection.contentType.orEmpty().lowercase()
            if (contentType.contains("text/event-stream")) {
                var lastCursor = job.cursor
                var terminalSeen = false
                BufferedReader(InputStreamReader(connection.inputStream, Charsets.UTF_8)).use { reader ->
                    var dataBuf = StringBuilder()
                    var currentId: Long? = null
                    while (!Thread.currentThread().isInterrupted) {
                        val line = reader.readLine() ?: break
                        when {
                            line.startsWith("id:") ->
                                currentId = line.substring(3).trim().toLongOrNull()
                            line.startsWith("data:") -> {
                                if (dataBuf.isNotEmpty()) dataBuf.append('\n')
                                dataBuf.append(line.substring(5).trim())
                            }
                            line.isEmpty() && dataBuf.isNotEmpty() -> {
                                val payload = dataBuf.toString()
                                dataBuf = StringBuilder()
                                val parsed = runCatching { JSONObject(payload) }.getOrNull()
                                if (parsed != null) {
                                    if (parsed.has("snapshot")) {
                                        verifyReceipt(c, job, parsed)
                                        val next = parsed.getLong("next_cursor")
                                        saveReceipt(c, localKey, parsed, next)
                                        val st = parsed.getJSONObject("snapshot").optString("state")
                                        if (st in setOf("completed", "failed", "cancelled")) {
                                            return parsed
                                        }
                                    } else if (parsed.has("type")) {
                                        onEvent(parsed)
                                        if (currentId != null && currentId > lastCursor) {
                                            lastCursor = currentId
                                        }
                                        val evType = parsed.optString("type")
                                        if (evType in setOf("completed", "failed", "cancelled")) {
                                            terminalSeen = true
                                            break
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (terminalSeen) {
                    return observeLongPoll(c, localKey, onEvent, waitMs = 0)
                }
            } else {
                val body = connection.inputStream.use { it.readBytes() }
                val receipt = JSONObject(body.toString(Charsets.UTF_8))
                return processObservationReceipt(c, localKey, job, receipt, onEvent)
            }
        } catch (e: IOException) {
            if (e is HttpException || isInterruption(e)) throw e
            // Fall through to single long-poll observation on transient SSE stream close.
        } finally {
            connection.disconnect()
        }
        return observeLongPoll(c, localKey, onEvent, waitMs = 25_000)
    }

    private fun observeLongPoll(
        c: Connection,
        localKey: String,
        onEvent: (JSONObject) -> Unit,
        waitMs: Int = 25_000,
    ): JSONObject {
        val job = existingJob(c, localKey)
        val suffix = if (waitMs > 0) "&wait_ms=$waitMs" else ""
        val receipt =
            jsonRequest(
                c.endpoint,
                c.pin,
                c.token,
                "GET",
                "/v2/executions/${component(job.id)}/events?cursor=${job.cursor}$suffix",
                readTimeoutMs = (waitMs + 15_000).coerceAtLeast(30_000),
            )
        return processObservationReceipt(c, localKey, job, receipt, onEvent)
    }

    private fun processObservationReceipt(
        c: Connection,
        localKey: String,
        job: Job,
        receipt: JSONObject,
        onEvent: (JSONObject) -> Unit,
    ): JSONObject {
        verifyReceipt(c, job, receipt)
        val next = receipt.getLong("next_cursor")
        require(next >= job.cursor) { "Companion observation cursor moved backwards" }
        saveReceipt(c, localKey, receipt, null)
        val events = receipt.getJSONObject("snapshot").getJSONArray("events")
        for (i in 0 until events.length()) onEvent(JSONObject(events.getJSONObject(i).toString()))
        saveReceipt(c, localKey, receipt, next)
        return receipt
    }

    fun observe(
        localKey: String,
        onEvent: (JSONObject) -> Unit = {},
        bookId: String? = null,
    ): JSONObject = observeLongPoll(requireConnection(bookId == null).forBook(bookId), localKey, onEvent, waitMs = 0)

    /** Shorthand cancel via `POST /v2/executions/{id}/cancel`. */
    fun cancelExecution(localKey: String, bookId: String? = null): JSONObject {
        val c = requireConnection(bookId == null).forBook(bookId)
        val job = existingJob(c, localKey)
        val receipt =
            jsonRequest(
                c.endpoint,
                c.pin,
                c.token,
                "POST",
                "/v2/executions/${component(job.id)}/cancel",
                JSONObject(),
            )
        verifyReceipt(c, job, receipt)
        saveReceipt(c, localKey, receipt, null)
        return receipt
    }

    fun control(
        localKey: String,
        commandKey: String,
        action: String,
        bookId: String? = null,
    ): JSONObject {
        require(action == "cancel" || action == "retry") {
            "Only cancel/retry controls are supported"
        }
        require(commandKey.isNotBlank())
        return controlFor(
            requireConnection(bookId == null).forBook(bookId),
            localKey,
            commandKey,
            action,
        )
    }

    private fun controlFor(
        c: Connection,
        localKey: String,
        commandKey: String,
        action: String,
    ): JSONObject {
        val job = existingJob(c, localKey)
        val prior = database { db ->
            db.rawQuery(
                    "SELECT request_json,response_json FROM controls WHERE scope=? AND local_key=? AND command_key=?",
                    arrayOf(c.scope(), localKey, commandKey),
                )
                .use { cursor ->
                    if (!cursor.moveToFirst()) null
                    else Pair(cursor.getString(0), cursor.getString(1))
                }
        }
        val command =
            if (prior != null) {
                JSONObject(prior.first).also {
                    require(it.getString("action") == action) {
                        "Command key is already bound to another action"
                    }
                }
            } else {
                val latest =
                    jsonRequest(
                        c.endpoint,
                        c.pin,
                        c.token,
                        "GET",
                        "/v2/executions/${component(job.id)}",
                    )
                verifyReceipt(c, job, latest)
                JSONObject()
                    .put("command_id", UUID.randomUUID().toString())
                    .put("expected_revision", latest.getLong("revision"))
                    .put("action", action)
            }
        if (prior?.second != null) return JSONObject(prior.second)
        val encoded = canonical(command)
        database { db ->
            db.execSQL(
                "INSERT OR IGNORE INTO controls(scope,local_key,command_key,request_json) VALUES(?,?,?,?)",
                arrayOf(c.scope(), localKey, commandKey, encoded),
            )
            db.rawQuery(
                    "SELECT request_json FROM controls WHERE scope=? AND local_key=? AND command_key=?",
                    arrayOf(c.scope(), localKey, commandKey),
                )
                .use {
                    check(it.moveToFirst() && it.getString(0) == encoded) {
                        "Concurrent control key conflict"
                    }
                }
        }
        val receipt =
            jsonRequest(
                c.endpoint,
                c.pin,
                c.token,
                "POST",
                "/v2/executions/${component(job.id)}/control",
                command,
            )
        verifyReceipt(c, job, receipt)
        database {
            it.execSQL(
                "UPDATE controls SET response_json=? WHERE scope=? AND local_key=? AND command_key=?",
                arrayOf(receipt.toString(), c.scope(), localKey, commandKey),
            )
        }
        saveReceipt(c, localKey, receipt, null)
        return receipt
    }

    // -----------------------------------------------------------------------
    // Opt-in Blind E2EE Sync Plane (`/v2/sync/{vault_id}/deltas`, ADR 0028)
    // -----------------------------------------------------------------------

    fun syncConfig(): SyncConfig =
        runCatching {
                val j = JSONObject(String(syncSettingsFile.readFully(), Charsets.UTF_8))
                SyncConfig(
                    enabled = j.optBoolean("enabled", false),
                    vaultId = j.optString("vault_id"),
                    lastCursor = j.optLong("last_cursor", 0L),
                )
            }
            .getOrDefault(SyncConfig())

    fun saveSyncConfig(config: SyncConfig) {
        val out = syncSettingsFile.startWrite()
        try {
            out.write(
                JSONObject()
                    .put("enabled", config.enabled)
                    .put("vault_id", config.vaultId)
                    .put("last_cursor", config.lastCursor)
                    .toString()
                    .toByteArray(Charsets.UTF_8)
            )
            syncSettingsFile.finishWrite(out)
        } catch (e: Exception) {
            syncSettingsFile.failWrite(out)
            throw e
        }
    }

    /**
     * Encrypts [plaintextPayload] locally with AES-256-GCM derived from [passphrase] + [vaultId]
     * and pushes an opaque ciphertext delta to `POST /v2/sync/{vault_id}/deltas`.
     */
    fun syncPushDelta(
        vaultId: String,
        passphrase: String,
        plaintextPayload: JSONObject,
        expectedCursor: Long,
        deltaId: String = UUID.randomUUID().toString(),
    ): Long {
        val c = requireConnection(false)
        val (ciphertextB64, nonceB64) = encryptSyncPayload(vaultId, passphrase, plaintextPayload)
        val body =
            JSONObject()
                .put("delta_id", deltaId)
                .put("device_id", c.clientId)
                .put("expected_cursor", expectedCursor)
                .put("ciphertext_b64", ciphertextB64)
                .put("nonce_b64", nonceB64)
        val response =
            jsonRequest(
                c.endpoint,
                c.pin,
                c.token,
                "POST",
                "/v2/sync/${component(vaultId)}/deltas",
                body,
            )
        val cursor = response.getLong("cursor")
        val cfg = syncConfig()
        if (cfg.vaultId == vaultId && cursor > cfg.lastCursor) {
            saveSyncConfig(cfg.copy(lastCursor = cursor))
        }
        return cursor
    }

    /** Pulls and locally decrypts opaque E2EE deltas since [sinceCursor]. */
    fun syncPullDeltas(
        vaultId: String,
        passphrase: String,
        sinceCursor: Long = 0L,
        limit: Int = 100,
    ): List<SyncDelta> {
        val c = requireConnection(false)
        val response =
            jsonRequest(
                c.endpoint,
                c.pin,
                c.token,
                "GET",
                "/v2/sync/${component(vaultId)}/deltas?since=$sinceCursor&limit=$limit",
            )
        val arr = response.optJSONArray("deltas") ?: JSONArray()
        val out = mutableListOf<SyncDelta>()
        var highest = sinceCursor
        for (i in 0 until arr.length()) {
            val row = arr.getJSONObject(i)
            val cursor = row.getLong("cursor")
            val payload =
                decryptSyncPayload(
                    vaultId,
                    passphrase,
                    row.getString("ciphertext_b64"),
                    row.getString("nonce_b64"),
                )
            out +=
                SyncDelta(
                    cursor = cursor,
                    deltaId = row.getString("delta_id"),
                    deviceId = row.getString("device_id"),
                    payload = payload,
                )
            if (cursor > highest) highest = cursor
        }
        val cfg = syncConfig()
        if (cfg.vaultId == vaultId && highest > cfg.lastCursor) {
            saveSyncConfig(cfg.copy(lastCursor = highest))
        }
        return out
    }

    fun syncDeleteVault(vaultId: String) {
        val c = requireConnection(false)
        try {
            jsonRequest(c.endpoint, c.pin, c.token, "DELETE", "/v2/sync/${component(vaultId)}")
        } catch (e: HttpException) {
            if (e.status != 404) throw e
        }
        saveSyncConfig(SyncConfig(enabled = false, vaultId = "", lastCursor = 0L))
    }

    fun savedReceipt(localKey: String, bookId: String? = null): JSONObject? {
        val c = requireConnection(bookId == null).forBook(bookId)
        return database { db ->
            db.rawQuery(
                    "SELECT receipt_json FROM jobs WHERE scope=? AND local_key=?",
                    arrayOf(c.scope(), localKey),
                )
                .use {
                    if (it.moveToFirst() && !it.isNull(0)) JSONObject(it.getString(0)) else null
                }
        }
    }

    private fun materializeStreaming(
        c: Connection,
        request: JSONObject,
        result: JSONObject,
        holds: (adapter: String, shas: List<String>) -> Boolean,
        storeStream: (JSONObject, InputStream) -> Unit,
    ) {
        val available = declaredInputs(request, result, holds)
        val held = residentShas(request, holds)
        var count = 0
        fun visit(reference: JSONObject, depth: Int) {
            if (
                depth > 0 &&
                    Offload.nestedReference(
                        reference.optString("sha256"),
                        reference.optLong("byte_length", -1),
                        held,
                    ) == Offload.Nested.HELD
            ) {
                available.add(referenceKey(reference, held))
                return
            }
            val key = referenceKey(reference)
            if (key in available) return
            require(depth <= 64 && count++ < 10000) { "Remote artifact graph exceeds limits" }
            val mediaType = reference.getString("media_type")
            val isJson = mediaType == "application/json" || mediaType.endsWith("+json")
            if (isJson) {
                val bytes = request(c.endpoint, c.pin, c.token, "GET", artifactPath(c, reference))
                verifyBytes(reference, bytes)
                available.add(key)
                val artifact = JSONObject(bytes.toString(Charsets.UTF_8))
                require(
                    artifact.getString("schema_id") == reference.getString("schema_id") &&
                        artifact.getInt("schema_version") == reference.getInt("schema_version")
                )
                walkReferences(artifact) { visit(it, depth + 1) }
                storeStream(reference, bytes.inputStream())
            } else {
                // Binary audio/image blobs stream straight into CAS without full-file ByteArray heap copies!
                downloadStreamFor(c, reference) { stream -> storeStream(reference, stream) }
                available.add(key)
            }
        }
        val outputs = result.getJSONArray("output_refs")
        for (i in 0 until outputs.length()) visit(outputs.getJSONObject(i), 0)
    }

    private fun verifyReceipt(c: Connection, job: Job, receipt: JSONObject) {
        val snapshot = receipt.getJSONObject("snapshot")
        require(
            snapshot.getString("execution_id") == job.id &&
                snapshot.getString("request_digest") == job.digest
        ) {
            "Companion receipt does not match the immutable request"
        }
        require(
            receipt.getLong("revision") >= 0 &&
                receipt.getLong("next_cursor") >= 0 &&
                snapshot.getLong("fence") >= 0
        )
        val events = snapshot.getJSONArray("events")
        for (i in 0 until events.length()) require(
            events.getJSONObject(i).getString("execution_id") == job.id
        )
        require(c.selectedBookId in c.bookIds)
    }

    private fun job(c: Connection, localKey: String, request: JSONObject): Job {
        require(localKey.isNotBlank() && localKey.length <= 1024)
        val encoded = canonical(request)
        val digest = sha256(encoded.toByteArray(Charsets.UTF_8))
        return database { db ->
            db.beginTransaction()
            try {
                db.execSQL(
                    "INSERT OR IGNORE INTO jobs(scope,local_key,execution_id,request_digest,request_json,cursor) VALUES(?,?,?,?,?,0)",
                    arrayOf(c.scope(), localKey, UUID.randomUUID().toString(), digest, encoded),
                )
                val result = readJob(db, c, localKey)
                require(result.request == encoded && result.digest == digest) {
                    "Logical stage key already belongs to different immutable work"
                }
                db.setTransactionSuccessful()
                result
            } finally {
                db.endTransaction()
            }
        }
    }

    private fun forgetJob(c: Connection, localKey: String) = database {
        it.execSQL("DELETE FROM jobs WHERE scope=? AND local_key=?", arrayOf(c.scope(), localKey))
        it.execSQL(
            "DELETE FROM controls WHERE scope=? AND local_key=?",
            arrayOf(c.scope(), localKey),
        )
    }

    private fun existingJob(c: Connection, localKey: String): Job = database {
        readJob(it, c, localKey)
    }

    private fun readJob(db: SQLiteDatabase, c: Connection, localKey: String): Job =
        db.rawQuery(
                "SELECT execution_id,request_json,request_digest,cursor FROM jobs WHERE scope=? AND local_key=?",
                arrayOf(c.scope(), localKey),
            )
            .use {
                require(it.moveToFirst()) { "No saved remote execution for this logical stage" }
                Job(it.getString(0), it.getString(1), it.getString(2), it.getLong(3))
            }

    private fun limitNames(capabilities: JSONObject): Set<String> =
        capabilities.optJSONObject("limits")?.keys()?.asSequence()?.toSet() ?: emptySet()

    private fun resetCursor(c: Connection, localKey: String) = database {
        it.execSQL(
            "UPDATE jobs SET cursor=0 WHERE scope=? AND local_key=?",
            arrayOf(c.scope(), localKey),
        )
    }

    private fun saveReceipt(c: Connection, localKey: String, receipt: JSONObject, cursor: Long?) =
        database { db ->
            if (cursor == null)
                db.execSQL(
                    "UPDATE jobs SET receipt_json=? WHERE scope=? AND local_key=?",
                    arrayOf(receipt.toString(), c.scope(), localKey),
                )
            else
                db.execSQL(
                    "UPDATE jobs SET receipt_json=?,cursor=MAX(cursor,?) WHERE scope=? AND local_key=?",
                    arrayOf<Any>(receipt.toString(), cursor, c.scope(), localKey),
                )
        }

    private class ExecutionDatabaseHelper(context: Context, path: String) :
        SQLiteOpenHelper(context, path, null, DATABASE_VERSION) {
        override fun onConfigure(db: SQLiteDatabase) {
            db.execSQL("PRAGMA synchronous=FULL")
        }

        override fun onCreate(db: SQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS jobs(scope TEXT,local_key TEXT,execution_id TEXT NOT NULL,request_digest TEXT NOT NULL,request_json TEXT NOT NULL,cursor INTEGER NOT NULL,receipt_json TEXT,PRIMARY KEY(scope,local_key))"
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS controls(scope TEXT,local_key TEXT,command_key TEXT,request_json TEXT NOT NULL,response_json TEXT,PRIMARY KEY(scope,local_key,command_key))"
            )
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS uploads(scope TEXT,book TEXT,sha256 TEXT,PRIMARY KEY(scope,book,sha256))"
            )
        }

        override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = onCreate(db)
    }

    private fun <T> database(block: (SQLiteDatabase) -> T): T =
        synchronized(databaseLock) {
            val path = databaseFile.absolutePath
            val helper =
                databaseHelpers[path]?.takeIf { databaseFile.exists() }
                    ?: run {
                        databaseHelpers.remove(path)?.close()
                        ExecutionDatabaseHelper(appContext, path).also {
                            databaseHelpers[path] = it
                        }
                    }
            block(helper.writableDatabase)
        }

    private fun requireConnection(requireBook: Boolean = true): Connection {
        val c = loadConnection() ?: error("Pair a companion explicitly before offloading")
        require(!requireBook || c.selectedBookId in c.bookIds) {
            "Choose one of the paired book grants"
        }
        return c
    }

    private fun saveConnection(c: Connection) = credentialIo {
        loaded = null
        val document =
            JSONObject()
                .put("endpoint", c.endpoint)
                .put("pin", c.pin)
                .put("token", c.token)
                .put("client_id", c.clientId)
                .put("book_ids", JSONArray(c.bookIds))
                .put("book_id", c.selectedBookId ?: JSONObject.NULL)
                .put("pairing_id", c.pairingId)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val encrypted = cipher.doFinal(document.toString().toByteArray(Charsets.UTF_8))
        val stream = credentials.startWrite()
        try {
            stream.write(byteArrayOf(1, cipher.iv.size.toByte()))
            stream.write(cipher.iv)
            stream.write(encrypted)
            credentials.finishWrite(stream)
        } catch (error: Throwable) {
            credentials.failWrite(stream)
            throw error
        }
    }

    @Volatile internal var connectionLoads = 0

    private class Loaded(val stamp: List<Long>, val connection: Connection)

    @Volatile private var loaded: Loaded? = null

    private fun fileStamp(file: File): List<Long> =
        listOf(
            runCatching { android.system.Os.stat(file.path).st_ino }.getOrDefault(-1L),
            file.lastModified(),
            file.length(),
        )

    private fun loadConnection(): Connection? = credentialIo {
        if (!credentials.baseFile.exists()) {
            loaded = null
            return@credentialIo null
        }
        val stamp = fileStamp(credentials.baseFile)
        loaded
            ?.takeIf { it.stamp == stamp }
            ?.let {
                return@credentialIo it.connection
            }
        connectionLoads++
        decrypt().also { loaded = Loaded(stamp, it) }
    }

    private fun decrypt(): Connection {
        val data = credentials.openRead().use { it.readBytes() }
        require(data.size >= 30 && data[0].toInt() == 1 && data[1].toInt() == 12) {
            "Unsupported encrypted pairing record"
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data.copyOfRange(2, 14)))
        val json =
            JSONObject(cipher.doFinal(data.copyOfRange(14, data.size)).toString(Charsets.UTF_8))
        val endpoint = validateEndpoint(json.getString("endpoint"))
        val pin = validatePin(json.getString("pin"))
        val clientId = json.getString("client_id")
        return Connection(
            endpoint,
            pin,
            json.getString("token"),
            clientId,
            strings(json.getJSONArray("book_ids")),
            if (json.isNull("book_id")) null else json.getString("book_id"),
            json.optString("pairing_id").ifEmpty {
                UUID.nameUUIDFromBytes("$endpoint\n$pin\n$clientId".toByteArray()).toString()
            },
        )
    }

    private fun <T> credentialIo(block: () -> T): T =
        synchronized(credentialLock) {
            RandomAccessFile(File(root, "credentials.lock"), "rw").use { file ->
                file.channel.use { channel -> channel.lock().use { block() } }
            }
        }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(KEY_ALIAS, null) as? SecretKey)?.let {
            return it
        }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply {
                init(
                    KeyGenParameterSpec.Builder(
                            KEY_ALIAS,
                            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                        )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setRandomizedEncryptionRequired(true)
                        .build()
                )
            }
            .generateKey()
    }

    private fun artifactPath(c: Connection, reference: JSONObject) =
        "/v2/artifacts/${reference.getString("sha256")}?book_id=${component(c.selectedBookId!!)}"

    private fun openPinned(
        endpoint: String,
        pin: String,
        token: String?,
        method: String,
        path: String,
        headers: Map<String, String> = emptyMap(),
        readTimeoutMs: Int = 30_000,
    ): HttpsURLConnection {
        require((path.startsWith("/v2/") || path == "/healthz") && !path.startsWith("//")) {
            "Unexpected Companion v2 path: $path"
        }
        val connection = URI(endpoint + path).toURL().openConnection() as HttpsURLConnection
        connection.sslSocketFactory = pinnedSocketFactory(pin)
        connection.hostnameVerifier = HttpsURLConnection.getDefaultHostnameVerifier()
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 10_000
        connection.readTimeout = readTimeoutMs
        connection.requestMethod = method
        token?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
        headers.forEach { (key, value) -> connection.setRequestProperty(key, value) }
        return connection
    }

    private fun readResponseBytes(connection: HttpsURLConnection): ByteArray {
        val status = connection.responseCode
        val stream = if (status in 200..299) connection.inputStream else connection.errorStream
        val bytes =
            stream?.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(16384)
                while (true) {
                    val size = input.read(buffer)
                    if (size < 0) break
                    require(output.size().toLong() + size <= MAX_BYTES) {
                        "Companion response exceeds limit"
                    }
                    output.write(buffer, 0, size)
                }
                output.toByteArray()
            } ?: ByteArray(0)
        if (status !in 200..299) throw httpErrorFromBytes(status, bytes)
        return bytes
    }

    private fun httpErrorFromBytes(status: Int, bytes: ByteArray): HttpException {
        val error =
            runCatching { JSONObject(bytes.toString(Charsets.UTF_8)) }
                .getOrElse {
                    JSONObject().put("error", JSONObject().put("message", "Companion HTTP $status"))
                }
        return HttpException(status, error)
    }

    private fun jsonRequest(
        endpoint: String,
        pin: String,
        token: String?,
        method: String,
        path: String,
        body: JSONObject? = null,
        readTimeoutMs: Int = 30_000,
    ): JSONObject =
        JSONObject(
            request(
                    endpoint,
                    pin,
                    token,
                    method,
                    path,
                    body?.let { canonical(it).toByteArray(Charsets.UTF_8) },
                    mapOf("Content-Type" to "application/json"),
                    readTimeoutMs = readTimeoutMs,
                )
                .toString(Charsets.UTF_8)
        )

    private fun request(
        endpoint: String,
        pin: String,
        token: String?,
        method: String,
        path: String,
        body: ByteArray? = null,
        headers: Map<String, String> = emptyMap(),
        readTimeoutMs: Int = 30_000,
    ): ByteArray {
        val connection = openPinned(endpoint, pin, token, method, path, headers, readTimeoutMs)
        try {
            if (body != null) {
                require(body.size <= MAX_BYTES)
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(body.size)
                connection.outputStream.use { it.write(body) }
            }
            return readResponseBytes(connection)
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        private const val MAX_BYTES = 64 * 1024 * 1024
        private const val KNOWN_PAIRINGS = 16
        internal const val FAILURE_TTL_MS = 60_000L
        private const val KEY_ALIAS = "whisperbook.modular.companion.credentials.v2"
        private const val DATABASE_VERSION = 1
        private val credentialLock = Any()
        private val databaseLock = Any()
        private val databaseHelpers = mutableMapOf<String, ExecutionDatabaseHelper>()
        private val rng = SecureRandom()

        private fun component(value: String) = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

        fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
                "%02x".format(it)
            }

        /** Derives a 256-bit AES vault key locally via PBKDF2-HMAC-SHA256 (never leaves the phone). */
        internal fun deriveSyncKey(vaultId: String, passphrase: String): SecretKey {
            require(vaultId.isNotBlank() && passphrase.length >= 8) {
                "Vault ID and a passphrase of at least 8 characters are required."
            }
            val salt = sha256("whisperbook.sync.v2:$vaultId".toByteArray(Charsets.UTF_8)).toByteArray(Charsets.UTF_8)
            val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            val spec = PBEKeySpec(passphrase.toCharArray(), salt, 100_000, 256)
            return SecretKeySpec(factory.generateSecret(spec).encoded, "AES")
        }

        internal fun encryptSyncPayload(
            vaultId: String,
            passphrase: String,
            payload: JSONObject,
        ): Pair<String, String> {
            val nonce = ByteArray(12).also { rng.nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, deriveSyncKey(vaultId, passphrase), GCMParameterSpec(128, nonce))
            cipher.updateAAD(vaultId.toByteArray(Charsets.UTF_8))
            val ct = cipher.doFinal(canonical(payload).toByteArray(Charsets.UTF_8))
            return java.util.Base64.getEncoder().encodeToString(ct) to
                java.util.Base64.getEncoder().encodeToString(nonce)
        }

        internal fun decryptSyncPayload(
            vaultId: String,
            passphrase: String,
            ciphertextB64: String,
            nonceB64: String,
        ): JSONObject {
            val ct = java.util.Base64.getDecoder().decode(ciphertextB64)
            val nonce = java.util.Base64.getDecoder().decode(nonceB64)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, deriveSyncKey(vaultId, passphrase), GCMParameterSpec(128, nonce))
            cipher.updateAAD(vaultId.toByteArray(Charsets.UTF_8))
            val plain = cipher.doFinal(ct)
            return JSONObject(plain.toString(Charsets.UTF_8))
        }

        fun validateEndpoint(value: String): String {
            val uri = URI(value.trim())
            require(
                uri.scheme == "https" &&
                    !uri.host.isNullOrBlank() &&
                    uri.rawUserInfo == null &&
                    uri.rawQuery == null &&
                    uri.rawFragment == null &&
                    (uri.rawPath.isNullOrEmpty() || uri.rawPath == "/") &&
                    (uri.port == -1 || uri.port in 1..65535)
            ) {
                "Companion endpoint must be an HTTPS origin without credentials, path, query or fragment"
            }
            return uri.toASCIIString().removeSuffix("/")
        }

        fun validatePin(value: String): String =
            value.trim().lowercase().also {
                require(it.matches(Regex("[0-9a-f]{64}"))) {
                    "Enter the exact 64-digit SPKI or certificate SHA-256 fingerprint"
                }
            }

        fun verifyBytes(reference: JSONObject, bytes: ByteArray) {
            validateReference(reference)
            require(
                bytes.size.toLong() == reference.getLong("byte_length") &&
                    sha256(bytes) == reference.getString("sha256")
            ) {
                "Companion artifact digest/length mismatch"
            }
        }

        internal fun materializeWith(
            request: JSONObject,
            result: JSONObject,
            holds: (adapter: String, shas: List<String>) -> Boolean,
            fetch: (JSONObject) -> ByteArray,
            writer: (JSONObject, ByteArray) -> Unit,
        ) {
            val available = declaredInputs(request, result, holds)
            val held = residentShas(request, holds)
            var count = 0
            fun visit(reference: JSONObject, depth: Int) {
                if (
                    depth > 0 &&
                        Offload.nestedReference(
                            reference.optString("sha256"),
                            reference.optLong("byte_length", -1),
                            held,
                        ) == Offload.Nested.HELD
                ) {
                    available.add(referenceKey(reference, held))
                    return
                }
                val key = referenceKey(reference)
                if (key in available) return
                require(depth <= 64 && count++ < 10000) { "Remote artifact graph exceeds limits" }
                val bytes = fetch(reference)
                verifyBytes(reference, bytes)
                available.add(key)
                if (
                    reference.getString("media_type") == "application/json" ||
                        reference.getString("media_type").endsWith("+json")
                ) {
                    val artifact = JSONObject(bytes.toString(Charsets.UTF_8))
                    require(
                        artifact.getString("schema_id") == reference.getString("schema_id") &&
                            artifact.getInt("schema_version") == reference.getInt("schema_version")
                    )
                    walkReferences(artifact) { visit(it, depth + 1) }
                }
                writer(reference, bytes)
            }
            val outputs = result.getJSONArray("output_refs")
            for (i in 0 until outputs.length()) visit(outputs.getJSONObject(i), 0)
        }

        fun validateReference(reference: JSONObject, resident: Boolean = false) {
            require(
                reference.keys().asSequence().toSet() ==
                    setOf("schema_id", "schema_version", "sha256", "media_type", "byte_length")
            )
            require(
                reference.getString("schema_id").matches(Regex("whisperbook\\.[a-z][a-z0-9_]*")) &&
                    Offload.schemaVersionOk(reference.opt("schema_version")) &&
                    reference.getString("sha256").matches(Regex("[0-9a-f]{64}")) &&
                    reference.getString("media_type").isNotBlank() &&
                    Offload.referenceSizeOk(reference.getLong("byte_length"), resident)
            ) {
                "Invalid portable artifact reference"
            }
            canonical(reference)
        }

        private fun residentShas(
            request: JSONObject,
            holds: (adapter: String, shas: List<String>) -> Boolean,
        ): Set<String> {
            val profile = request.getJSONObject("execution_profile")
            val assets = profile.getJSONArray("model_assets")
            return (0 until assets.length())
                .map { assets.getJSONObject(it).getString("sha256") }
                .filter { holds(profile.getString("adapter_id"), listOf(it)) }
                .toSet()
        }

        internal fun declaredInputs(
            request: JSONObject,
            result: JSONObject,
            holds: (adapter: String, shas: List<String>) -> Boolean,
        ): MutableSet<String> {
            val resident = residentShas(request, holds)
            val inputs = request.getJSONArray("input_artifacts")
            val available =
                (0 until inputs.length())
                    .map { referenceKey(inputs.getJSONObject(it), resident) }
                    .toMutableSet()
            val dependencies = result.getJSONArray("input_dependencies")
            for (i in 0 until dependencies.length()) require(
                referenceKey(dependencies.getJSONObject(i), resident) in available
            ) {
                "Result claims undeclared input"
            }
            return available
        }

        private fun referenceKey(
            reference: JSONObject,
            residentShas: Set<String> = emptySet(),
        ): String {
            validateReference(reference, reference.optString("sha256") in residentShas)
            return canonical(reference)
        }

        private fun strings(array: JSONArray) = (0 until array.length()).map { array.getString(it) }

        /** Strips advisory `runtime_hints` before comparing logical semantic execution profiles. */
        internal fun semanticProfileOnly(profile: JSONObject): JSONObject =
            JSONObject(profile.toString()).apply { remove("runtime_hints") }

        /** Validates a Contracts v2.0 offload request (`operation_version == 2`, `semantic_settings`). */
        fun validateOffloadRequest(
            request: JSONObject,
            holds: (adapter: String, shas: List<String>) -> Boolean = { _, _ -> false },
        ) {
            require(
                request.keys().asSequence().toSet() ==
                    setOf(
                        "operation_id",
                        "operation_version",
                        "payload",
                        "input_artifacts",
                        "required_features",
                        "execution_profile",
                    )
            )
            require(request.getInt("operation_version") == 2) {
                "Companion v2 requires operation_version == 2"
            }
            request.getJSONArray("required_features").let { features ->
                for (i in 0 until features.length()) require(features.getString(i).isNotBlank())
            }
            val profile = request.getJSONObject("execution_profile")
            val keys = profile.keys().asSequence().toSet()
            val requiredKeys =
                setOf("profile_id", "adapter_id", "adapter_version", "model_assets", "semantic_settings")
            require(keys == requiredKeys || keys == (requiredKeys + "runtime_hints")) {
                "Offload needs an exact v2 execution profile with semantic_settings"
            }
            Offload.checkProfile(
                request.getString("operation_id"),
                profile.getString("profile_id"),
                profile.getString("adapter_id"),
                (0 until profile.getJSONArray("model_assets").length()).map {
                    profile.getJSONArray("model_assets").getJSONObject(it).getString("sha256")
                },
                holds,
            )
            val resident = residentShas(request, holds)
            val inputs = request.getJSONArray("input_artifacts")
            val grants =
                (0 until inputs.length())
                    .map { referenceKey(inputs.getJSONObject(it), resident) }
                    .toSet()
            require(grants.size == inputs.length())
            walkReferences(request.getJSONObject("payload")) {
                require(referenceKey(it, resident) in grants) { "Undeclared payload artifact" }
            }
            canonical(request)
        }

        private fun walkReferences(value: Any?, visit: (JSONObject) -> Unit) {
            when (value) {
                is JSONObject ->
                    if (value.has("sha256") && value.has("byte_length")) visit(value)
                    else value.keys().forEach { walkReferences(value.get(it), visit) }
                is JSONArray ->
                    for (i in 0 until value.length()) walkReferences(value.get(i), visit)
            }
        }

        /**
         * RFC 8785 (JCS) canonicalizer supporting safe integers AND finite floating-point numbers
         * (e.g. `speed: 1.0`, `target_lufs: -16.0`), matching `serde_jcs` on the Rust processors.
         */
        fun canonical(value: Any?): String =
            when (value) {
                null,
                JSONObject.NULL -> "null"
                is JSONObject ->
                    value.keys().asSequence().toList().sorted().joinToString(",", "{", "}") {
                        quote(it) + ":" + canonical(value.get(it))
                    }
                is JSONArray ->
                    (0 until value.length()).joinToString(",", "[", "]") {
                        canonical(value.get(it))
                    }
                is String -> quote(value)
                is Boolean -> value.toString()
                is Byte,
                is Short,
                is Int,
                is Long ->
                    value.toString().also {
                        require(it.toLong() in -9007199254740991L..9007199254740991L) {
                            "Unsafe JSON integer"
                        }
                    }
                is Double -> canonicalNumber(value)
                is Float -> canonicalNumber(value.toDouble())
                else -> error("Unsupported JSON value type: ${value::class.java.simpleName}")
            }

        private fun canonicalNumber(d: Double): String {
            require(d.isFinite()) { "Non-finite JSON number is not permitted in JCS" }
            if (d == 0.0) return "0"
            if (d % 1.0 == 0.0 && d >= -9007199254740991.0 && d <= 9007199254740991.0) {
                return d.toLong().toString()
            }
            return BigDecimal(d.toString()).stripTrailingZeros().toString()
        }

        private fun quote(value: String): String = buildString {
            append('"')
            var index = 0
            while (index < value.length) {
                val char = value[index]
                when (char) {
                    '"' -> append("\\\"")
                    '\\' -> append("\\\\")
                    '\b' -> append("\\b")
                    '\t' -> append("\\t")
                    '\n' -> append("\\n")
                    '\u000c' -> append("\\f")
                    '\r' -> append("\\r")
                    else ->
                        when {
                            char.code < 32 -> append("\\u%04x".format(char.code))
                            Character.isHighSurrogate(char) -> {
                                require(
                                    index + 1 < value.length &&
                                        Character.isLowSurrogate(value[index + 1])
                                ) {
                                    "Unpaired JSON surrogate"
                                }
                                append(char)
                                append(value[++index])
                            }
                            Character.isLowSurrogate(char) -> error("Unpaired JSON surrogate")
                            else -> append(char)
                        }
                }
                index++
            }
            append('"')
        }

        /**
         * Verifies the TLS leaf certificate against [pin] using EITHER SubjectPublicKeyInfo (SPKI)
         * SHA-256 (Companion v2 default, survives cert renewal with same key) OR leaf DER SHA-256.
         */
        private fun pinnedSocketFactory(pin: String) =
            SSLContext.getInstance("TLS")
                .apply {
                    val trust =
                        object : X509TrustManager {
                            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

                            override fun checkClientTrusted(
                                chain: Array<X509Certificate>?,
                                authType: String?,
                            ) {
                                throw CertificateException(
                                    "Client certificate trust is not configured"
                                )
                            }

                            override fun checkServerTrusted(
                                chain: Array<X509Certificate>?,
                                authType: String?,
                            ) {
                                val leaf =
                                    chain?.firstOrNull()
                                        ?: throw CertificateException("No server certificate")
                                leaf.checkValidity()
                                val spkiSha = sha256(leaf.publicKey.encoded)
                                val derSha = sha256(leaf.encoded)
                                if (
                                    !spkiSha.equals(pin, ignoreCase = true) &&
                                        !derSha.equals(pin, ignoreCase = true)
                                ) {
                                    throw CertificateException(
                                        "Server certificate SPKI/DER fingerprint did not match the pinned host"
                                    )
                                }
                            }
                        }
                    init(null, arrayOf<TrustManager>(trust), null)
                }
                .socketFactory
    }
}
