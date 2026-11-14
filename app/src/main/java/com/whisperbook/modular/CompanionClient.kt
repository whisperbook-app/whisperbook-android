package com.whisperbook.modular

import android.content.Context
import android.database.sqlite.SQLiteDatabase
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
    private val root = File(context.noBackupFilesDir, "companion").apply { mkdirs() }
    private val credentials = AtomicFile(File(root, "connection.enc"))
    private val databaseFile = File(root, "remote-executions.sqlite")

    data class ConnectionSummary(
        val endpoint: String,
        val certificateSha256: String,
        val clientId: String,
        val bookIds: List<String>,
        val selectedBookId: String?,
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
    ) {
        fun summary() = ConnectionSummary(endpoint, pin, clientId, bookIds, selectedBookId)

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
        val connection = Connection(normalized, pin, token, clientId, books, selected)
        saveConnection(connection)
        if (bookId != null && bookId !in books)
            error("This pairing does not grant the selected book; choose an authorized book")
        return connection.summary()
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
    fun disconnect() = credentialIo { credentials.delete() }

    fun capabilities(): JSONObject {
        val c = requireConnection(false)
        return jsonRequest(c.endpoint, c.pin, c.token, "GET", "/v1/capabilities")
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
        expectedTarget: OffloadTarget? = null,
    ): JSONObject {
        val c = requireConnection()
        expectedTarget?.let { expected ->
            require(
                c.endpoint == expected.endpoint &&
                    c.pin == expected.certificateSha256 &&
                    c.clientId == expected.clientId &&
                    c.selectedBookId == expected.remoteBookId
            ) {
                "The companion destination changed. Select it again before sending this book."
            }
        }
        validateOffloadRequest(request)
        val immutableRequest = JSONObject(canonical(request))
        val job = job(c, localKey, immutableRequest)
        val inputs = immutableRequest.getJSONArray("input_artifacts")
        for (i in 0 until inputs.length()) {
            val reference = inputs.getJSONObject(i)
            uploadFor(c, reference, inputBytes(reference))
        }
        val submitted =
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
        verifyReceipt(c, job, submitted)
        saveReceipt(c, localKey, submitted, null)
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
                    materialize(c, immutableRequest, result, storeBytes)
                    return result
                }
                "failed",
                "cancelled" ->
                    throw RemoteExecutionException(snapshot.getJSONObject("error"), receipt)
                else -> error("Unknown companion execution state")
            }
        }
    }

    /**
     * Durable cursor is a host observation cursor; portable event.sequence remains attempt-local. A
     * cursor-expired response is returned intact with the current snapshot. No sequence rewriting.
     */
    fun observe(localKey: String, onEvent: (JSONObject) -> Unit = {}): JSONObject =
        observeFor(requireConnection(), localKey, onEvent)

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
    fun control(localKey: String, commandKey: String, action: String): JSONObject {
        require(action == "cancel" || action == "retry") {
            "Only cancel/retry controls are supported"
        }
        require(commandKey.isNotBlank())
        val c = requireConnection()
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
    fun savedReceipt(localKey: String): JSONObject? {
        val c = requireConnection()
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
        writer: (JSONObject, ByteArray) -> Unit,
    ) {
        val inputs = request.getJSONArray("input_artifacts")
        val available =
            (0 until inputs.length()).map { referenceKey(inputs.getJSONObject(it)) }.toMutableSet()
        val dependencies = result.getJSONArray("input_dependencies")
        for (i in 0 until dependencies.length()) require(
            referenceKey(dependencies.getJSONObject(i)) in available
        ) {
            "Result claims undeclared input"
        }
        var count = 0
        fun visit(reference: JSONObject, depth: Int) {
            val key = referenceKey(reference)
            if (key in available) return
            require(depth <= 64 && count++ < 10000) { "Remote artifact graph exceeds limits" }
            val bytes = request(c.endpoint, c.pin, c.token, "GET", artifactPath(c, reference))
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

    private fun <T> database(block: (SQLiteDatabase) -> T): T =
        synchronized(databaseLock) {
            SQLiteDatabase.openOrCreateDatabase(databaseFile, null).use { db ->
                db.execSQL("PRAGMA synchronous=FULL")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS jobs(scope TEXT,local_key TEXT,execution_id TEXT NOT NULL,request_digest TEXT NOT NULL,request_json TEXT NOT NULL,cursor INTEGER NOT NULL,receipt_json TEXT,PRIMARY KEY(scope,local_key))"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS controls(scope TEXT,local_key TEXT,command_key TEXT,request_json TEXT NOT NULL,response_json TEXT,PRIMARY KEY(scope,local_key,command_key))"
                )
                block(db)
            }
        }

    private fun requireConnection(requireBook: Boolean = true): Connection {
        val c = loadConnection() ?: error("Pair a companion explicitly before offloading")
        require(!requireBook || c.selectedBookId in c.bookIds) {
            "Choose one of the paired book grants"
        }
        return c
    }

    private fun saveConnection(c: Connection) = credentialIo {
        val document =
            JSONObject()
                .put("endpoint", c.endpoint)
                .put("pin", c.pin)
                .put("token", c.token)
                .put("client_id", c.clientId)
                .put("book_ids", JSONArray(c.bookIds))
                .put("book_id", c.selectedBookId ?: JSONObject.NULL)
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

    private fun loadConnection(): Connection? = credentialIo {
        if (!credentials.baseFile.exists()) return@credentialIo null
        val data = credentials.openRead().use { it.readBytes() }
        require(data.size >= 30 && data[0].toInt() == 1 && data[1].toInt() == 12) {
            "Unsupported encrypted pairing record"
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data.copyOfRange(2, 14)))
        val json =
            JSONObject(cipher.doFinal(data.copyOfRange(14, data.size)).toString(Charsets.UTF_8))
        Connection(
            validateEndpoint(json.getString("endpoint")),
            validatePin(json.getString("pin")),
            json.getString("token"),
            json.getString("client_id"),
            strings(json.getJSONArray("book_ids")),
            if (json.isNull("book_id")) null else json.getString("book_id"),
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
        private const val KEY_ALIAS = "whisperbook.modular.companion.credentials.v1"
        private val credentialLock = Any()
        private val databaseLock = Any()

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

        fun validateReference(reference: JSONObject) {
            require(
                reference.keys().asSequence().toSet() ==
                    setOf("schema_id", "schema_version", "sha256", "media_type", "byte_length")
            )
            require(
                reference.getString("schema_id").matches(Regex("whisperbook\\.[a-z][a-z0-9_]*")) &&
                    reference.getInt("schema_version") == 1 &&
                    reference.getString("sha256").matches(Regex("[0-9a-f]{64}")) &&
                    reference.getString("media_type").isNotBlank() &&
                    reference.getLong("byte_length") in 0..MAX_BYTES.toLong()
            ) {
                "Invalid portable artifact reference"
            }
            canonical(reference)
        }

        private fun referenceKey(reference: JSONObject): String {
            validateReference(reference)
            return canonical(reference)
        }

        private fun strings(array: JSONArray) = (0 until array.length()).map { array.getString(it) }

        fun validateOffloadRequest(request: JSONObject) {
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
            val operation = request.getString("operation_id")
            val adapter =
                when (operation) {
                    "document.capture",
                    "document.extract",
                    "document.prepare",
                    "document.reconcile" -> "whisperbook-document"
                    "cast.segment",
                    "cast.mentions",
                    "cast.reconcile",
                    "cast.attribute",
                    "cast.describe" -> "whisperbook-cast"
                    else ->
                        error(
                            "Only document/cast stages can be offloaded; Android Voice is never substituted"
                        )
                }
            require(
                request.getInt("operation_version") == 1 &&
                    request.getJSONArray("required_features").length() == 0
            )
            require(
                request.getJSONObject("execution_profile").let { profile ->
                    profile.keys().asSequence().toSet() ==
                        setOf(
                            "profile_id",
                            "adapter_id",
                            "adapter_version",
                            "model_assets",
                            "settings",
                        ) &&
                        profile.getString("profile_id") == "default" &&
                        profile.getString("adapter_id") == adapter &&
                        profile.getString("adapter_version") == "0.1.0" &&
                        profile.getJSONArray("model_assets").length() == 0 &&
                        profile.getJSONObject("settings").length() == 0
                }
            ) {
                "Offload must use the exact supported local default profile; no model/profile fallback"
            }
            val inputs = request.getJSONArray("input_artifacts")
            val grants =
                (0 until inputs.length()).map { referenceKey(inputs.getJSONObject(it)) }.toSet()
            require(grants.size == inputs.length())
            walkReferences(request.getJSONObject("payload")) {
                require(referenceKey(it) in grants) { "Undeclared payload artifact" }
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
