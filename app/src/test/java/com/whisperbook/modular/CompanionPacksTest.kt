package com.whisperbook.modular

import com.whisperbook.modular.ui.CompanionPackCatalog
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class CompanionPacksTest {
    @Test
    fun parsesCompanionPackCatalogAndPartitionsInstalledVsAvailable() {
        val raw =
            JSONObject(
                """
                {
                  "remote_management_enabled": true,
                  "used_bytes": 65051089,
                  "max_disk_bytes": 4294967296,
                  "packs": [
                    {
                      "pack_id": "phonon-31m-en-q8-2026-10-20",
                      "adapter_id": "whisperbook-voice",
                      "engine_id": "phonon",
                      "profile_id": "phonon-31m-en-v2",
                      "title": "Phonon English",
                      "description": "Phonon 31M q8 · English",
                      "languages": ["en"],
                      "license": "Apache-2.0",
                      "license_url": "https://huggingface.co/gradium/phonon-31m-en/blob/main/LICENSE",
                      "requires_acceptance": false,
                      "commercial_use": true,
                      "distribution": "direct_url",
                      "total_bytes": 65051089,
                      "assets_count": 5,
                      "installed": true,
                      "installed_at": 1797400000
                    },
                    {
                      "pack_id": "phonon-40m-fr-q8-2026-10-20",
                      "adapter_id": "whisperbook-voice",
                      "engine_id": "phonon",
                      "profile_id": "phonon-40m-fr-v2",
                      "title": "Phonon French",
                      "description": "Phonon 40M q8 · French",
                      "languages": ["fr"],
                      "license": "CC BY-NC 4.0",
                      "license_url": null,
                      "requires_acceptance": true,
                      "commercial_use": false,
                      "distribution": "local_import",
                      "total_bytes": 75347820,
                      "assets_count": 5,
                      "installed": false,
                      "installed_at": null
                    }
                  ]
                }
                """.trimIndent()
            )

        val catalog = CompanionPackCatalog.parse(raw)
        assertTrue(catalog.remoteManagementEnabled)
        assertEquals(65051089L, catalog.usedBytes)
        assertEquals(4294967296L, catalog.maxDiskBytes)
        assertEquals(1, catalog.installed.size)
        assertEquals(1, catalog.available.size)

        val en = catalog.installed.single()
        assertEquals("phonon-31m-en-q8-2026-10-20", en.packId)
        assertTrue(en.downloadable)
        assertTrue(en.commercialUse)
        assertFalse(en.requiresAcceptance)
        assertEquals(1797400000L, en.installedAt)

        val fr = catalog.available.single()
        assertEquals("phonon-40m-fr-q8-2026-10-20", fr.packId)
        assertFalse(fr.downloadable)
        assertFalse(fr.commercialUse)
        assertTrue(fr.requiresAcceptance)
        assertNull(fr.licenseUrl)
        assertNull(fr.installedAt)
    }

    @Test
    fun bundledAssetsModelsDirectoryLoadsSupertonicPhononAndCastPacks() {
        val candidates =
            listOf(
                File("src/main/assets/models"),
                File("app/src/main/assets/models"),
            )
        val dir = candidates.firstOrNull { it.isDirectory }
        assertNotNull("Expected assets/models directory", dir)

        val files = dir!!.listFiles { f -> f.isFile && f.name.endsWith(".json") }!!.sortedBy { it.name }
        val catalog = ModelCatalog.fromJsonStrings(files.map { it.readText() })

        val supertonic = catalog.find("supertonic3-int8-2026-05-11")
        val phononEn = catalog.find("phonon-31m-en-q8-2026-10-20")
        val phononFr = catalog.find("phonon-40m-fr-q8-2026-10-20")
        assertNotNull(supertonic)
        assertNotNull(phononEn)
        assertNotNull(phononFr)

        // Phonon EN: ungated direct_url Apache-2.0
        assertTrue(phononEn!!.isVoice)
        assertTrue(phononEn.downloadable)
        assertFalse(phononEn.requiresAcceptance)
        assertEquals(listOf("en"), phononEn.languages)
        assertEquals(listOf("hadley", "default"), phononEn.presetIds)
        assertEquals("Hadley", phononEn.voiceLabels["hadley"])
        assertEquals(5, phononEn.files.size)

        // Phonon FR: gated local_import CC BY-NC 4.0
        assertTrue(phononFr!!.isVoice)
        assertFalse(phononFr.downloadable)
        assertTrue(phononFr.requiresAcceptance)
        assertEquals(listOf("fr"), phononFr.languages)
        assertEquals(listOf("lucien", "default"), phononFr.presetIds)
        assertEquals("Lucien", phononFr.voiceLabels["lucien"])
        assertEquals(5, phononFr.files.size)
        assertThrows(IllegalStateException::class.java) { phononFr.requireLicenseAcceptance(false) }
        phononFr.requireLicenseAcceptance(true)
        phononEn.requireLicenseAcceptance(false)

        // Capability-driven VoiceRouting resolves both Phonon profiles directly to CorePack.
        val enTarget = VoiceRouting.resolveProfile("phonon-31m-en-v2", catalog)
        val frTarget = VoiceRouting.resolveProfile("phonon-40m-fr-v2", catalog)
        assertTrue(enTarget is VoiceTarget.CorePack && enTarget.pack.packId == phononEn.packId)
        assertTrue(frTarget is VoiceTarget.CorePack && frTarget.pack.packId == phononFr.packId)
    }
}
