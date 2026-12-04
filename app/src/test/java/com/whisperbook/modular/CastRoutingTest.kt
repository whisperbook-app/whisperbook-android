package com.whisperbook.modular

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class CastRoutingTest {
    private fun on(vararg modules: String): (String) -> Boolean = { it in modules }

    private val all: (String) -> Boolean = { true }

    private fun module(
        language: String,
        selected: (String) -> Boolean,
        npuDevice: Boolean,
        installed: (String) -> Boolean = all,
        gpuDevice: Boolean = false,
    ) = CastRouting.module(language, selected, installed, npuDevice, gpuDevice)

    @Test
    fun englishBooksPreferTheCoreCpuRanker() {
        val all = on(CastRouting.QWEN, CastRouting.RANKER)
        assertEquals(CastRouting.RANKER, module("en", all, npuDevice = true))
        assertEquals(CastRouting.RANKER, module("en", all, npuDevice = false))
        assertEquals(CastRouting.QWEN, module("en", on(CastRouting.QWEN), npuDevice = false))
    }

    @Test
    fun qualcommSocsCountAsGpuDevices() {
        assertTrue(CastRouting.gpuDevice("QTI"))
        assertFalse(CastRouting.gpuDevice("Mediatek"))
        assertFalse(CastRouting.gpuDevice(null))
    }

    @Test
    fun frenchBooksNeverUseTheEnglishRanker() {
        val rankers = on(CastRouting.RANKER)
        assertNull(module("fr", rankers, npuDevice = true))
        assertEquals(CastRouting.QWEN, module("fr", on(CastRouting.QWEN, CastRouting.RANKER), true))
    }

    @Test
    fun nothingSelectedUsesTheRules() {
        assertNull(module("en", on(), npuDevice = true))
    }

    @Test
    fun onlyTheMeasuredSocCountsAsAnNpuDevice() {
        assertTrue(CastRouting.npuDevice("SM8735"))
        assertFalse(CastRouting.npuDevice("SM8650"))
        assertFalse(CastRouting.npuDevice(null))
    }

    @Test
    fun aBooksPinnedProfileNamesItsPack() {
        assertEquals(
            CastRouting.QWEN,
            CastRouting.moduleForProfile("neural-qwen3-4b-instruct-q4-v3"),
        )
        assertEquals(CastRouting.RANKER, CastRouting.moduleForProfile("en-speaker-ranker-v2"))
        assertEquals(
            CastRouting.RANKER_NPU,
            CastRouting.moduleForProfile("en-speaker-ranker-v2-htp"),
        )
        assertEquals(
            CastRouting.RANKER_GPU,
            CastRouting.moduleForProfile("en-speaker-ranker-v2-gpu"),
        )
        assertNull(CastRouting.moduleForProfile("default"))
        assertNull(CastRouting.moduleForProfile("rules-en-fr-v2"))
    }

    private fun catalogFile(module: String): File? =
        listOf("src/main/assets/models/$module.json", "app/src/main/assets/models/$module.json")
            .map(::File)
            .firstOrNull { it.isFile }

    private fun catalog(module: String): String =
        catalogFile(module)?.readText() ?: error("Missing catalog for $module")

    private fun field(module: String, name: String): List<String> =
        Regex("\"$name\"\\s*:\\s*\"([^\"]*)\"")
            .findAll(catalog(module))
            .map { it.groupValues[1] }
            .toList()

    private fun shas(module: String) = field(module, "sha256")

    @Test
    fun coreApkShipsOnlyPurePermissiveCatalogs() {
        assertEquals(listOf("voice", "cast", "cast-ranker"), ModelPacks.MODULES)
        assertNull("GPL voice-fr catalog must not be bundled in Core APK", catalogFile("voice-fr"))
        assertNull("Proprietary NPU catalog must not be bundled in Core APK", catalogFile("cast-ranker-npu"))
        assertNull("Proprietary GPU catalog must not be bundled in Core APK", catalogFile("cast-ranker-gpu"))
    }

    /** Cast compares the profile's model assets with its pins in order (v2.0). */
    @Test
    fun rankerCatalogCarriesCastsV2PinsInOrder() {
        val tokenizer = "9fd55248d51d33976b324fc11592e28071da7d41e0e9401dfb7082e30574b7b1"
        assertEquals(listOf("en-speaker-ranker-v2"), field(CastRouting.RANKER, "profile_id"))
        assertEquals(
            listOf("2168a69e5267283c0bea760a79fad98686d74f07542eb4719d4348dbd6062b04", tokenizer),
            shas(CastRouting.RANKER),
        )
    }

    /** Download sources are pinned to one commit of the published model repo, never to a branch. */
    @Test
    fun rankerDownloadsArePinnedToOneHuggingFaceCommit() {
        val pinned =
            Regex(
                "^https://huggingface\\.co/chakibmed/literary-speaker-attribution-ettin-150m/resolve/[0-9a-f]{40}/"
            )
        val cpu = field(CastRouting.RANKER, "url")
        assertEquals(2, cpu.size)
        assertTrue(cpu.all { pinned.containsMatchIn(it) && it.contains("/cpu/") })
    }

    /**
     * A remote book pins its profile from the catalog alone (ModelPacks.pinnedProfile), so every
     * pack file must name a pinned digest and length, and be a model asset the Conductor can take
     * unheld: that is all the phone knows of a pack it does not hold.
     */
    @Test
    fun everyCoreCatalogFileIsAModelAssetWithADigestAndLength() {
        for (module in ModelPacks.MODULES) {
            val text = catalog(module)
            val shas = shas(module)
            assertTrue(module, shas.isNotEmpty())
            assertTrue(shas.all { Regex("[a-f0-9]{64}").matches(it) })
            assertEquals(module, shas.size, field(module, "schema_id").count { it == "whisperbook.model_asset" })
            assertEquals(module, shas.size, Regex("\"byte_length\"\\s*:\\s*\\d+").findAll(text).count())
        }
    }

    @Test
    fun aStageInTheRouteIsPinnedFromTheCatalogOnly() {
        val route = StageRoute(setOf(Stage.CAST, Stage.VOICE), "pairing")
        assertTrue(RemoteProfiles.catalogOnly(route, Stage.CAST))
        assertTrue(RemoteProfiles.catalogOnly(route, Stage.VOICE))
        assertFalse(RemoteProfiles.catalogOnly(route, Stage.DOCUMENT))
        assertFalse(RemoteProfiles.catalogOnly(StageRoute.LOCAL, Stage.VOICE))
        assertFalse(RemoteProfiles.catalogOnly(StageRoute(setOf(Stage.CAST), null), Stage.VOICE))
    }

    @Test
    fun aRemoteVoiceNeedsAConductorThatTakesUnheldModels() {
        assertEquals("conductor.unheld_model_assets.v1", RemoteProfiles.UNHELD_MODELS_FEATURE)
        val voice = StageRoute(setOf(Stage.VOICE), "pairing")
        RemoteProfiles.requireUnheldSupport(voice) { true }
        assertThrows(UnheldModelsUnsupported::class.java) {
            RemoteProfiles.requireUnheldSupport(voice) { false }
        }
        RemoteProfiles.requireUnheldSupport(StageRoute.LOCAL) { error("asked") }
        RemoteProfiles.requireUnheldSupport(StageRoute(setOf(Stage.CAST), null)) { error("asked") }
    }

    /** Android 9–11 have no `Build.SOC_*`: the board and hardware names stand in (the OnePlus 6T). */
    @Test
    fun soc_facts_fall_back_before_android_12() {
        assertEquals("SM8735", CastRouting.socModel("SM8735", "sun"))
        assertEquals("SDM845", CastRouting.socModel(null, "sdm845"))
        assertEquals("SDM845", CastRouting.socModel("", "sdm845"))
        assertNull(CastRouting.socModel(null, null))
        assertNull(CastRouting.socModel(null, "unknown"))

        assertEquals("QTI", CastRouting.socMaker("QTI", "qcom"))
        assertEquals("QTI", CastRouting.socMaker(null, "qcom"))
        assertEquals("Mediatek", CastRouting.socMaker("Mediatek", "mt6789"))
        assertNull(CastRouting.socMaker(null, "mt6789"))

        assertTrue(CastRouting.gpuDevice(CastRouting.socMaker(null, "qcom")))
        assertFalse(CastRouting.npuDevice(CastRouting.socModel(null, "sdm845")))
        assertEquals(RequestKind.Npu, NpuRequest.kind(CastRouting.socMaker(null, "qcom")))
    }
}
