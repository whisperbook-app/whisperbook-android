package com.whisperbook.modular

import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelCatalogTest {
    private val sharedSha = "a".repeat(64)
    private val supertonicOnlySha = "b".repeat(64)
    private val phononEnOnlySha = "c".repeat(64)
    private val phononFrOnlySha = "d".repeat(64)
    private val castSha = "e".repeat(64)

    private fun supertonicJson(): String =
        """
        {
          "pack_id": "supertonic3-int8-2026-05-11",
          "engine_id": "supertonic3",
          "profile_id": "supertonic3-v2",
          "runtime": "sherpa-onnx",
          "runtime_version": "2.0.1",
          "module": "voice",
          "title": "Neural voices",
          "description": "Supertonic 3 · English and French",
          "license": "OpenRAIL-M",
          "languages": ["en", "fr"],
          "preset_ids": ["0", "1"],
          "files": [
            {
              "filename": "vocoder.onnx",
              "url": "https://example.com/vocoder.onnx",
              "artifact": {"schema_id": "whisperbook.model_asset", "schema_version": 2, "sha256": "$supertonicOnlySha", "media_type": "application/octet-stream", "byte_length": 12}
            },
            {
              "filename": "shared.bin",
              "url": "https://example.com/shared.bin",
              "artifact": {"schema_id": "whisperbook.model_asset", "schema_version": 2, "sha256": "$sharedSha", "media_type": "application/octet-stream", "byte_length": 8}
            }
          ]
        }
        """.trimIndent()

    private fun phononEnJson(): String =
        """
        {
          "pack_id": "phonon-31m-en-q8-2026-12-15",
          "engine_id": "phonon",
          "profile_id": "phonon-31m-en-v2",
          "runtime": "ptts",
          "runtime_version": "0.9.0",
          "module": "voice-phonon-en",
          "title": "Phonon English",
          "description": "Fast pure-permissive English voices",
          "license": "Apache-2.0",
          "languages": ["en"],
          "distribution": "direct_url",
          "voices": [
            {"voice_id": "hadley", "label": "Hadley", "gender": "female"}
          ],
          "files": [
            {
              "filename": "model.q8.gguf",
              "url": "https://example.com/phonon-en.gguf",
              "artifact": {"schema_id": "whisperbook.model_asset", "schema_version": 2, "sha256": "$phononEnOnlySha", "media_type": "application/octet-stream", "byte_length": 16}
            },
            {
              "filename": "shared.bin",
              "url": "https://example.com/shared.bin",
              "artifact": {"schema_id": "whisperbook.model_asset", "schema_version": 2, "sha256": "$sharedSha", "media_type": "application/octet-stream", "byte_length": 8}
            }
          ]
        }
        """.trimIndent()

    private fun phononFrGatedJson(): String =
        """
        {
          "pack_id": "phonon-40m-fr-q8-2026-12-15",
          "engine_id": "phonon",
          "profile_id": "phonon-40m-fr-v2",
          "runtime": "ptts",
          "runtime_version": "0.9.0",
          "module": "voice-phonon-fr",
          "title": "Phonon French",
          "description": "French neural voices (import only)",
          "license": "CC BY-NC 4.0",
          "requires_acceptance": true,
          "distribution": "local_import",
          "languages": ["fr"],
          "voices": [
            {"voice_id": "lucien", "label": "Lucien", "gender": "male"}
          ],
          "files": [
            {
              "filename": "model.q8.gguf",
              "artifact": {"schema_id": "whisperbook.model_asset", "schema_version": 2, "sha256": "$phononFrOnlySha", "media_type": "application/octet-stream", "byte_length": 20}
            }
          ]
        }
        """.trimIndent()

    private fun castJson(): String =
        """
        {
          "pack_id": "qwen3-4b-instruct-q4-2026-11-14",
          "profile_id": "neural-qwen3-4b-instruct-q4-v3",
          "module": "cast",
          "title": "Character understanding",
          "description": "Qwen3 4B",
          "license": "Apache-2.0",
          "files": [
            {
              "filename": "qwen.gguf",
              "url": "https://example.com/qwen.gguf",
              "artifact": {"schema_id": "whisperbook.model_asset", "schema_version": 2, "sha256": "$castSha", "media_type": "application/vnd.gguf", "byte_length": 10}
            }
          ]
        }
        """.trimIndent()

    private fun multiCatalog(): ModelCatalog =
        ModelCatalog.fromJsonStrings(listOf(castJson(), phononFrGatedJson(), phononEnJson(), supertonicJson()))

    private fun sha256(json: JSONObject): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(json.toString().toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun writeAtomic(file: File, bytes: ByteArray) {
        file.parentFile?.mkdirs()
        file.writeBytes(bytes)
    }

    @Test
    fun bundledAssetsParseIntoMultiPackCatalogAndResolveAliases() {
        val modelsDir = File("src/main/assets/models")
        val files = modelsDir.listFiles { f -> f.isFile && f.name.endsWith(".json") }!!.sortedBy { it.name }
        assertTrue("Expected bundled manifests in ${modelsDir.absolutePath}", files.size >= 3)

        val catalog = ModelCatalog.fromJsonStrings(files.map { it.readText() })
        for (pack in catalog.packs.filter { it.isVoice }) {
            // Voice model files can be held by Companion alone. They are never JCS documents.
            assertTrue(pack.refs.all { it.getString("media_type") != "application/json" })
        }
        assertEquals("supertonic3-int8-2026-05-11", catalog.require("voice").packId)
        assertEquals("supertonic3-int8-2026-05-11", catalog.require("supertonic3-int8-2026-05-11").packId)
        assertEquals("qwen3-4b-instruct-q4-2026-11-14", catalog.require("cast").packId)
        assertEquals("en-speaker-ranker-v2-cpu-2026-11-20", catalog.require("cast-ranker").packId)
        assertEquals(catalog.require("voice").packId, catalog.findByProfileId("supertonic3-v2")?.packId)
    }

    @Test
    fun multiPackCatalogOrdersVoiceFirstAndDistinguishesDirectVsImportDistribution() {
        val catalog = multiCatalog()
        assertEquals("supertonic3-int8-2026-05-11", catalog.packs[0].packId)
        assertTrue(catalog.require("phonon-31m-en-q8-2026-12-15").downloadable)
        assertFalse(catalog.require("phonon-40m-fr-q8-2026-12-15").downloadable)
        assertTrue(catalog.require("phonon-40m-fr-q8-2026-12-15").requiresAcceptance)
        assertEquals(mapOf("hadley" to "Hadley"), catalog.require("phonon-31m-en-q8-2026-12-15").voiceLabels)
        assertEquals(listOf("supertonic3-int8-2026-05-11", "phonon-31m-en-q8-2026-12-15"), catalog.voicePacks("en").map { it.packId })
        assertEquals(listOf("supertonic3-int8-2026-05-11", "phonon-40m-fr-q8-2026-12-15"), catalog.voicePacks("fr").map { it.packId })
    }

    @Test
    fun legacySelectionJsonMigratesCleanlyAndSupportsPerLanguageVoiceDefaults() {
        val dir = Files.createTempDirectory("wb-selection").toFile()
        try {
            val file = File(dir, "selection.json")
            file.writeText("""{"voice":true,"cast":true}""")
            val catalog = multiCatalog()
            val store = PackSelectionStore(catalog, file)

            assertEquals("supertonic3-int8-2026-05-11", store.activeVoicePack("en")?.packId)
            assertEquals("supertonic3-int8-2026-05-11", store.activeVoicePack("fr")?.packId)
            assertTrue(store.isSelected("voice"))
            assertTrue(store.isSelected("cast"))
            assertFalse(store.isSelected("phonon-31m-en-q8-2026-12-15"))

            // Enabling Phonon EN switches English without disturbing French (ADR 0014).
            store.select("phonon-31m-en-q8-2026-12-15", true, ::writeAtomic)
            assertEquals("phonon-31m-en-q8-2026-12-15", store.activeVoicePack("en")?.packId)
            assertEquals("supertonic3-int8-2026-05-11", store.activeVoicePack("fr")?.packId)
            assertTrue(store.isSelected("phonon-31m-en-q8-2026-12-15"))
            assertTrue(store.isSelected("supertonic3-int8-2026-05-11"))

            // Turning off Phonon EN clears English to system TTS while preserving French Supertonic.
            store.select("phonon-31m-en-q8-2026-12-15", false, ::writeAtomic)
            assertNull(store.activeVoicePack("en"))
            assertEquals("supertonic3-int8-2026-05-11", store.activeVoicePack("fr")?.packId)

            // Explicit per-language selection for French Phonon.
            store.selectVoiceForLanguage("fr", "phonon-40m-fr-q8-2026-12-15", ::writeAtomic)
            assertEquals("phonon-40m-fr-q8-2026-12-15", store.activeVoicePack("fr")?.packId)
            assertFalse(store.isSelected("supertonic3-int8-2026-05-11"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun legacyVoiceOffMigrationKeepsSystemTts() {
        val dir = Files.createTempDirectory("wb-selection-off").toFile()
        try {
            val file = File(dir, "selection.json")
            file.writeText("""{"voice":false}""")
            val store = PackSelectionStore(multiCatalog(), file)
            assertNull(store.activeVoicePack("en"))
            assertNull(store.activeVoicePack("fr"))
            assertFalse(store.isSelected("voice"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun existingPhononDownloadsSurviveTheMediaTypeCorrectionOnlyWithExactPins() {
        val root = Files.createTempDirectory("wb-upgrade").toFile()
        try {
            val catalog = ModelCatalog.fromJsonStrings(
                File("src/main/assets/models").listFiles()!!.filter { it.extension == "json" }.map { it.readText() }
            )
            val installs = PackInstallStore(catalog, root, root, ::sha256)
            File(root, "objects").mkdirs()
            for (pack in catalog.packs.filter { it.engineId == "phonon" }) {
                val previous = JSONObject(pack.raw.toString())
                if (pack.languages == listOf("fr")) {
                    previous.put("license_url", "https://huggingface.co/gradium/phonon-40m-fr")
                }
                val olderLinkDigest = sha256(previous)
                val files = previous.getJSONArray("files")
                for (i in 0 until files.length()) {
                    val file = files.getJSONObject(i)
                    val asset = file.getJSONObject("artifact")
                    if (file.getString("filename").endsWith(".json")) asset.put("media_type", "application/json")
                    java.io.RandomAccessFile(installs.objectFile(asset), "rw").use { it.setLength(asset.getLong("byte_length")) }
                }
                val marker = installs.markerFile(pack)
                marker.writeText(olderLinkDigest)
                assertTrue(installs.isInstalled(pack.packId))
                marker.writeText(sha256(previous))
                assertTrue(installs.isInstalled(pack.packId))
                files.getJSONObject(0).getJSONObject("artifact").put("sha256", "0".repeat(64))
                marker.writeText(sha256(previous))
                assertFalse(installs.isInstalled(pack.packId))
            }
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun installStoreMigratesLegacyMarkerAndRefcountsSharedCasBlobsOnUninstall() {
        val root = Files.createTempDirectory("wb-install").toFile()
        try {
            val home = File(root, "models").apply { mkdirs() }
            val storeDir = File(root, "store").apply { File(this, "objects").mkdirs() }
            val catalog = multiCatalog()
            val installStore = PackInstallStore(catalog, home, storeDir, ::sha256)

            // Populate CAS objects for Supertonic + Phonon EN (they share `sharedSha`).
            File(storeDir, "objects/$supertonicOnlySha").writeBytes(ByteArray(12))
            File(storeDir, "objects/$phononEnOnlySha").writeBytes(ByteArray(16))
            File(storeDir, "objects/$sharedSha").writeBytes(ByteArray(8))

            // Simulate v2.1 legacy `voice.installed` marker.
            File(home, "voice.installed").writeText(sha256(catalog.require("voice").raw))
            assertTrue(installStore.isInstalled("voice"))
            assertTrue(installStore.isInstalled("supertonic3-int8-2026-05-11"))

            // Install Phonon EN alongside Supertonic 3.
            installStore.markInstalled("phonon-31m-en-q8-2026-12-15", ::writeAtomic)
            assertTrue(installStore.isInstalled("phonon-31m-en-q8-2026-12-15"))

            // Uninstalling Supertonic frees only its unique blob (12 B) and preserves shared blob (8 B).
            val freedFirst = installStore.uninstall("supertonic3-int8-2026-05-11")
            assertEquals(12L, freedFirst)
            assertFalse(installStore.isInstalled("voice"))
            assertFalse(File(storeDir, "objects/$supertonicOnlySha").exists())
            assertTrue(File(storeDir, "objects/$sharedSha").exists())
            assertTrue(installStore.isInstalled("phonon-31m-en-q8-2026-12-15"))

            // Uninstalling Phonon EN frees both its unique blob (16 B) and the now-unshared blob (8 B).
            val freedSecond = installStore.uninstall("phonon-31m-en-q8-2026-12-15")
            assertEquals(24L, freedSecond)
            assertFalse(File(storeDir, "objects/$phononEnOnlySha").exists())
            assertFalse(File(storeDir, "objects/$sharedSha").exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun voiceRoutingResolvesCorePacksPluginsAndSystemTtsDynamically() {
        val catalog = multiCatalog()

        assertEquals(VoiceTarget.SystemTts, VoiceRouting.resolveProfile(VoiceRouting.SYSTEM_TTS_PROFILE, catalog))

        val supertonic = VoiceRouting.resolveProfile(VoiceRouting.SUPERTONIC_PROFILE, catalog)
        assertTrue(supertonic is VoiceTarget.CorePack)
        assertEquals("supertonic3-int8-2026-05-11", (supertonic as VoiceTarget.CorePack).pack.packId)

        // New catalog voice pack resolves without touching VoiceRouting code.
        val phonon = VoiceRouting.resolveProfile("phonon-31m-en-v2", catalog)
        assertTrue(phonon is VoiceTarget.CorePack)
        assertEquals("phonon-31m-en-q8-2026-12-15", (phonon as VoiceTarget.CorePack).pack.packId)

        // Built-in Piper plugin profile and arbitrary discovered voice plugin profile both resolve.
        assertEquals(
            VoiceTarget.ExternalPlugin(VoiceRouting.PIPER_PLUGIN_PROFILE),
            VoiceRouting.resolveProfile(VoiceRouting.PIPER_PLUGIN_PROFILE, catalog),
        )
        assertEquals(
            VoiceTarget.ExternalPlugin("custom-plugin-voice-v2"),
            VoiceRouting.resolveProfile("custom-plugin-voice-v2", catalog, setOf("custom-plugin-voice-v2")),
        )

        // Unknown profile does not crash resolveProfile; reports typed Unknown.
        assertEquals(
            VoiceTarget.Unknown("future-engine-v9"),
            VoiceRouting.resolveProfile("future-engine-v9", catalog),
        )
        assertNotNull(VoiceRouting.moduleForProfile("phonon-31m-en-v2", catalog))
    }
}
