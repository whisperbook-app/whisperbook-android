package com.whisperbook.modular

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CompanionClientTest {
    private fun request(
        operation: String,
        payload: JSONObject,
        refs: List<JSONObject> = emptyList(),
        adapterVersion: String = "0.1.0",
    ): JSONObject {
        val module = operation.substringBefore('.')
        return JSONObject()
            .put("operation_id", operation)
            .put("operation_version", 1)
            .put("payload", payload)
            .put("input_artifacts", JSONArray(refs))
            .put("required_features", JSONArray())
            .put(
                "execution_profile",
                JSONObject()
                    .put("profile_id", "default")
                    .put("adapter_id", "whisperbook-$module")
                    .put("adapter_version", adapterVersion)
                    .put("model_assets", JSONArray())
                    .put("settings", JSONObject()),
            )
    }

    private fun rejects(block: () -> Unit) {
        try {
            block()
            fail("Expected invalid configuration/input to be rejected")
        } catch (_: IllegalArgumentException) {} catch (_: IllegalStateException) {}
    }

    @Test
    fun httpsPinAndExactProfileAreRequired() {
        assertEquals(
            "https://localhost:9443",
            CompanionClient.validateEndpoint("https://localhost:9443/"),
        )
        for (endpoint in
            listOf(
                "http://localhost:9443",
                "https://user:secret@localhost",
                "https://localhost/path",
                "https://localhost?q=secret",
                "https://localhost#fragment",
            )) rejects { CompanionClient.validateEndpoint(endpoint) }
        rejects { CompanionClient.validatePin("bad") }
        val input = request("document.capture", JSONObject().put("content_utf8", "Synthetic only"))
        CompanionClient.validateOffloadRequest(input)
        // A pinned profile is fine when the server holds its model files, never otherwise.
        val asset =
            JSONObject()
                .put("schema_id", "whisperbook.model_file")
                .put("schema_version", 1)
                .put("sha256", "a".repeat(64))
                .put("media_type", "application/octet-stream")
                .put("byte_length", 4)
        val pinned = request("cast.attribute", JSONObject(), listOf(asset))
        pinned
            .getJSONObject("execution_profile")
            .put("profile_id", "gpu-v1")
            .put("model_assets", JSONArray().put(asset))
        rejects { CompanionClient.validateOffloadRequest(pinned) }
        CompanionClient.validateOffloadRequest(pinned) { adapter, shas ->
            adapter == "whisperbook-cast" && shas == listOf("a".repeat(64))
        }
        // A model file the server holds is not capped at 64 MiB; one that is uploaded still is.
        val big = JSONObject(asset.toString()).put("byte_length", 603_161_133L)
        val bigRequest = request("cast.attribute", JSONObject(), listOf(big))
        bigRequest
            .getJSONObject("execution_profile")
            .put("profile_id", "gpu-v1")
            .put("model_assets", JSONArray().put(big))
        CompanionClient.validateOffloadRequest(bigRequest) { _, _ -> true }
        rejects {
            CompanionClient.validateOffloadRequest(
                request("cast.attribute", JSONObject(), listOf(big))
            ) { _, _ ->
                true
            }
        }
        pinned.put("required_features", JSONArray().put("cast.candidate_gender.v1"))
        CompanionClient.validateOffloadRequest(pinned) { _, _ -> true }
        CompanionClient.validateOffloadRequest(request("voice.synthesize", JSONObject()))
        rejects {
            CompanionClient.validateOffloadRequest(
                request("voice.synthesize", JSONObject()).apply {
                    getJSONObject("execution_profile").put("profile_id", "piper-fr-v1")
                }
            )
        }
        rejects { CompanionClient.validateOffloadRequest(request("render.audio", JSONObject())) }
    }

    @Test
    fun materialize_keeps_held_model_files_uncapped_and_still_caps_others() {
        val model =
            JSONObject()
                .put("schema_id", "whisperbook.model_file")
                .put("schema_version", 1)
                .put("sha256", "b".repeat(64))
                .put("media_type", "application/octet-stream")
                .put("byte_length", 603_161_133L)
        val call = request("cast.attribute", JSONObject(), listOf(model))
        call
            .getJSONObject("execution_profile")
            .put("profile_id", "gpu-v1")
            .put("model_assets", JSONArray().put(model))
        val result = JSONObject().put("input_dependencies", JSONArray().put(model))
        val held = CompanionClient.declaredInputs(call, result) { _, _ -> true }
        assertEquals(1, held.size)
        // The same oversized reference that the server does not hold is refused there.
        rejects { CompanionClient.declaredInputs(call, result) { _, _ -> false } }
        val upload = request("cast.attribute", JSONObject(), listOf(model))
        rejects { CompanionClient.declaredInputs(upload, result) { _, _ -> true } }
    }

    @Test
    fun a_version_two_reference_passes_the_clients_own_check() {
        fun ref(version: Any) =
            JSONObject()
                .put("schema_id", "whisperbook.cast_candidates")
                .put("schema_version", version)
                .put("sha256", "b".repeat(64))
                .put("media_type", "application/json")
                .put("byte_length", 10)
        CompanionClient.validateReference(ref(2))
        rejects { CompanionClient.validateReference(ref(0)) }
    }

    @Test
    fun a_nested_held_model_file_is_neither_capped_nor_fetched_but_other_large_ones_are_refused() {
        val vector =
            JSONObject()
                .put("schema_id", "whisperbook.model_file")
                .put("schema_version", 1)
                .put("sha256", "e".repeat(64))
                .put("media_type", "application/octet-stream")
                .put("byte_length", 78_400_833L)
        // voice.prepare's render_request names the profile's model files.
        val body =
            JSONObject()
                .put("schema_id", "whisperbook.render_request")
                .put("schema_version", 1)
                .put("model_assets", JSONArray().put(vector))
                .toString()
                .toByteArray()
        val render =
            JSONObject()
                .put("schema_id", "whisperbook.render_request")
                .put("schema_version", 1)
                .put("sha256", CompanionClient.sha256(body))
                .put("media_type", "application/json")
                .put("byte_length", body.size)
        val call = request("voice.prepare", JSONObject())
        call
            .getJSONObject("execution_profile")
            .put("profile_id", "supertonic-v1")
            .put("model_assets", JSONArray().put(vector))
        val result =
            JSONObject()
                .put("input_dependencies", JSONArray())
                .put("output_refs", JSONArray().put(render))
        fun materialize(held: Boolean): Pair<List<String>, List<String>> {
            val fetched = mutableListOf<String>()
            val written = mutableListOf<String>()
            CompanionClient.materializeWith(
                call,
                result,
                holds = { _, _ -> held },
                fetch = {
                    fetched += it.getString("sha256")
                    if (it.getString("sha256") == render.getString("sha256")) body else ByteArray(0)
                },
                writer = { r, _ -> written += r.getString("sha256") },
            )
            return fetched to written
        }
        val (fetched, written) = materialize(held = true)
        assertEquals(
            "only the render request is fetched",
            listOf(render.getString("sha256")),
            fetched,
        )
        assertEquals(listOf(render.getString("sha256")), written)
        // The server does not hold it: the 78 MB file is over the cap, as before.
        rejects { materialize(held = false) }
    }

    @Test
    fun pairing_id_survives_select_book() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val client = CompanionClient(context)
        val file = File(context.noBackupFilesDir, "companion/connection.enc")
        // Save a connection the way pair does, through the real encrypted record.
        val save =
            CompanionClient::class
                .java
                .getDeclaredMethod(
                    "saveConnection",
                    Class.forName("com.whisperbook.modular.CompanionClient\$Connection"),
                )
        save.isAccessible = true
        val ctor =
            Class.forName("com.whisperbook.modular.CompanionClient\$Connection")
                .declaredConstructors
                .first()
        ctor.isAccessible = true
        val pairing = UUID.randomUUID().toString()
        val connection =
            ctor.newInstance(
                "https://localhost:9443",
                "a".repeat(64),
                "t".repeat(32),
                "synthetic-android",
                listOf("book-a", "book-b"),
                null,
                pairing,
            )
        try {
            save.invoke(client, connection)
            assertEquals(pairing, CompanionClient(context).connectionSummary()!!.pairingId)
            val summary = client.selectBook("book-b")
            assertEquals(pairing, summary.pairingId)
            assertEquals("book-b", summary.selectedBookId)
            assertEquals(pairing, CompanionClient(context).connectionSummary()!!.pairingId)
        } finally {
            client.disconnect()
            file.delete()
        }
    }

    private val connectionType =
        Class.forName("com.whisperbook.modular.CompanionClient\$Connection")

    /** Saves a synthetic pairing through the real encrypted record, as `pair` does. */
    private fun saveSynthetic(client: CompanionClient, token: String = "t".repeat(32)) {
        val connection =
            connectionType.declaredConstructors
                .first()
                .apply { isAccessible = true }
                .newInstance(
                    "https://127.0.0.1:1",
                    "a".repeat(64),
                    token,
                    "synthetic-android",
                    listOf("book-a"),
                    "book-a",
                    UUID.randomUUID().toString(),
                )
        CompanionClient::class
            .java
            .getDeclaredMethod("saveConnection", connectionType)
            .apply { isAccessible = true }
            .invoke(client, connection)
    }

    private fun method(name: String, vararg types: Class<*>?) =
        CompanionClient::class.java.getDeclaredMethod(name, *types).apply { isAccessible = true }

    @Test
    fun a_forgotten_failed_job_gives_the_next_try_a_new_execution() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val client = CompanionClient(context)
        saveSynthetic(client)
        try {
            val c =
                method("requireConnection", Boolean::class.javaPrimitiveType).invoke(client, false)
            val key = "book-a:cast.attribute:${UUID.randomUUID()}"
            val call = request("cast.attribute", JSONObject().put("n", 1))
            val job = method("job", connectionType, String::class.java, JSONObject::class.java)
            fun executionId(): String =
                job.invoke(client, c, key, JSONObject(CompanionClient.canonical(call))).let {
                    it.javaClass.getDeclaredMethod("getId").apply { isAccessible = true }.invoke(it)
                        as String
                }
            val first = executionId()
            assertEquals("one execution per request digest", first, executionId())
            // Failed and not retried: forgotten, so "Try again" submits a new execution.
            method("forgetJob", connectionType, String::class.java).invoke(client, c, key)
            assertNotEquals(first, executionId())
        } finally {
            client.disconnect()
        }
    }

    @Test
    fun one_connection_load_per_remote_call() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val client = CompanionClient(context)
        val token = "t".repeat(32)
        saveSynthetic(client, token)
        val models =
            listOf("a", "b", "c").map {
                JSONObject()
                    .put("schema_id", "whisperbook.model_file")
                    .put("schema_version", 1)
                    .put("sha256", it.repeat(64))
                    .put("media_type", "application/octet-stream")
                    .put("byte_length", 78_000_000L)
            }
        // What the server said it can do, as asked earlier: it holds the three model files.
        val capabilities =
            JSONObject()
                .put("features", JSONArray().put("client_books"))
                .put(
                    "modules",
                    JSONArray()
                        .put(
                            JSONObject()
                                .put("adapter_id", "whisperbook-voice")
                                .put(
                                    "resident_model_assets",
                                    JSONArray(
                                        models.map {
                                            JSONObject().put("sha256", it.getString("sha256"))
                                        }
                                    ),
                                )
                        ),
                )
        val cacheType = Class.forName("com.whisperbook.modular.CompanionClient\$CapabilityCache")
        val cache =
            cacheType.declaredConstructors
                .first()
                .apply { isAccessible = true }
                .newInstance(
                    CompanionClient.sha256(
                        "https://127.0.0.1:1\n${"a".repeat(64)}\n$token".toByteArray()
                    ),
                    capabilities,
                    null,
                    client.clock(),
                )
        CompanionClient::class
            .java
            .getDeclaredField("capabilityCache")
            .apply { isAccessible = true }
            .set(client, cache)
        val call = request("voice.synthesize", JSONObject(), models)
        call
            .getJSONObject("execution_profile")
            .put("profile_id", "supertonic3-v1")
            .put("model_assets", JSONArray(models))
        try {
            client.connectionLoads = 0
            // Validated, journaled, then stopped at the first request (nothing listens here).
            val failure =
                runCatching {
                        client.execute(
                            "book-x:voice.synthesize:${UUID.randomUUID()}",
                            call,
                            { ByteArray(0) },
                            { _, _ -> },
                            bookId = "book-x",
                        )
                    }
                    .exceptionOrNull()
            assertTrue("$failure", failure is java.io.IOException)
            assertEquals("one load for the whole call", 1, client.connectionLoads)
            // Reused within a passage while the record is unchanged: routing's questions add none.
            client.connectionSummary()
            assertTrue(client.holds(call.getJSONObject("execution_profile")))
            assertEquals(1, client.connectionLoads)
            // A new record (paired again) is read again.
            saveSynthetic(client, token)
            client.connectionSummary()
            assertEquals(2, client.connectionLoads)
        } finally {
            client.disconnect()
        }
    }

    @Test
    fun canonicalIdentityUsesExactSafeBytes() {
        assertEquals(
            "{\"a\":1,\"z\":\"</é>\\n😀\"}",
            CompanionClient.canonical(JSONObject().put("z", "</é>\n😀").put("a", 1)),
        )
        rejects { CompanionClient.canonical(JSONObject().put("unsafe", 9007199254740992L)) }
        rejects { CompanionClient.canonical(JSONObject().put("float", 1.1)) }
        rejects { CompanionClient.canonical("\uD800") }
    }

    @Test
    fun artifactDigestAndLengthAreVerified() {
        val bytes = "synthetic fixture".toByteArray()
        val ref =
            JSONObject()
                .put("schema_id", "whisperbook.text_bytes")
                .put("schema_version", 1)
                .put("sha256", CompanionClient.sha256(bytes))
                .put("media_type", "text/plain")
                .put("byte_length", bytes.size)
        CompanionClient.verifyBytes(ref, bytes)
        rejects { CompanionClient.verifyBytes(ref, "tampered".toByteArray()) }
        rejects {
            CompanionClient.verifyBytes(
                JSONObject(ref.toString()).put("byte_length", bytes.size + 1),
                bytes,
            )
        }
    }

    /** The cast/voice operation ids a server's capabilities offer (any string shaped like one). */
    private fun offeredOperations(
        value: Any?,
        into: MutableSet<String> = mutableSetOf(),
    ): Set<String> =
        into.also {
            when (value) {
                is JSONObject -> value.keys().forEach { k -> offeredOperations(value.get(k), it) }
                is JSONArray ->
                    for (i in 0 until value.length()) offeredOperations(value.get(i), it)
                is String -> if (Regex("(cast|voice)\\.[a-z_]+").matches(value)) it += value
            }
        }

    /**
     * The adapter version to ask [adapter] for: the one the server lists in its capabilities, else
     * the one the catalog's own Cast profile names. Never a number written into a test.
     */
    private fun listedAdapterVersion(
        context: android.content.Context,
        capabilities: JSONObject,
        adapter: String,
    ): String {
        val modules = capabilities.optJSONArray("modules")
        if (modules != null)
            for (i in 0 until modules.length()) {
                val module = modules.optJSONObject(i) ?: continue
                if (module.optString("adapter_id") != adapter) continue
                module
                    .optString("adapter_version")
                    .takeIf { it.isNotEmpty() }
                    ?.let {
                        return it
                    }
            }
        return ModelPacks(context)
            .pinnedProfile(CastRouting.RANKER, JSONObject())
            .getString("adapter_version")
    }

    /**
     * Opt-in synthetic live proof for a server with client-created books and only Cast/Voice
     * modules. Configure adb reverse tcp:9443 tcp:9443, then pass runner arguments
     * companion_endpoint/pin/pairing_token/client_id. No real book content.
     */
    @Test
    fun realPinnedOffloadPersistsReceiptAndResumesExactExecution() {
        val args = InstrumentationRegistry.getArguments()
        val endpoint = args.getString("companion_endpoint")
        assumeTrue("Live pinned companion is an explicit opt-in fixture", endpoint != null)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val client = CompanionClient(context)
        val pin = args.getString("companion_pin")!!
        val summary =
            client.pair(
                endpoint!!,
                pin,
                args.getString("companion_pairing_token")!!,
                args.getString("companion_client_id") ?: "synthetic-android",
            )
        assertEquals(summary, CompanionClient(context).connectionSummary())
        val encrypted =
            File(context.noBackupFilesDir, "companion/connection.enc")
                .readBytes()
                .toString(Charsets.ISO_8859_1)
        assertFalse(encrypted.contains(endpoint))
        assertFalse(encrypted.contains("\"token\""))
        assertEquals("1.0.0", client.capabilities().getString("protocol_version"))
        // A different pin must fail before any bearer/metadata can be sent over HTTP.
        val wrong = if (pin.startsWith("0")) "1" + pin.drop(1) else "0" + pin.drop(1)
        try {
            CompanionClient(context)
                .pair(endpoint, wrong, "synthetic-invalid-pairing-123456", "wrong-pin")
            fail("Wrong certificate pin was trusted")
        } catch (_: javax.net.ssl.SSLException) {}
        val book = "synthetic-${UUID.randomUUID()}"
        val operation = "cast.reconcile"
        try {
            assumeTrue("The server must let phones keep their own books", client.ownBooks())
            assumeTrue(
                "The server offers no $operation to run",
                operation in offeredOperations(client.capabilities()),
            )
            client.createBook(book)
            val payload = JSONObject().put("mention_sets", JSONArray())
            val call =
                request(
                    operation,
                    payload,
                    adapterVersion =
                        listedAdapterVersion(context, client.capabilities(), "whisperbook-cast"),
                )
            val key = "$book/$operation"
            val inputs: (JSONObject) -> ByteArray = { error("This call has no input artifacts") }
            val stored: (JSONObject, ByteArray) -> Unit = { r, b ->
                CompanionClient.verifyBytes(r, b)
            }
            val first = client.execute(key, call, inputs, stored, bookId = book)
            assertTrue(first.getJSONArray("output_refs").length() > 0)
            val limits =
                client.capabilities().optJSONObject("limits")?.keys()?.asSequence()?.toSet()
            if (Offload.releasesJobs(limits ?: emptySet())) {
                // Companion 0.3.0 and later keep no book state: the collected job is released
                // there and forgotten here, and the same call runs again as a new execution.
                assertNull(client.savedReceipt(key, book))
                val again =
                    CompanionClient(context).execute(key, call, inputs, stored, bookId = book)
                assertTrue(again.getJSONArray("output_refs").length() > 0)
                assertNull(client.savedReceipt(key, book))
                return
            }
            val receipt = client.savedReceipt(key, book)!!
            val executionId = receipt.getJSONObject("snapshot").getString("execution_id")
            assertEquals("completed", receipt.getJSONObject("snapshot").getString("state"))
            // The same call from a new client resumes the exact execution.
            CompanionClient(context).execute(key, call, inputs, stored, bookId = book)
            assertEquals(
                executionId,
                client.savedReceipt(key, book)!!.getJSONObject("snapshot").getString("execution_id"),
            )
        } finally {
            runCatching { client.deleteBook(book) }
            client.disconnect()
        }
    }

    /** Opt-in live proof of own books: create, run twice (the second uploads nothing), delete. */
    @Test
    fun realOwnBookRunsOnceUploadsOnceAndIsDeleted() {
        val args = InstrumentationRegistry.getArguments()
        val endpoint = args.getString("companion_endpoint")
        assumeTrue("Live pinned companion is an explicit opt-in fixture", endpoint != null)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val client = CompanionClient(context)
        client.pair(
            endpoint!!,
            args.getString("companion_pin")!!,
            args.getString("companion_pairing_token")!!,
            args.getString("companion_client_id") ?: "synthetic-android",
        )
        assumeTrue("The server must let phones keep their own books", client.ownBooks())
        assumeTrue(
            "The server offers no cast.reconcile to run",
            "cast.reconcile" in offeredOperations(client.capabilities()),
        )
        val book = "synthetic-${UUID.randomUUID()}"
        val directory =
            File(context.cacheDir, "companion-own-${UUID.randomUUID()}").apply { mkdirs() }
        val bytes = "Alice said, \u201cHello.\u201d".toByteArray()
        val sha = CompanionClient.sha256(bytes)
        File(directory, sha).writeBytes(bytes)
        val ref =
            JSONObject()
                .put("schema_id", "whisperbook.text_bytes")
                .put("schema_version", 1)
                .put("sha256", sha)
                .put("media_type", "text/plain")
                .put("byte_length", bytes.size)
        val uploads = java.util.concurrent.atomic.AtomicInteger()
        val reads: (JSONObject) -> ByteArray = {
            uploads.incrementAndGet()
            File(directory, it.getString("sha256")).readBytes()
        }
        val store: (JSONObject, ByteArray) -> Unit = { r, b ->
            CompanionClient.verifyBytes(r, b)
            File(directory, r.getString("sha256")).writeBytes(b)
        }
        // Cast's reconcile takes no model files; the declared input is what is sent once.
        val payload = JSONObject().put("mention_sets", JSONArray())
        val version = listedAdapterVersion(context, client.capabilities(), "whisperbook-cast")
        try {
            client.createBook(book)
            val first =
                client.execute(
                    "$book/capture-1",
                    request("cast.reconcile", payload, adapterVersion = version),
                    reads,
                    store,
                    bookId = book,
                )
            assertTrue(first.getJSONArray("output_refs").length() > 0)
            // A second stage with the same inputs sends nothing new.
            val withInput = request("cast.reconcile", payload, listOf(ref), version)
            client.execute("$book/capture-2", withInput, reads, store, bookId = book)
            val afterSecond = uploads.get()
            assertEquals(1, afterSecond)
            client.execute("$book/capture-3", withInput, reads, store, bookId = book)
            assertEquals("the input was uploaded once", afterSecond, uploads.get())
        } finally {
            runCatching { client.deleteBook(book) }
            directory.deleteRecursively()
            client.disconnect()
        }
    }

    @Test
    fun a_server_paired_again_after_another_gets_its_pairing_id_back() {
        // Review of the pairing fix: without the earlier pairings, a story of server A stopped for
        // good once B was paired, even after A was paired again.
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val client = CompanionClient(context)
        val known = File(context.noBackupFilesDir, "companion/pairings-known.json")
        val keptKnown = known.takeIf { it.exists() }?.readBytes()
        val save =
            CompanionClient::class
                .java
                .declaredMethods
                .first { it.name == "savePaired" }
                .apply { isAccessible = true }
        fun pairingOf(connection: Any): String =
            connection.javaClass
                .getDeclaredField("pairingId")
                .apply { isAccessible = true }
                .get(connection) as String
        fun pair(endpoint: String, pin: String, client_: String = "phone"): String =
            pairingOf(
                save.invoke(
                    client,
                    endpoint,
                    pin,
                    "t".repeat(32),
                    client_,
                    emptyList<String>(),
                    null,
                )!!
            )
        try {
            known.delete()
            client.disconnect()
            val a = pair("https://a.local:8443", "a".repeat(64))
            // The same server again, at another address: the same pairing.
            assertEquals(a, pair("https://192.168.1.20:8443", "a".repeat(64)))
            // Another server at the same address (another certificate): a new pairing.
            val b = pair("https://192.168.1.20:8443", "b".repeat(64))
            assertNotEquals(a, b)
            // A again, after B: A's pairing comes back; then B's.
            assertEquals(a, pair("https://a.local:8443", "a".repeat(64)))
            assertEquals(b, pair("https://b.local:8443", "b".repeat(64)))
            // Another device name with A's server is another client: a new pairing.
            assertNotEquals(a, pair("https://a.local:8443", "a".repeat(64), "tablet"))
            // Pairing again as the same client is one remembered entry, not two.
            assertEquals(a, pair("https://a.local:8443", "a".repeat(64)))
            val entries = JSONArray(known.readText())
            val keys =
                (0 until entries.length()).map {
                    entries.getJSONObject(it).let { e ->
                        e.getString("client_id") + "/" + e.getString("certificate_sha256")
                    }
                }
            assertEquals(keys.distinct(), keys)
            assertEquals(3, keys.size)
            // What is remembered holds no address and no token.
            val text = known.readText()
            assertFalse(
                text.contains("a.local") ||
                    text.contains("192.168") ||
                    text.contains("t".repeat(32))
            )
        } finally {
            client.disconnect()
            if (keptKnown != null) known.writeBytes(keptKnown) else known.delete()
        }
    }
}
