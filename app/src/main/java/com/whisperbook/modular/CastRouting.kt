package com.whisperbook.modular

/**
 * Which Cast pack attributes speakers in a new import. Existing books keep the profile they were
 * imported with. Cast never switches paths itself: the app chooses here, once per import.
 */
internal object CastRouting {
    /** Qwen3 4B: English and French, experimental. */
    const val QWEN = "cast"
    /** The English speaker ranker on the CPU (profile en-speaker-ranker-v1). */
    const val RANKER = "cast-ranker"
    /**
     * The same ranker with its encoder on the Hexagon v73 NPU (profile en-speaker-ranker-v1-htp).
     */
    const val RANKER_NPU = "cast-ranker-npu"
    /**
     * The same ranker with its encoder in fp16 on the Adreno GPU (profile en-speaker-ranker-v1-gpu).
     */
    const val RANKER_GPU = "cast-ranker-gpu"
    val MODULES = listOf(QWEN, RANKER, RANKER_NPU, RANKER_GPU)

    const val NPU_PROFILE = "en-speaker-ranker-v1-htp"
    const val GPU_PROFILE = "en-speaker-ranker-v1-gpu"

    /**
     * SoCs whose NPU ran the NPU pack's context binaries, as measured: they are built for the v73
     * HTP and QAIRT 2.44. Others are added when measured.
     */
    val NPU_SOCS = setOf("SM8735")

    fun npuDevice(socModel: String?): Boolean = socModel in NPU_SOCS

    /**
     * Qualcomm SoCs, whose Adreno GPU QNN's GPU backend drives with the GPU pack's one DLC, without
     * a per-chip build. Measured on SM8735 only; Cast refuses with a typed error if the GPU cannot
     * load it.
     */
    fun gpuDevice(socManufacturer: String?): Boolean = socManufacturer == "QTI"

    /**
     * The SoC's name: [socModel] (`Build.SOC_MODEL`, from Android 12) when it is set, else the board
     * name upper-cased: "SDM845" on a OnePlus 6T (Android 11). Null when neither names one.
     */
    fun socModel(socModel: String?, board: String?): String? =
        socModel?.takeIf { it.isNotBlank() }
            ?: board?.takeIf { it.isNotBlank() && it != "unknown" }?.uppercase(java.util.Locale.ROOT)

    /**
     * The SoC's maker: [socManufacturer] (`Build.SOC_MANUFACTURER`, from Android 12) when it is set,
     * else "QTI" when the hardware name is Qualcomm's ("qcom", Android 9–11 Snapdragon phones).
     */
    fun socMaker(socManufacturer: String?, hardware: String?): String? =
        socManufacturer?.takeIf { it.isNotBlank() } ?: if (hardware == "qcom") "QTI" else null

    /** This phone's SoC name ([socModel]). */
    fun deviceSoc(): String? =
        socModel(
            if (android.os.Build.VERSION.SDK_INT >= 31) android.os.Build.SOC_MODEL else null,
            android.os.Build.BOARD,
        )

    /** This phone's SoC maker, "QTI" for Qualcomm ([socMaker]). */
    fun deviceSocManufacturer(): String? =
        socMaker(
            if (android.os.Build.VERSION.SDK_INT >= 31) android.os.Build.SOC_MANUFACTURER else null,
            android.os.Build.HARDWARE,
        )

    /**
     * The module for a new book in [language], or null for Cast's rules. English books use the
     * first installed of the ranker packs that are on and run on this device, in the order NPU,
     * GPU, CPU; when none of them is installed, the last one that is on, so the import asks for the
     * pack that runs most widely. A pack that is on but missing thus falls back to the next one that
     * is on. Then every book can use Qwen.
     */
    fun module(
        language: String,
        selected: (String) -> Boolean,
        installed: (String) -> Boolean,
        npuDevice: Boolean,
        gpuDevice: Boolean,
    ): String? {
        if (language == "en") {
            val rankers =
                listOfNotNull(
                        RANKER_NPU.takeIf { npuDevice },
                        RANKER_GPU.takeIf { gpuDevice },
                        RANKER,
                    )
                    .filter(selected)
            if (rankers.isNotEmpty()) return rankers.firstOrNull(installed) ?: rankers.last()
        }
        return if (selected(QWEN)) QWEN else null
    }

    /** The pack a book's pinned Cast profile needs, or null for the rules. */
    fun moduleForProfile(profileId: String): String? =
        when (profileId) {
            "neural-qwen3-4b-instruct-q4-v3" -> QWEN
            "en-speaker-ranker-v1" -> RANKER
            NPU_PROFILE -> RANKER_NPU
            GPU_PROFILE -> RANKER_GPU
            "default" -> null
            else -> error("This book’s character profile requires a newer app.")
        }

    /**
     * `ADSP_LIBRARY_PATH` for the import process: the app's own libraries first, where the DSP
     * finds `libQnnHtpV73Skel.so`, then the vendor's DSP folders, as QAIRT documents.
     */
    fun adspLibraryPath(nativeLibraryDir: String): String =
        listOf(
                nativeLibraryDir,
                "/vendor/dsp/cdsp",
                "/vendor/lib/rfsa/adsp",
                "/system/lib/rfsa/adsp",
                "/dsp",
            )
            .joinToString(";")
}
