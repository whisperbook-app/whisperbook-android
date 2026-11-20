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
    ) = CastRouting.module(language, selected, installed, npuDevice)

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

    /** Cast compares the profile's model assets with its pins in order: these are Cast 1.4.0's. */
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
        assertEquals(1, (cpu + npu).map { pinned.find(it)!!.value }.toSet().size)
    }

    @Test
    fun theQairtPinsCoverTheFourLibraries() {
        assertEquals(
            setOf("libQnnHtp.so", "libQnnSystem.so", "libQnnHtpV73Stub.so", "libQnnHtpV73Skel.so"),
            ModelPacks.QAIRT_LIBRARIES.keys,
        )
        assertEquals("2.44.0.260225", ModelPacks.QAIRT_VERSION)
        // One System library for both QNN paths: QAIRT 2.52's (Cast 1.5.1).
        assertEquals(
            "a727710c45e3c8d92e555475c2476a7d68c5470a06103a2a32971632c2b88dff",
            ModelPacks.QAIRT_LIBRARIES["libQnnSystem.so"],
        )
    }
}
