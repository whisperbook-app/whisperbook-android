package com.whisperbook.modular

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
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
import javax.crypto.spec.GCMParameterSpec
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import org.json.JSONArray
import org.json.JSONObject

/**
 * App-owned HTTPS adapter. Call network methods on an IO worker, never the UI thread. Local book
 * adoption remains a separate revision-checked conductor operation.
 */
class CompanionClient(context: Context) {
    private val appContext = context.applicationContext ?: context
    private val root = File(context.noBackupFilesDir, "companion").apply { mkdirs() }
    private val credentials = AtomicFile(File(root, "connection.enc"))
    private val databaseFile = File(root, "remote-executions.sqlite")
    /**
     * Earlier pairings, so that pairing a server again restores its pairing id
     * ([Offload.pairingIdFor]): the device name, the certificate fingerprint and the pairing id of
     * each; no address, no token.
     */
    private val knownPairings = AtomicFile(File(root, "pairings-known.json"))

    data class ConnectionSummary(
        val endpoint: String,
        val certificateSha256: String,
        val clientId: String,
        val bookIds: List<String>,
        val selectedBookId: String?,
        val pairingId: String = "",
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
        /** Names this pairing in a book's route; made at pair, kept across selectBook. */
        val pairingId: String,
    ) {
        fun summary() =
            ConnectionSummary(endpoint, pin, clientId, bookIds, selectedBookId, pairingId)

        /** Which server (and client) a book's uploads went to; no token, no book. */
        fun journalScope(): String =
            sha256("$endpoint\n$pin\n$clientId".toByteArray(Charsets.UTF_8))

        /** The same server with [bookId] as the book work runs in. */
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

    /**
     * The UI must show destination + DER fingerprint before this explicit pairing action. Exact
     * certificate pin trust permits self-signed certs; normal hostname/SAN checks remain on. If
     * more than one book is granted, call selectBook explicitly after pairing.
     */
    fun pair(
        endpoint: String,
        certificateDerSha256: String,
        oneTimeToken: String,
        clientId: String,
        bookId: String? = null,
    ): ConnectionSummary {
        val normalized = validateEndpoint(endpoint)
        val pin = validatePin(certificateDerSha256)
        require(oneTimeToken.length >= 16 && clientId.isNotBlank()) {
            "A pairing token and client ID are required"
        }
        val response =
            jsonRequest(
                normalized,
                pin,
                null,
                "POST",
                "/v1/pair",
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
        // Persist even if the requested book was absent: the one-time token has been consumed.
        val connection = savePaired(normalized, pin, token, clientId, books, selected)
        if (bookId != null && bookId !in books)
            error("This pairing does not grant the selected book; choose an authorized book")
        return connection.summary()
    }

    /**
     * Saves a pairing the server granted. Pairing again as the same client with the same server
     * (the same certificate, at any address; Companion's `invite` rotation: the same client, its
     * books kept, the old token dead) keeps that pairing's id, the current one's or an earlier
     * one's, so books' routes and the deletions owed to that server carry over; another client, or
     * another server under the same device name, gets a new one ([Offload.samePairing]).
     */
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
        // Remembered first: a pairing replaced below stays known even if the process ends between
        // the two writes. A list that cannot be written costs only a later restore, never this one.
        runCatching { rememberPairings(listOfNotNull(currentEntry) + (next to pairingId)) }
        return Connection(endpoint, pin, token, clientId, books, selected, pairingId)
            .also(::saveConnection)
    }

    /**
     * The earlier pairings this phone remembers, oldest first; none when the file is unreadable.
     */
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

    /**
     * Adds [pairings] as the latest known ones, each replacing an earlier entry for the same
     * pairing (among [pairings] too: the last one wins, so pairing again as the same client is one
     * entry).
     */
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

    /**
     * Removes local credentials. Remote executions keep running and can be resumed after re-pairing
     * as the same server-side client; this is not an implicit remote cancellation/revocation.
     */
    fun disconnect() = credentialIo {
        loaded = null
        credentials.delete()
    }

    fun capabilities(): JSONObject {
        val c = requireConnection(false)
        return jsonRequest(c.endpoint, c.pin, c.token, "GET", "/v1/capabilities")
    }

    /**
     * What the server said it can do, or the failure of asking it: both are kept until a refresh.
     */
    private class CapabilityCache(
        val key: String,
        val document: JSONObject?,
        val failure: IOException?,
        val at: Long,
    )

    /** What time it is, for how long a failure is kept; tests move it. */
    @Volatile internal var clock: () -> Long = System::currentTimeMillis

    /** How many times the server was actually asked for its capabilities. */
    @Volatile internal var capabilityAttempts = 0

    @Volatile private var capabilityCache: CapabilityCache? = null

    /** Forgets what the server said it can do, so the next question asks it again. */
    fun refreshCapabilities() {
        capabilityCache = null
    }

    /**
     * Capabilities of the paired server, asked once per connection. A failed ask is kept as a
     * failure until [refreshCapabilities] or [FAILURE_TTL_MS], so a server that is down is not
     * asked again for every passage, and one that came back is found within a minute.
     */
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
                jsonRequest(c.endpoint, c.pin, c.token, "GET", "/v1/capabilities")
            } catch (e: IOException) {
                // A stop is not an answer of the server's.
                if (!isInterruption(e)) capabilityCache = CapabilityCache(key, null, e, clock())
                throw e
            }
        capabilityCache = CapabilityCache(key, document, null, clock())
        return document
    }

    /** Model files each adapter keeps on the server: adapter_id to sha256 set. */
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

    /** Whether the server holds every model file [profile] names. */
    fun holds(profile: JSONObject): Boolean {
        val shas = assetShas(profile)
        if (shas.isEmpty()) return true
        return Offload.holds(residentModelAssets()[profile.getString("adapter_id")], shas)
    }

    /**
     * Whether the paired server releases collected jobs and keeps no book state (Companion 0.3.0).
     */
    fun releasesJobs(): Boolean =
        Offload.releasesJobs(limitNames(cachedCapabilities(requireConnection(false))))

    /**
     * Whether the paired server forwards this phone's telemetry (Companion 0.5.0,
     * `telemetry_relay`).
     */
    fun relaysTelemetry(): Boolean {
        val features =
            cachedCapabilities(requireConnection(false)).optJSONArray("features") ?: return false
        return (0 until features.length()).any { features.optString(it) == "telemetry_relay" }
    }

    /**
     * Sends [records], each a contract `telemetry-record` as JSON text, to the paired server's
     * `POST /v1/telemetry`; returns how many it accepted.
     */
    fun relayTelemetry(records: List<String>): Int {
        require(records.size in 1..500)
        val c = requireConnection(false)
        val body = JSONObject().put("records", org.json.JSONArray(records.map { JSONObject(it) }))
        return jsonRequest(c.endpoint, c.pin, c.token, "POST", "/v1/telemetry", body)
            .getInt("accepted")
    }

    /** Whether the server lets this phone create its own books. */
    fun ownBooks(): Boolean = ownBooks(cachedCapabilities(requireConnection(false)))

    private fun ownBooks(capabilities: JSONObject): Boolean {
        val features = capabilities.optJSONArray("features")
        return features != null &&
            (0 until features.length()).any { features.optString(it) == "client_books" }
    }

    /** Makes [bookId] on the server (idempotent). */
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
                "/v1/books",
                JSONObject().put("book_id", bookId),
            )
        require(
            response.getString("book_id") == bookId && response.getString("state") == "active"
        ) {
            "Companion did not create the book"
        }
        createdBooks.add(c.journalScope() + "\n" + bookId)
    }

    /** Removes [bookId] from the server and forgets what was uploaded to it. */
    fun deleteBook(bookId: String, expectedPairing: String? = null) {
        // The connection is read once, under the credential lock: a re-pair after the caller looked
        // is seen here, and the book's id is then not sent to the new server.
        val c = requireConnection(false)
        if (expectedPairing != null && c.pairingId != expectedPairing) return
        try {
            jsonRequest(c.endpoint, c.pin, c.token, "DELETE", "/v1/books/${component(bookId)}")
        } catch (e: HttpException) {
            if (e.status != 404) throw e
        }
        forgetBookState(c, bookId)
    }

    /** What the phone kept of [bookId] on this server: created mark, uploads, executions. */
    private fun forgetBookState(c: Connection, bookId: String) {
        createdBooks.remove(c.journalScope() + "\n" + bookId)
        clearJournal(c, bookId)
        clearJobs(c, bookId)
    }

    internal fun forgetBookState(bookId: String) = forgetBookState(requireConnection(false), bookId)

    /**
     * The saved executions and controls of [bookId]: the server deleted them with the book, and a
     * stage asked again would resume an execution (and an observation cursor) that no longer
     * exists.
     */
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

    fun upload(reference: JSONObject, bytes: ByteArray) =
        uploadFor(requireConnection(), reference, bytes)

    private fun uploadFor(c: Connection, reference: JSONObject, bytes: ByteArray) {
        verifyBytes(reference, bytes)
        val headers =
            mapOf(
                "x-artifact-schema-id" to reference.getString("schema_id"),
                "x-artifact-schema-version" to reference.getInt("schema_version").toString(),
                "x-artifact-media-type" to reference.getString("media_type"),
                "x-artifact-byte-length" to reference.getLong("byte_length").toString(),
            )
        val response =
            request(c.endpoint, c.pin, c.token, "PUT", artifactPath(c, reference), bytes, headers)
        val returned = JSONObject(response.toString(Charsets.UTF_8)).getJSONObject("artifact")
        require(referenceKey(returned) == referenceKey(reference)) {
            "Host changed the uploaded artifact reference"
        }
    }

    fun download(reference: JSONObject): ByteArray {
        val c = requireConnection()
        validateReference(reference)
        return request(c.endpoint, c.pin, c.token, "GET", artifactPath(c, reference)).also {
            verifyBytes(reference, it)
        }
    }

    /**
     * Create-or-resume one immutable logical stage. localKey must persist for the user's intended
     * work (for example import-ID + stage + request digest), not change on every retry or activity.
     * Exact inputs are uploaded; callers must declare the entire verified transitive closure.
     * Result bytes are materialized before returning. Callbacks receive unmodified worker events.
     */
    fun execute(
        localKey: String,
        request: JSONObject,
        inputBytes: (JSONObject) -> ByteArray,
        storeBytes: (JSONObject, ByteArray) -> Unit,
        onEvent: (JSONObject) -> Unit = {},
        bookId: String? = null,
        /**
         * The pairing routing chose this server for (the story's route): on the record this call
         * uses, a pairing replaced since is refused before anything is asked or sent.
         */
        expectedPairing: String? = null,
    ): JSONObject {
        // The pairing record is read once for the whole call, and what the server holds is worked
        // out once: every check, upload and download below reuses them.
        val paired = requireConnection(bookId == null)
        if (expectedPairing != null && paired.pairingId != expectedPairing)
            throw IOException("The paired server changed")
        // With a book of its own the work runs in that book, made on the server from the local id.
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
        val submitted =
            Offload.submit(
                references.keys.toList(),
                resident,
                journalFor(c),
                upload = { sha ->
                    val reference = references.getValue(sha)
                    uploadFor(c, reference, inputBytes(reference))
                },
                prepare = { retry ->
                    if (ownBook && (retry || c.journalScope() + "\n" + bookId !in createdBooks))
                        createBookFor(c, bookId!!)
                },
                send = {
                    jsonRequest(
                        c.endpoint,
                        c.pin,
                        c.token,
                        "POST",
                        "/v1/executions",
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
            val receipt = observeFor(c, localKey, onEvent)
            val snapshot = receipt.getJSONObject("snapshot")
            when (snapshot.getString("state")) {
                "queued",
                "running" -> Thread.sleep(300)
                "completed" -> {
                    val result = snapshot.getJSONObject("result")
                    require(
                        canonical(
                            result
                                .getJSONObject("implementation_provenance")
                                .getJSONObject("execution_profile")
                        ) == canonical(immutableRequest.getJSONObject("execution_profile"))
                    ) {
                        "Remote execution changed the requested profile"
                    }
                    materialize(c, immutableRequest, result, holds, storeBytes)
                    // The outputs are stored here: the server need not keep the job or its files.
                    Offload.release(
                        serverReleases = Offload.releasesJobs(limitNames(capabilities)),
                        delete = {
                            jsonRequest(
                                c.endpoint,
                                c.pin,
                                c.token,
                                "DELETE",
                                "/v1/executions/${component(job.id)}",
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
                    // A job a server restart interrupted is reported failed and retryable: one
                    // explicit retry per attempt (a new attempt of the same execution, never a new
                    // execution), as many as the server allows; then the failure as it is.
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
                            // The same failed attempt seen again (the retry changed nothing): not
                            // asked again.
                            lastRetried = attempt
                            continue
                        }
                        // No output exists: the next try is a new execution, not this failure
                        // again.
                        Offload.AfterFailure.FORGET -> forgetJob(c, localKey)
                        Offload.AfterFailure.KEEP -> Unit
                    }
                    throw RemoteExecutionException(error, receipt)
                }
                else -> error("Unknown companion execution state")
            }
        }
    }

    /**
     * Durable cursor is a host observation cursor; portable event.sequence remains attempt-local. A
     * cursor-expired response is returned intact with the current snapshot. No sequence rewriting.
     */
    fun observe(
        localKey: String,
        onEvent: (JSONObject) -> Unit = {},
        bookId: String? = null,
    ): JSONObject = observeFor(requireConnection(bookId == null).forBook(bookId), localKey, onEvent)

    private fun observeFor(
        c: Connection,
        localKey: String,
        onEvent: (JSONObject) -> Unit,
    ): JSONObject {
        val job = existingJob(c, localKey)
        val receipt =
            jsonRequest(
                c.endpoint,
                c.pin,
                c.token,
                "GET",
                "/v1/executions/${component(job.id)}/events?cursor=${job.cursor}",
            )
        verifyReceipt(c, job, receipt)
        val next = receipt.getLong("next_cursor")
        require(next >= job.cursor) { "Companion observation cursor moved backwards" }
        saveReceipt(c, localKey, receipt, null)
        val events = receipt.getJSONObject("snapshot").getJSONArray("events")
        for (i in 0 until events.length()) onEvent(JSONObject(events.getJSONObject(i).toString()))
        // At least once delivery after a crash: cursor advances only after callbacks return.
        saveReceipt(c, localKey, receipt, next)
        return receipt
    }

    /**
     * Stable commandKey binds a single explicit cancel/retry intent. A CAS conflict requires
     * observing again and a new commandKey; transport retries reuse the stored command unchanged.
     */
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
                        "/v1/executions/${component(job.id)}",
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
                "/v1/executions/${component(job.id)}/control",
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

    /** Private receipt for UI status/recovery, never a conductor adoption receipt. */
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

    private fun materialize(
        c: Connection,
        request: JSONObject,
        result: JSONObject,
        holds: (adapter: String, shas: List<String>) -> Boolean,
        writer: (JSONObject, ByteArray) -> Unit,
    ) =
        materializeWith(
            request,
            result,
            holds = holds,
            fetch = { request(c.endpoint, c.pin, c.token, "GET", artifactPath(c, it)) },
            writer = writer,
        )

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

    /**
     * A failed or cancelled execution that is not retried leaves no output: its saved row and
     * controls go, so the same stage asked again submits a new execution.
     */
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

    /** The server restarted this job's history: observation starts again from its beginning. */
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

    /** How many times the pairing record was read and decrypted; tests count them. */
    @Volatile internal var connectionLoads = 0

    /** The record last read, and the state of its file then (another process may write it). */
    private class Loaded(val stamp: List<Long>, val connection: Connection)

    @Volatile private var loaded: Loaded? = null

    /** The file's inode, modification time and length: a save writes a new file. */
    private fun fileStamp(file: File): List<Long> =
        listOf(
            runCatching { android.system.Os.stat(file.path).st_ino }.getOrDefault(-1L),
            file.lastModified(),
            file.length(),
        )

    /**
     * The saved pairing, decrypted once and reused while its file is unchanged: routing asks for it
     * several times per passage, and each decryption is a keystore call.
     */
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

    /** Reads and decrypts the saved pairing; call under [credentialIo]. */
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
            // A pairing saved before ids existed gets a stable one derived from what names it.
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
        "/v1/artifacts/${reference.getString("sha256")}?book_id=${component(c.selectedBookId!!)}"

    private fun jsonRequest(
        endpoint: String,
        pin: String,
        token: String?,
        method: String,
        path: String,
        body: JSONObject? = null,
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
    ): ByteArray {
        require(path.startsWith("/v1/") && !path.startsWith("//"))
        val connection = URI(endpoint + path).toURL().openConnection() as HttpsURLConnection
        connection.sslSocketFactory = pinnedSocketFactory(pin)
        // Keep platform hostname/SAN verification. A pin does not authorize a different hostname.
        connection.hostnameVerifier = HttpsURLConnection.getDefaultHostnameVerifier()
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 10000
        connection.readTimeout = 30000
        connection.requestMethod = method
        token?.let { connection.setRequestProperty("Authorization", "Bearer $it") }
        headers.forEach { (key, value) -> connection.setRequestProperty(key, value) }
        try {
            if (body != null) {
                require(body.size <= MAX_BYTES)
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(body.size)
                connection.outputStream.use { it.write(body) }
            }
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
            if (status !in 200..299) {
                val error =
                    runCatching { JSONObject(bytes.toString(Charsets.UTF_8)) }
                        .getOrElse {
                            JSONObject()
                                .put("error", JSONObject().put("message", "Companion HTTP $status"))
                        }
                throw HttpException(status, error)
            }
            return bytes
        } finally {
            connection.disconnect()
        }
    }

    companion object {
        private const val MAX_BYTES = 64 * 1024 * 1024

        /** How many earlier pairings are remembered. */
        private const val KNOWN_PAIRINGS = 16

        /** How long a failed ask for capabilities is kept before the server is asked again. */
        internal const val FAILURE_TTL_MS = 60_000L
        private const val KEY_ALIAS = "whisperbook.modular.companion.credentials.v1"
        private const val DATABASE_VERSION = 1
        private val credentialLock = Any()
        private val databaseLock = Any()
        private val databaseHelpers = mutableMapOf<String, ExecutionDatabaseHelper>()

        private fun component(value: String) = URLEncoder.encode(value, "UTF-8").replace("+", "%20")

        fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") {
                "%02x".format(it)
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
                    "Enter the exact 64-digit DER certificate SHA-256 fingerprint"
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

        /**
         * Brings a result's output artifacts into the store: each is fetched with [fetch],
         * verified, and its nested references walked. A reference nested in an output that is a
         * model file of the request's profile held by the server ([holds]) is checked and left
         * there: never capped, never fetched. Every other nested reference keeps the cap.
         */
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

        /** The model files of the request's profile that the server holds, so never capped. */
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

        /**
         * The references a result may rest on: the request's inputs, checked with the same resident
         * rule as the request; every dependency the result claims must be one of them.
         */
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

        /**
         * [holds] says whether the server keeps every model file (second argument) for an adapter;
         * the default holds none, so a pinned profile with model files needs a live server.
         */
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
            // The server decides what required features it can serve and fails closed.
            require(request.getInt("operation_version") == 1)
            request.getJSONArray("required_features").let { features ->
                for (i in 0 until features.length()) require(features.getString(i).isNotBlank())
            }
            val profile = request.getJSONObject("execution_profile")
            require(
                profile.keys().asSequence().toSet() ==
                    setOf("profile_id", "adapter_id", "adapter_version", "model_assets", "settings")
            ) {
                "Offload needs an exact execution profile"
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
            // Model files the server holds are never uploaded, so the upload cap does not apply.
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
            canonical(
                request
            ) // Fail unsafe/ambiguous numeric input before durable identity is computed.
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
         * RFC 8785 subset sufficient for exact v1 document/cast requests: no floating settings.
         * Reject unsupported numbers rather than silently compute a different request identity.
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
                else -> error("This offload profile accepts safe integer JSON numbers only")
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
                                        ?: throw CertificateException("Missing server certificate")
                                leaf.checkValidity()
                                if (
                                    !MessageDigest.isEqual(
                                        sha256(leaf.encoded).toByteArray(Charsets.US_ASCII),
                                        pin.toByteArray(Charsets.US_ASCII),
                                    )
                                )
                                    throw CertificateException(
                                        "Companion certificate fingerprint mismatch"
                                    )
                                leaf.extendedKeyUsage?.let {
                                    if ("1.3.6.1.5.5.7.3.1" !in it && "2.5.29.37.0" !in it)
                                        throw CertificateException(
                                            "Certificate is not valid for TLS servers"
                                        )
                                }
                            }
                        }
                    init(null, arrayOf<TrustManager>(trust), SecureRandom())
                }
                .socketFactory
    }
}
