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
    val MODULES = listOf(QWEN, RANKER, RANKER_NPU)

    const val NPU_PROFILE = "en-speaker-ranker-v1-htp"

    /**
     * SoCs whose NPU ran the NPU pack's context binaries, as measured: they are built for the v73
     * HTP and QAIRT 2.44. Others are added when measured.
     */
    val NPU_SOCS = setOf("SM8735")

    fun npuDevice(socModel: String?): Boolean = socModel in NPU_SOCS

    /** `Build.SOC_MODEL`, which exists from Android 12; null before. */
    fun deviceSoc(): String? =
        if (android.os.Build.VERSION.SDK_INT >= 31) android.os.Build.SOC_MODEL else null

    /**
     * The module for a new book in [language], or null for Cast's rules. English books use the NPU
     * ranker when it is on, installed and the device is measured; else the CPU ranker when it is on
     * (an NPU pack that is on but missing falls back to it); then every book can use Qwen. A switch
     * that is on with no alternative still names its pack, so the import asks for it.
     */
    fun module(
        language: String,
        selected: (String) -> Boolean,
        installed: (String) -> Boolean,
        npuDevice: Boolean,
    ): String? =
        when {
            language == "en" &&
                npuDevice &&
                selected(RANKER_NPU) &&
                (installed(RANKER_NPU) || !selected(RANKER)) -> RANKER_NPU
            language == "en" && selected(RANKER) -> RANKER
            selected(QWEN) -> QWEN
            else -> null
        }

    /** The pack a book's pinned Cast profile needs, or null for the rules. */
    fun moduleForProfile(profileId: String): String? =
        when (profileId) {
            "neural-qwen3-4b-instruct-q4-v3" -> QWEN
            "en-speaker-ranker-v1" -> RANKER
            NPU_PROFILE -> RANKER_NPU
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
