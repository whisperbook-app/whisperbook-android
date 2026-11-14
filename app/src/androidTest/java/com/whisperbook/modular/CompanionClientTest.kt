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
                    .put("adapter_version", "0.1.0")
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
        input.getJSONObject("execution_profile").put("profile_id", "different-model")
        rejects { CompanionClient.validateOffloadRequest(input) }
        rejects {
            CompanionClient.validateOffloadRequest(request("voice.synthesize", JSONObject()))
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

    /**
     * Opt-in synthetic live proof. Configure adb reverse tcp:9443 tcp:9443, then pass runner
     * arguments companion_endpoint/pin/pairing_token/client_id/book_id. No real book content.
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
                args.getString("companion_book_id"),
            )
        assertTrue(client.isPaired())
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
        val directory =
            File(context.cacheDir, "companion-proof-${UUID.randomUUID()}").apply { mkdirs() }
        val refs = linkedMapOf<String, JSONObject>()
        val input: (JSONObject) -> ByteArray = {
            File(directory, it.getString("sha256")).readBytes()
        }
        val output: (JSONObject, ByteArray) -> Unit = { ref, bytes ->
            CompanionClient.verifyBytes(ref, bytes)
            File(directory, ref.getString("sha256")).writeBytes(bytes)
            refs[ref.getString("sha256")] = JSONObject(ref.toString())
        }
        val prefix = "synthetic-${UUID.randomUUID()}"
        fun run(stage: String, payload: JSONObject): JSONObject {
            val result =
                client.execute(
                    "$prefix/$stage",
                    request(stage, payload, refs.values.toList()),
                    input,
                    output,
                )
            val expected =
                when (stage) {
                    "document.capture" -> "source_snapshot"
                    "document.extract" -> "raw_book"
                    "document.prepare" -> "reading_book"
                    "cast.segment" -> "segmentation"
                    else -> error("Unsupported fixture stage")
                }
            val outputs = result.getJSONArray("output_refs")
            return (0 until outputs.length())
                .map { outputs.getJSONObject(it) }
                .first { it.getString("schema_id") == "whisperbook.$expected" }
        }
        try {
            val capturePayload =
                JSONObject()
                    .put("content_utf8", "Alice said, “Hello.”\nBob answered, “Bonjour.”")
                    .put("source_name", "synthetic-offload.txt")
                    .put("media_type", "text/plain")
                    .put("language", "en")
            val source = run("document.capture", capturePayload)
            val captureReceipt = client.savedReceipt("$prefix/document.capture")!!
            val captureId = captureReceipt.getJSONObject("snapshot").getString("execution_id")
            val savedInputs = emptyList<JSONObject>()
            val resumed =
                CompanionClient(context)
                    .execute(
                        "$prefix/document.capture",
                        request("document.capture", capturePayload, savedInputs),
                        input,
                        output,
                    )
            assertTrue(
                (0 until resumed.getJSONArray("output_refs").length())
                    .map {
                        resumed.getJSONArray("output_refs").getJSONObject(it).getString("sha256")
                    }
                    .contains(source.getString("sha256"))
            )
            assertEquals(
                captureId,
                client
                    .savedReceipt("$prefix/document.capture")!!
                    .getJSONObject("snapshot")
                    .getString("execution_id"),
            )
            val raw = run("document.extract", JSONObject().put("source_snapshot", source))
            val reading =
                run("document.prepare", JSONObject().put("raw_book", raw).put("language", "en"))
            val readingData = JSONObject(input(reading).toString(Charsets.UTF_8))
            val chapter =
                readingData.getJSONArray("chapters").getJSONObject(0).getString("chapter_id")
            val segments =
                run(
                    "cast.segment",
                    JSONObject().put("reading_book", reading).put("chapter_id", chapter),
                )
            assertEquals("whisperbook.segmentation", segments.getString("schema_id"))
            val receipt = client.savedReceipt("$prefix/cast.segment")!!
            assertEquals("completed", receipt.getJSONObject("snapshot").getString("state"))
            assertTrue(receipt.getLong("next_cursor") > 0)
            assertEquals(
                receipt.getLong("next_cursor"),
                CompanionClient(context).observe("$prefix/cast.segment").getLong("next_cursor"),
            )
        } finally {
            directory.deleteRecursively()
            client.disconnect()
        }
    }
}
