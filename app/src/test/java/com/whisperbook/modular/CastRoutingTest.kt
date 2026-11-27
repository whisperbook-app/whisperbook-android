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
    fun englishBooksPreferTheNpuRankerOnAMeasuredDevice() {
        val all = on(CastRouting.QWEN, CastRouting.RANKER, CastRouting.RANKER_NPU)
        assertEquals(CastRouting.RANKER_NPU, module("en", all, npuDevice = true))
        assertEquals(CastRouting.RANKER, module("en", all, npuDevice = false))
        assertEquals(
            CastRouting.RANKER_NPU,
            module("en", on(CastRouting.RANKER_NPU), npuDevice = true),
        )
    }

    @Test
    fun theNpuRankerAloneOnAnUnmeasuredDeviceLeavesTheRules() {
        assertNull(module("en", on(CastRouting.RANKER_NPU), npuDevice = false))
        assertEquals(
            CastRouting.QWEN,
            module("en", on(CastRouting.RANKER_NPU, CastRouting.QWEN), false),
        )
    }

    @Test
    fun aMissingNpuPackFallsBackToTheCpuRankerWhenItIsOn() {
        val both = on(CastRouting.RANKER, CastRouting.RANKER_NPU)
        val cpuOnly = on(CastRouting.RANKER)
        assertEquals(CastRouting.RANKER, module("en", both, npuDevice = true, installed = cpuOnly))
        // With no CPU ranker on, the NPU pack is still named, so the import asks for it.
        assertEquals(
            CastRouting.RANKER_NPU,
            module("en", on(CastRouting.RANKER_NPU), npuDevice = true, installed = on()),
        )
    }

    @Test
    fun theGpuRankerComesAfterTheNpuAndBeforeTheCpu() {
        val all = on(CastRouting.RANKER, CastRouting.RANKER_NPU, CastRouting.RANKER_GPU)
        assertEquals(CastRouting.RANKER_NPU, module("en", all, npuDevice = true, gpuDevice = true))
        assertEquals(CastRouting.RANKER_GPU, module("en", all, npuDevice = false, gpuDevice = true))
        assertEquals(CastRouting.RANKER, module("en", all, npuDevice = false, gpuDevice = false))
        // A missing NPU pack falls back to the GPU pack, a missing GPU pack to the CPU one.
        val gpuAndCpu = on(CastRouting.RANKER, CastRouting.RANKER_GPU)
        assertEquals(
            CastRouting.RANKER_GPU,
            module("en", all, npuDevice = true, installed = gpuAndCpu, gpuDevice = true),
        )
        assertEquals(
            CastRouting.RANKER,
            module("en", all, npuDevice = true, installed = on(CastRouting.RANKER), gpuDevice = true),
        )
        // None installed: the last one on, the most widely usable, so the import asks for it.
        assertEquals(
            CastRouting.RANKER,
            module("en", all, npuDevice = true, installed = on(), gpuDevice = true),
        )
        assertEquals(
            CastRouting.RANKER_GPU,
            module("en", on(CastRouting.RANKER_GPU), false, installed = on(), gpuDevice = true),
        )
        // Not a Qualcomm GPU: the GPU pack is skipped.
        assertNull(module("en", on(CastRouting.RANKER_GPU), npuDevice = false, gpuDevice = false))
        assertNull(module("fr", all, npuDevice = true, gpuDevice = true))
    }

    @Test
    fun qualcommSocsCountAsGpuDevices() {
        assertTrue(CastRouting.gpuDevice("QTI"))
        assertFalse(CastRouting.gpuDevice("Mediatek"))
        assertFalse(CastRouting.gpuDevice(null))
    }

    @Test
    fun frenchBooksNeverUseTheEnglishRanker() {
        val rankers = on(CastRouting.RANKER, CastRouting.RANKER_NPU)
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
        assertEquals(CastRouting.RANKER, CastRouting.moduleForProfile("en-speaker-ranker-v1"))
        assertEquals(
            CastRouting.RANKER_NPU,
            CastRouting.moduleForProfile("en-speaker-ranker-v1-htp"),
        )
        assertEquals(
            CastRouting.RANKER_GPU,
            CastRouting.moduleForProfile("en-speaker-ranker-v1-gpu"),
        )
        assertNull(CastRouting.moduleForProfile("default"))
    }

    @Test
    fun theDspSearchPathStartsWithTheAppLibraries() {
        assertEquals(
            "/data/app/x/lib/arm64;/vendor/dsp/cdsp;/vendor/lib/rfsa/adsp;/system/lib/rfsa/adsp;/dsp",
            CastRouting.adspLibraryPath("/data/app/x/lib/arm64"),
        )
    }

    /**
     * The catalog's text: org.json is only a stub in JVM unit tests, so fields are read by pattern.
     */
    private fun catalog(module: String): String =
        listOf("src/main/assets/models/$module.json", "app/src/main/assets/models/$module.json")
            .map(::File)
            .first { it.isFile }
            .readText()

    private fun field(module: String, name: String): List<String> =
        Regex("\"$name\"\\s*:\\s*\"([^\"]*)\"")
            .findAll(catalog(module))
            .map { it.groupValues[1] }
            .toList()

    private fun shas(module: String) = field(module, "sha256")

    /** Cast compares the profile's model assets with its pins in order: these are Cast 1.5.1's. */
    @Test
    fun rankerCatalogsCarryCastsPinsInItsOrder() {
        val tokenizer = "9fd55248d51d33976b324fc11592e28071da7d41e0e9401dfb7082e30574b7b1"
        assertEquals(listOf("en-speaker-ranker-v1"), field(CastRouting.RANKER, "profile_id"))
        assertEquals(
            listOf("2168a69e5267283c0bea760a79fad98686d74f07542eb4719d4348dbd6062b04", tokenizer),
            shas(CastRouting.RANKER),
        )
        assertEquals(listOf(CastRouting.NPU_PROFILE), field(CastRouting.RANKER_NPU, "profile_id"))
        assertEquals(
            listOf(
                "e2f5a8a104be6d653bba6e9c9cc629a8b9d6e5f39fccf8a629fe95ca85a0c3fd",
                tokenizer,
                "a727af52b1d3405d5c86bb9edbc6e25ec2e6c368f6908e6b3d71d13283e8c2e3",
                "2a3da5b03931c97120fe331c0d027f860a35a5a8538e3dc7b10d927931d96a20",
                "41d04d22d3c57cc246caa50bacefcef85c5d6867757531b5b2a5e68dd1084704",
                "3bc9fbe80b7d90e6b2a93deb7104e0ae523042179617a7579c4cf5c0bf47d8f7",
                "984a3b3016ed5df62ce36f879f87553b0086ec736e4a064884230ef4a699bcdc",
                "1bb56258f409f541e04cfe68cd8b266e2ec00ac081a3d180131255f6ca3fc5d4",
                "796af37f695cc4bdf80cbe260c5a92b8c80808b7989bc2c86bc5920f5e697de9",
                "f77f2fc2fca131b5b6fed1a17262e0df7ba00aa6e4eaa243d7c6e2a36773a7f9",
                "baafbff528126e7593ed35ecdcedacef98dfecb95808d9b48b5b292d1351489e",
            ),
            shas(CastRouting.RANKER_NPU),
        )
        assertEquals(listOf(CastRouting.GPU_PROFILE), field(CastRouting.RANKER_GPU, "profile_id"))
        assertEquals(
            listOf(
                "e2f5a8a104be6d653bba6e9c9cc629a8b9d6e5f39fccf8a629fe95ca85a0c3fd",
                tokenizer,
                "831cfb87821c831357028453aa6cfc8930a03a951f1c8e507252fab34500879c",
            ),
            shas(CastRouting.RANKER_GPU),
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
        // The NPU pack's six context binaries are not published, so that pack stays import-only.
        val npu = field(CastRouting.RANKER_NPU, "url")
        assertEquals(5, npu.size)
        assertTrue(npu.all { pinned.containsMatchIn(it) && it.contains("/npu-htp-v73/") })
        // The GPU pack downloads (owner, 2026-11-27): its heads and tokenizer are the NPU pack's, and
        // its DLC was published under MIT in a later commit of the same repo.
        val gpu = field(CastRouting.RANKER_GPU, "url")
        assertEquals(3, gpu.size)
        assertEquals(npu.take(2), gpu.take(2))
        assertTrue(pinned.containsMatchIn(gpu[2]) && gpu[2].endsWith("/gpu-adreno-fp16/encoder.dlc"))
        assertEquals(1, (cpu + npu).map { pinned.find(it)!!.value }.toSet().size)
    }

    @Test
    fun theQairtPinsCoverTheFourLibraries() {
        assertEquals(
            setOf("libQnnHtp.so", "libQnnSystem.so", "libQnnHtpV73Stub.so", "libQnnHtpV73Skel.so"),
            ModelPacks.QAIRT_LIBRARIES.keys,
        )
        assertEquals("2.44.0.260225", ModelPacks.QAIRT_VERSION)
        assertEquals(setOf("libQnnGpu.so", "libQnnSystem.so"), ModelPacks.QAIRT_GPU_LIBRARIES.keys)
        assertEquals("2.52.0.261104", ModelPacks.QAIRT_GPU_VERSION)
        assertEquals(
            "9fa4e72580d73f5c4a46d8f021f68b752d784524c335832edcece6439e22903c",
            ModelPacks.QAIRT_GPU_LIBRARIES["libQnnGpu.so"],
        )
        // One System library for both QNN paths: QAIRT 2.52's (Cast 1.5.1).
        assertEquals(
            "a727710c45e3c8d92e555475c2476a7d68c5470a06103a2a32971632c2b88dff",
            ModelPacks.QAIRT_LIBRARIES["libQnnSystem.so"],
        )
    }

    /**
     * A remote book pins its profile from the catalog alone (ModelPacks.pinnedProfile), so every
     * pack file must name a pinned digest and length, and be a model asset the Conductor can take
     * unheld: that is all the phone knows of a pack it does not hold.
     */
    @Test
    fun everyCatalogFileIsAModelAssetWithADigestAndLength() {
        for (module in listOf("voice", "voice-fr") + CastRouting.MODULES) {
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
        // No route, or Cast alone: no unheld model file is ever named, so nothing is required.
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

        // The 6T: an Adreno phone whose NPU has no pack, so it asks for an NPU model.
        assertTrue(CastRouting.gpuDevice(CastRouting.socMaker(null, "qcom")))
        assertFalse(CastRouting.npuDevice(CastRouting.socModel(null, "sdm845")))
        assertEquals(RequestKind.Npu, NpuRequest.kind(CastRouting.socMaker(null, "qcom")))
    }
}
