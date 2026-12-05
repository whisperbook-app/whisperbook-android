package com.whisperbook.modular

import com.whisperbook.modular.ui.ErrorHints
import com.whisperbook.modular.ui.Palette
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/**
 * Unit tests for Wave 5 Android v2.0.0 capabilities:
 * - PipelineGovernor (RAM >= 2.5 GB gate, thermal thread scaling, battery/charging lookahead)
 * - Companion v2 PairingUri, E2EE AES-256-GCM sync encryption, RFC 8785 finite-float canonicalization
 * - ADR 0024 PluginDiscovery descriptor parsing and licence acceptance gating
 * - Contracts v2.0 RFC 7845 Ogg/Opus framing duration screening
 * - Palette.Sepia WCAG AA/AAA contrast ratios
 * - Actionable ErrorHints classification
 */
class Wave5V2FeaturesTest {
    private fun telemetry(
        availRamBytes: Long = 4_000_000_000L,
        lowMemory: Boolean = false,
        thermalStatus: Int = 0,
        charging: Boolean = false,
        batteryPercent: Int = 80,
    ) =
        object : PipelineGovernor.Telemetry {
            override fun availableRamBytes(): Long = availRamBytes
            override fun isLowMemory(): Boolean = lowMemory
            override fun thermalStatus(): Int = thermalStatus
            override fun isCharging(): Boolean = charging
            override fun batteryPercent(): Int = batteryPercent
        }

    @Test
    fun pipelineGovernorEnforcesRamGateAndThermalScaling() {
        val coolRich = PipelineGovernor(telemetry(availRamBytes = 3_000_000_000L, thermalStatus = 0)).evaluate()
        assertTrue(coolRich.allowParallelImportAndPrep)
        assertEquals(4, coolRich.recommendedThreads)
        assertEquals(900.0, coolRich.lookaheadSeconds, 1e-6)
        assertFalse(coolRich.pauseForLowBattery)
        assertFalse(coolRich.shouldReleaseWarmModels)

        val lowRam = PipelineGovernor(telemetry(availRamBytes = 1_100_000_000L, thermalStatus = 0)).evaluate()
        assertFalse(lowRam.allowParallelImportAndPrep)
        assertEquals(2, lowRam.recommendedThreads)
        assertTrue(lowRam.shouldReleaseWarmModels)

        val warm = PipelineGovernor(telemetry(availRamBytes = 4_000_000_000L, thermalStatus = 1)).evaluate()
        assertTrue(warm.allowParallelImportAndPrep)
        assertEquals(2, warm.recommendedThreads)

        val hot = PipelineGovernor(telemetry(availRamBytes = 4_000_000_000L, thermalStatus = 2)).evaluate()
        assertFalse(hot.allowParallelImportAndPrep)
        assertEquals(1, hot.recommendedThreads)
    }

    @Test
    fun pipelineGovernorChargingLookaheadAndLowBatteryPause() {
        val chargingLow =
            PipelineGovernor(telemetry(charging = true, batteryPercent = 12)).evaluate(pauseOnLowBatteryPref = true)
        assertEquals(3600.0, chargingLow.lookaheadSeconds, 1e-6)
        assertFalse(chargingLow.pauseForLowBattery)

        val unpluggedLow =
            PipelineGovernor(telemetry(charging = false, batteryPercent = 15)).evaluate(pauseOnLowBatteryPref = true)
        assertEquals(900.0, unpluggedLow.lookaheadSeconds, 1e-6)
        assertTrue(unpluggedLow.pauseForLowBattery)

        val unpluggedPrefOff =
            PipelineGovernor(telemetry(charging = false, batteryPercent = 15)).evaluate(pauseOnLowBatteryPref = false)
        assertFalse(unpluggedPrefOff.pauseForLowBattery)
    }

    @Test
    fun pairingUriParsesUrlAndHostPortForms() {
        val pin = "a".repeat(64)
        val tok = "0123456789abcdef0123456789abcdef"
        val parsed =
            PairingUri.parse(
                "whisperbook://pair?url=https%3A%2F%2F192.168.1.42%3A8443&spki=$pin&client=pixel9&token=$tok&sync=1"
            )
        assertEquals("https://192.168.1.42:8443", parsed.endpoint)
        assertEquals(pin, parsed.pinSha256)
        assertEquals("pixel9", parsed.clientId)
        assertEquals(tok, parsed.token)
        assertTrue(parsed.syncSupported)

        val hostForm =
            PairingUri.parse("whisperbook://pair?host=studio.local&port=9443&pin=$pin&token=$tok")
        assertEquals("https://studio.local:9443", hostForm.endpoint)
        assertEquals("android-phone", hostForm.clientId)
        assertFalse(hostForm.syncSupported)

        assertThrows(IllegalArgumentException::class.java) {
            PairingUri.parse("https://192.168.1.42:8443/pair")
        }
        assertThrows(IllegalArgumentException::class.java) {
            PairingUri.parse("whisperbook://pair?url=http://192.168.1.42:8443&spki=$pin&token=$tok")
        }
    }

    @Test
    fun syncPayloadEncryptsAndDecryptsWithLocalAesGcm() {
        val payload = JSONObject().put("book_id", "book-1").put("position_ms", 42_500).put("bookmark", "Chapter 3")
        val (ct, nonce) = CompanionClient.encryptSyncPayload("vault-alpha", "correct-horse-battery", payload)
        assertFalse(ct.contains("book-1"))
        val decrypted = CompanionClient.decryptSyncPayload("vault-alpha", "correct-horse-battery", ct, nonce)
        assertEquals("book-1", decrypted.getString("book_id"))
        assertEquals(42_500, decrypted.getInt("position_ms"))
        assertEquals("Chapter 3", decrypted.getString("bookmark"))

        // Wrong passphrase or wrong vault ID (AAD mismatch) must fail authentication.
        assertThrows(Exception::class.java) {
            CompanionClient.decryptSyncPayload("vault-alpha", "wrong-passphrase-123", ct, nonce)
        }
        assertThrows(Exception::class.java) {
            CompanionClient.decryptSyncPayload("vault-beta", "correct-horse-battery", ct, nonce)
        }
    }

    @Test
    fun pluginDiscoveryParsesCapabilitiesAndEnforcesLicenceAcceptance() {
        val caps =
            JSONObject()
                .put("wire_version", "2.1.0")
                .put("adapter_id", "whisperbook-cast-qairt")
                .put("adapter_version", "2.1.0")
                .put(
                    "operations",
                    JSONArray().put(
                        JSONObject()
                            .put("operation_id", "cast.attribute")
                            .put(
                                "profiles",
                                JSONArray().put(
                                    JSONObject()
                                        .put("profile_id", "en-speaker-ranker-v2-htp")
                                        .put(
                                            "licences",
                                            JSONArray().put(
                                                JSONObject()
                                                    .put("id", "qualcomm-qairt")
                                                    .put("name", "Qualcomm QAIRT SDK")
                                                    .put("spdx", "LicenseRef-Qualcomm-QAIRT")
                                                    .put("commercial_use", "restricted")
                                                    .put("acceptance_required", true)
                                            ),
                                        )
                                ),
                            )
                    ),
                )
        val unaccepted =
            PluginDiscovery.parsePlugin(
                packageName = "com.whisperbook.plugin.qairt",
                serviceName = "com.whisperbook.plugin.qairt.ProcessorService",
                label = "Whisperbook QAIRT NPU Plugin",
                signingSha256 = "b".repeat(64),
                signatureTrusted = true,
                capabilities = caps,
                accepted = false,
            )
        assertTrue(unaccepted.needsLicenceAcceptance)
        assertFalse(unaccepted.usable)
        assertEquals(listOf("en-speaker-ranker-v2-htp"), unaccepted.profileIds)

        val accepted = unaccepted.copy(accepted = true)
        assertTrue(accepted.usable)

        // SemVer major-2 compatibility: 2.0.x plugins remain usable on v2.1 Core!
        val v20Plugin = unaccepted.copy(wireVersion = "2.0.0", accepted = true)
        assertTrue(v20Plugin.usable)

        val wrongWire = unaccepted.copy(wireVersion = "1.0.0", accepted = true)
        assertFalse(wrongWire.usable)
        val v3Wire = unaccepted.copy(wireVersion = "3.0.0", accepted = true)
        assertFalse(v3Wire.usable)
    }

    @Test
    fun dereferencedGrantsAvoidMentionClosuresAndRawBooks() {
        fun mkRef(schema: String, hexDigit: String) =
            JSONObject()
                .put("schema_id", schema)
                .put("schema_version", 2)
                .put("sha256", hexDigit.repeat(64))
                .put("byte_length", 128)
                .put("media_type", "application/json")

        assertTrue(DereferencedGrants.isCompatibleWireVersion("2.0.0"))
        assertTrue(DereferencedGrants.isCompatibleWireVersion("2.1.0"))
        assertTrue(DereferencedGrants.isCompatibleWireVersion("2.14.3-rc1"))
        assertFalse(DereferencedGrants.isCompatibleWireVersion("1.9.0"))
        assertFalse(DereferencedGrants.isCompatibleWireVersion("3.0.0"))

        val castRef = mkRef("whisperbook.cast_candidates", "a")
        val libRef = mkRef("whisperbook.voice_library", "b")
        val mention1 = mkRef("whisperbook.mention_set", "c")
        val slice1 = mkRef("whisperbook.chapter_slice", "d")
        val seg1 = mkRef("whisperbook.segmentation", "e")
        val rbRef = mkRef("whisperbook.reading_book", "1")
        val vaRef = mkRef("whisperbook.voice_assignment", "2")
        val scriptRef = mkRef("whisperbook.script", "3")
        val pronRef = mkRef("whisperbook.pronunciation_intents", "4")
        val rrRef = mkRef("whisperbook.render_request", "5")
        val takeRef = mkRef("whisperbook.take", "6")
        val audioRef = mkRef("whisperbook.audio_bytes", "7").put("media_type", "audio/ogg")

        val docs =
            mapOf(
                castRef.getString("sha256") to JSONObject().put("mention_sets", JSONArray().put(mention1)),
                scriptRef.getString("sha256") to
                    JSONObject()
                        .put("reading_book", rbRef)
                        .put("voice_assignment", vaRef)
                        .put("pronunciations", pronRef),
                vaRef.getString("sha256") to JSONObject().put("voice_library", libRef),
                takeRef.getString("sha256") to
                    JSONObject().put("audio", audioRef).put("render_request", rrRef),
                rrRef.getString("sha256") to JSONObject().put("script", scriptRef),
            )
        val loader: (JSONObject) -> JSONObject = { ref -> docs.getValue(ref.getString("sha256")) }
        val neverFallback: () -> List<JSONObject> = { error("should not fall back to closure") }

        // voice.suggest: ONLY [cast_candidates, voice_library], NEVER mention_sets!
        val suggestGrants =
            DereferencedGrants.resolve(
                "voice.suggest",
                JSONObject().put("cast_candidates", castRef).put("voice_library", libRef),
                { error("voice.suggest must not dereference cast_candidates") },
                neverFallback,
            )
        assertEquals(setOf("a".repeat(64), "b".repeat(64)), suggestGrants.map { it.getString("sha256") }.toSet())

        // cast.attribute: direct + cast_candidates.mention_sets
        val attrGrants =
            DereferencedGrants.resolve(
                "cast.attribute",
                JSONObject()
                    .put("chapter_slice", slice1)
                    .put("segmentation", seg1)
                    .put("cast_candidates", castRef),
                loader,
                neverFallback,
            )
        assertEquals(
            setOf("d".repeat(64), "e".repeat(64), "a".repeat(64), "c".repeat(64)),
            attrGrants.map { it.getString("sha256") }.toSet(),
        )

        // voice.render: script + reading_book + voice_assignment + voice_library + pronunciations
        val renderGrants =
            DereferencedGrants.resolve(
                "voice.render",
                JSONObject().put("script", scriptRef).put("utterance_id", "u-0"),
                loader,
                neverFallback,
            )
        assertEquals(
            setOf("3".repeat(64), "1".repeat(64), "2".repeat(64), "b".repeat(64), "4".repeat(64)),
            renderGrants.map { it.getString("sha256") }.toSet(),
        )

        // voice.export: plural scripts + takes + render_request + audio + prepare_set
        val exportGrants =
            DereferencedGrants.resolve(
                "voice.export",
                JSONObject()
                    .put("scripts", JSONArray().put(scriptRef))
                    .put("takes", JSONArray().put(takeRef))
                    .put("format", "m4b"),
                loader,
                neverFallback,
            )
        val exportShas = exportGrants.map { it.getString("sha256") }.toSet()
        for (expected in listOf(scriptRef, rbRef, vaRef, libRef, pronRef, takeRef, rrRef, audioRef)) {
            assertTrue("missing ${expected.getString("schema_id")}", expected.getString("sha256") in exportShas)
        }
    }

    private fun buildSyntheticOggOpus(durationSeconds: Double, preSkip: Int = 312): ByteArray {
        fun oggPage(granule: Long, payload: ByteArray, pageSeq: Int): ByteArray {
            val out = ByteArrayOutputStream()
            val header = ByteBuffer.allocate(27).order(ByteOrder.LITTLE_ENDIAN)
            header.put("OggS".toByteArray(Charsets.US_ASCII))
            header.put(0) // version
            header.put(if (pageSeq == 0) 0x02.toByte() else 0x04.toByte())
            header.putLong(granule)
            header.putInt(1) // serial
            header.putInt(pageSeq)
            header.putInt(0) // crc (not checked by parser)
            header.put(1) // 1 segment
            out.write(header.array())
            out.write(payload.size)
            out.write(payload)
            return out.toByteArray()
        }
        val opusHead = ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("OpusHead".toByteArray(Charsets.US_ASCII))
            put(1) // version
            put(1) // channels
            putShort(preSkip.toShort())
            putInt(24_000) // input rate
            putShort(0) // gain
            put(0) // channel mapping
        }.array()
        val endGranule = preSkip.toLong() + (durationSeconds * 48_000.0).toLong()
        val body = ByteArray(32) { 0x42 }
        return oggPage(0L, opusHead, 0) + oggPage(endGranule, body, 1)
    }

    @Test
    fun audioScreeningAcceptsValidOggOpusAndFlagsImplausibleDuration() {
        val goodOgg = buildSyntheticOggOpus(durationSeconds = 2.0)
        assertTrue(AudioScreening.isOggOpus(goodOgg))
        val (rate, frames) = AudioScreening.parseOggOpusDuration(goodOgg)
        assertEquals(48_000, rate)
        assertEquals(96_000L, frames)
        val ok = AudioScreening.inspect(goodOgg, "Morning light moved across the table.", 1.0)
        assertEquals(2.0, ok.durationSeconds, 0.01)
        assertTrue(ok.flags.isEmpty())

        val tooLongOgg = buildSyntheticOggOpus(durationSeconds = 12.0)
        val bad = AudioScreening.inspect(tooLongOgg, "Hello.", 1.0)
        assertTrue(bad.flags.contains("implausible_duration"))
    }

    @Test
    fun sepiaPaletteMeetsWcagAaAndAaaContrast() {
        val sepia = Palette.Sepia
        assertTrue("Sepia ink contrast >= 7.0", Palette.contrast(sepia.ink, sepia.bg) >= 7.0)
        assertTrue("Sepia text contrast >= 4.5", Palette.contrast(sepia.text, sepia.bg) >= 4.5)
        assertTrue("Sepia soft contrast >= 4.5", Palette.contrast(sepia.soft, sepia.bg) >= 4.5)
        assertTrue("Sepia accent contrast >= 4.5", Palette.contrast(sepia.accent, sepia.bg) >= 4.5)
        assertTrue("Sepia button contrast >= 7.0", Palette.contrast(sepia.buttonInk, sepia.buttonBg) >= 7.0)
    }

    @Test
    fun errorHintsMapsRuntimeErrorsToDirectFixCtas() {
        assertEquals(ErrorHints.FixAction.OPEN_MODELS, ErrorHints.classify("Install offline models to continue.").action)
        assertEquals(ErrorHints.FixAction.OPEN_COMPANION, ErrorHints.classify("Token expired; pair again.").action)
        assertEquals(ErrorHints.FixAction.COMPACT_STORAGE, ErrorHints.classify("Not enough storage space left.").action)
        assertEquals(ErrorHints.FixAction.RETRY, ErrorHints.classify("Preparation interrupted by background limit.").action)
        assertNull(ErrorHints.classify("Unexpected parsing detail.").action)
    }
}
