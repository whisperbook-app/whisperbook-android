package com.whisperbook.modular

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.time.Instant
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Isolated on-device Wave 5 v2.0.0 smoke tests executed on physical ARM64 Android hardware.
 * Uses temporary directories so the user's on-device library is never modified.
 */
@RunWith(AndroidJUnit4::class)
class Wave5OnDeviceSmokeTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun allFourV2NativeLibrariesDescribeVersion210() {
        for (module in listOf("document", "cast", "voice", "conductor")) {
            val desc = JSONObject(NativeBridge.describe(module))
            assertEquals("$module wire_version", "2.1.0", desc.getString("wire_version"))
            assertEquals("$module adapter_version", "2.1.0", desc.getString("adapter_version"))
            assertTrue("$module operations non-empty", desc.getJSONArray("operations").length() > 0)
        }
        // Release hooks must succeed cleanly without crash even when idle.
        NativeBridge.releaseModels("cast")
        NativeBridge.releaseModels("voice")
    }

    @Test
    fun endToEndV2DocumentCastConductorBookmarkCompactOnDevice() {
        val tempRoot = File(context.cacheDir, "wave5-smoke-${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val storeDir = File(tempRoot, "store").apply { mkdirs() }
            val dbPath = File(tempRoot, "conductor.sqlite").path
            val bookId = "smoke-${UUID.randomUUID()}"

            fun call(
                module: String,
                operation: String,
                profile: JSONObject,
                payload: JSONObject,
                inputs: List<JSONObject> = emptyList(),
            ): List<JSONObject> {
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
                                .put("input_artifacts", JSONArray(inputs))
                                .put("required_features", JSONArray())
                                .put("execution_profile", profile),
                        )
                val events = JSONArray(NativeBridge.callProcessor(module, storeDir.path, invocation.toString()))
                val completed =
                    (0 until events.length())
                        .map { events.getJSONObject(it) }
                        .lastOrNull { it.optString("type") == "completed" }
                        ?: throw AssertionError("$module/$operation failed: $events")
                val outputs = completed.getJSONObject("result").getJSONArray("output_refs")
                return (0 until outputs.length()).map { outputs.getJSONObject(it) }
            }

            fun profile(adapter: String, id: String) =
                JSONObject()
                    .put("profile_id", id)
                    .put("adapter_id", adapter)
                    .put("adapter_version", "2.1.0")
                    .put("model_assets", JSONArray())
                    .put("semantic_settings", JSONObject())

            val docProfile = profile("whisperbook-document", "default")
            val castProfile = profile("whisperbook-cast", "rules-en-fr-v2")

            // 1. Document: capture -> extract -> prepare (Contracts v2.0)
            val capture =
                call(
                    "document",
                    "document.capture",
                    docProfile,
                    JSONObject()
                        .put("source_name", "Wave 5 On-Device Smoke")
                        .put("media_type", "text/plain")
                        .put("language", "en")
                        .put("content_utf8", "Chapter 1\n\nAlice opened the window.\n\n\"Hello there,\" she said."),
                )
            val source = capture.first { it.getString("schema_id") == "whisperbook.source_snapshot" }
            assertEquals(2, source.getInt("schema_version"))

            val raw =
                call(
                    "document",
                    "document.extract",
                    docProfile,
                    JSONObject().put("source_snapshot", source),
                    capture,
                )
            val rawRef = raw.first { it.getString("schema_id") == "whisperbook.raw_book" }

            val prepared =
                call(
                    "document",
                    "document.prepare",
                    docProfile,
                    JSONObject().put("raw_book", rawRef).put("language", "en"),
                    capture + raw,
                )
            val readingRef = prepared.first { it.getString("schema_id") == "whisperbook.reading_book" }

            // 2. Build normative v2 chapter_slice & run Cast: segment -> mentions -> reconcile -> attribute
            val readingSha = readingRef.getString("sha256")
            val readingFile = File(storeDir, "objects/$readingSha")
            val readingDoc = JSONObject(readingFile.readText())
            val firstChapter = readingDoc.getJSONArray("chapters").getJSONObject(0)
            val chapterId = firstChapter.getString("chapter_id")
            val blockIds = firstChapter.getJSONArray("block_ids")
            val wanted = (0 until blockIds.length()).map { blockIds.getString(it) }.toSet()
            val byId =
                (0 until readingDoc.getJSONArray("blocks").length())
                    .map { readingDoc.getJSONArray("blocks").getJSONObject(it) }
                    .filter { it.getString("block_id") in wanted }
                    .associateBy { it.getString("block_id") }
            val projectedBlocks = JSONArray()
            val keys = listOf("block_id", "text", "role", "language", "language_ranges", "style_ranges")
            for (i in 0 until blockIds.length()) {
                val src = byId.getValue(blockIds.getString(i))
                val item = JSONObject()
                for (k in keys) if (src.has(k) && !src.isNull(k)) item.put(k, src.get(k))
                projectedBlocks.put(item)
            }
            val sliceBytes =
                NativeComposition.canonical(
                    JSONObject()
                        .put("schema_id", "whisperbook.chapter_slice")
                        .put("schema_version", 2)
                        .put("chapter_id", chapterId)
                        .put("title", firstChapter.getString("title"))
                        .put("language", readingDoc.getString("language"))
                        .put("extent", "chapter")
                        .put("blocks", projectedBlocks)
                ).toByteArray(Charsets.UTF_8)
            val sliceSha = NativeComposition.digest(sliceBytes)
            val sliceFile = File(storeDir, "objects/$sliceSha")
            sliceFile.parentFile!!.mkdirs()
            sliceFile.writeBytes(sliceBytes)
            val sliceRef =
                JSONObject()
                    .put("schema_id", "whisperbook.chapter_slice")
                    .put("schema_version", 2)
                    .put("media_type", "application/json")
                    .put("sha256", sliceSha)
                    .put("byte_length", sliceBytes.size.toLong())

            val segOut =
                call(
                    "cast",
                    "cast.segment",
                    castProfile,
                    JSONObject().put("chapter_slice", sliceRef).put("chapter_id", chapterId),
                    listOf(sliceRef),
                )
            val segRef = segOut.first { it.getString("schema_id") == "whisperbook.segmentation" }

            val mentionsOut =
                call(
                    "cast",
                    "cast.mentions",
                    castProfile,
                    JSONObject().put("chapter_slice", sliceRef).put("segmentation", segRef),
                    listOf(sliceRef, segRef),
                )
            val mentionsRef = mentionsOut.first { it.getString("schema_id") == "whisperbook.mentions" }

            val reconcileOut =
                call(
                    "cast",
                    "cast.reconcile",
                    castProfile,
                    JSONObject().put("mention_sets", JSONArray().put(mentionsRef)),
                    listOf(sliceRef, segRef, mentionsRef),
                )
            val candRef = reconcileOut.first { it.getString("schema_id") == "whisperbook.cast_candidates" }

            val attrOut =
                call(
                    "cast",
                    "cast.attribute",
                    castProfile,
                    JSONObject()
                        .put("chapter_slice", sliceRef)
                        .put("segmentation", segRef)
                        .put("cast_candidates", candRef),
                    listOf(sliceRef, segRef, mentionsRef, candRef),
                )
            val attrRef = attrOut.first { it.getString("schema_id") == "whisperbook.attribution" }

            // 3. Conductor v2: open -> head -> add_bookmark -> compact_book
            fun conductor(req: JSONObject): JSONObject {
                req.put("schema_version", 2).put("store_path", storeDir.path)
                val res = JSONObject(NativeBridge.conductorCall(dbPath, req.toString()))
                assertTrue("Conductor error: $res", res.optBoolean("ok", false))
                return res
            }

            val voiceProfile = profile("whisperbook-voice", "android-system-tts-v2")
            fun command(expectedRev: Long, type: String, payload: JSONObject): JSONObject {
                val res =
                    conductor(
                        JSONObject()
                            .put("action", "command")
                            .put(
                                "command",
                                JSONObject()
                                    .put("command_id", UUID.randomUUID().toString())
                                    .put("book_id", bookId)
                                    .put("expected_revision", expectedRev)
                                    .put("type", type)
                                    .put("payload", payload),
                            )
                    )
                val receipt = res.getJSONObject("result")
                assertTrue("Command $type rejected: $receipt", receipt.optBoolean("accepted", false))
                return receipt
            }

            command(
                0L,
                "open_book",
                JSONObject()
                    .put("source_snapshot", source)
                    .put("profile", voiceProfile)
                    .put("input_artifacts", JSONArray(capture + raw + prepared)),
            )
            command(
                1L,
                "accept_artifacts",
                JSONObject()
                    .put("artifacts", JSONArray().put(readingRef))
                    .put("input_artifacts", JSONArray(capture + raw + prepared)),
            )
            val head =
                conductor(
                    JSONObject()
                        .put("action", "head")
                        .put("book_id", bookId)
                        .put("snapshot_versions", JSONArray().put(2)),
                ).getJSONObject("result")
            assertEquals("conductor.book_head", head.getString("view_type"))
            assertEquals(2, head.getInt("schema_version"))

            val rawDoc = JSONObject(File(storeDir, "objects/${rawRef.getString("sha256")}").readText())
            val sourceTextSha = rawDoc.getJSONObject("source_text").getString("sha256")
            val sourceText = File(storeDir, "objects/$sourceTextSha").readText()
            val aliceStart = sourceText.indexOf("Alice")
            assertTrue("Source text must contain Alice", aliceStart >= 0)
            val aliceByteStart = sourceText.substring(0, aliceStart).toByteArray(Charsets.UTF_8).size
            val aliceByteEnd = aliceByteStart + "Alice".toByteArray(Charsets.UTF_8).size
            val prefix = sourceText.substring((aliceStart - 16).coerceAtLeast(0), aliceStart)
            val suffix = sourceText.substring(aliceStart + 5, (aliceStart + 21).coerceAtMost(sourceText.length))

            val bookmarkId = UUID.randomUUID().toString()
            command(
                2L,
                "add_bookmark",
                JSONObject().put(
                    "bookmark",
                    JSONObject()
                        .put("bookmark_id", bookmarkId)
                        .put("note", "Smoke note")
                        .put("created_at", Instant.now().toString())
                        .put(
                            "anchor",
                            JSONObject()
                                .put("source_snapshot", source)
                                .put("range", JSONObject().put("start", aliceByteStart).put("end", aliceByteEnd))
                                .put("quote", "Alice")
                                .put("prefix", prefix)
                                .put("suffix", suffix),
                        ),
                ),
            )

            val compacted =
                conductor(
                    JSONObject()
                        .put("action", "compact_book")
                        .put("book_id", bookId)
                        .put("retain_undo_takes", 1),
                )
            assertTrue(compacted.optBoolean("ok", false))
            assertNotNull(candRef)
            assertNotNull(attrRef)
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test
    fun pipelineGovernorAndPluginDiscoveryWorkOnRealDevice() {
        val decision = PipelineGovernor.of(context).evaluate()
        assertTrue(decision.recommendedThreads in 1..8)
        assertTrue(decision.lookaheadSeconds > 0.0)
        val discovery = PluginDiscovery(context)
        val plugins = discovery.discover()
        assertNotNull(plugins)
        val qairt = plugins.firstOrNull { it.packageName == "com.whisperbook.plugin.qairt" }
        if (qairt != null) {
            assertTrue("QAIRT plugin must be signature-trusted", qairt.signatureTrusted)
            assertTrue(
                "QAIRT wire_version must be SemVer 2.x.y",
                DereferencedGrants.isCompatibleWireVersion(qairt.wireVersion),
            )
            assertEquals("whisperbook-cast", qairt.adapterId)
            assertTrue(
                "QAIRT adapter_version must be 2.x.y",
                DereferencedGrants.isCompatibleWireVersion(qairt.adapterVersion),
            )
            assertTrue("htp profile advertised", "en-speaker-ranker-v2-htp" in qairt.profileIds)
            assertTrue("gpu profile advertised", "en-speaker-ranker-v2-gpu" in qairt.profileIds)
            assertTrue("Qualcomm licence gate enforced", qairt.licences.any { it.acceptanceRequired })
        }
    }
}
