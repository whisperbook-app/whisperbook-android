package com.whisperbook.modular

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ArtifactReferencesAcceptanceTest {
    private val host = NativeComposition(ApplicationProvider.getApplicationContext<Context>())

    private fun fixture() = JSONObject().put("schema_id", "whisperbook.fixture").put("schema_version", 1)

    @Test
    fun streamingClosureMatchesLegacyRootFirstOrderAndDeduplication() {
        val bytes = host.put(UUID.randomUUID().toString().toByteArray(), "whisperbook.fixture_bytes", "application/octet-stream")
        val reserved = host.put(UUID.randomUUID().toString().toByteArray(), "whisperbook.fixture_bytes", "application/octet-stream")
        val left = host.putJson(fixture().put("nested", JSONArray().put(bytes)))
        val right = host.putJson(fixture().put("first", bytes).put("second", left)
            .put("metadata", JSONObject().put("media_type", JSONObject().put("asset", reserved))))
        val root = host.putJson(fixture().put("items", JSONArray().put(left).put(right).put(bytes)))
        val expected = linkedMapOf<String, JSONObject>()
        fun visit(value: Any?) {
            when (value) {
                is JSONObject -> if (setOf("sha256", "byte_length", "media_type", "schema_id").all { value.has(it) }) {
                    val sha = value.getString("sha256")
                    if (!expected.containsKey(sha)) {
                        val file = host.objectFile(value)
                        expected[sha] = value
                        if (value.getString("media_type") == "application/json") visit(JSONObject(file.readText()))
                    }
                } else value.keys().forEach { visit(value.get(it)) }
                is JSONArray -> repeat(value.length()) { visit(value.get(it)) }
            }
        }
        visit(root)
        val actual = host.closure(root)
        assertEquals(NativeComposition.canonical(JSONArray(expected.values.toList())), NativeComposition.canonical(JSONArray(actual)))
        assertEquals(root.getString("sha256"), actual.first().getString("sha256"))
        assertEquals(5, actual.size)
        val extra = JSONObject(bytes.toString()).put("extra", true)
        assertTrue("Closed reference fields must not be silently stripped", runCatching {
            ArtifactReferences.scan(JSONObject().put("nested", extra).toString().reader())
        }.isFailure)
    }

    @Test
    fun largeNonReferenceMapsAreNotMaterializedAndDependenciesStillVerify() {
        val dependency = host.put(UUID.randomUUID().toString().toByteArray(), "whisperbook.fixture_bytes", "application/octet-stream")
        val json = buildString {
            append("{\"dependency\":$dependency,\"rows\":[")
            repeat(80_366) { index ->
                if (index > 0) append(',')
                append("""{"block_id":"b-$index","reading_range":{"start":0,"end":12},"text":"A bounded synthetic row."}""")
            }
            append("],\"schema_id\":\"whisperbook.fixture\",\"schema_version\":1}")
        }
        val root = host.put(json.toByteArray(), "whisperbook.fixture", "application/json")
        assertEquals(listOf(root.getString("sha256"), dependency.getString("sha256")), host.closure(root).map { it.getString("sha256") })
        val file = host.objectFile(dependency)
        val original = file.readBytes()
        try {
            file.writeBytes(ByteArray(original.size) { 0 })
            assertTrue("A changed dependency must fail integrity verification", runCatching { host.closure(root) }.isFailure)
        } finally {
            file.writeBytes(original)
        }
    }
}
