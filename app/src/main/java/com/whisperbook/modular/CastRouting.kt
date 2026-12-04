package com.whisperbook.modular

/**
 * Which Cast pack attributes speakers in a new import (Contracts v2.0 + ADR 0024).
 *
 * Core APK includes permissive CPU packs (`cast-ranker` Ettin 150M ONNX and `cast` Qwen3 4B GGUF).
 * Optional proprietary QAIRT HTP/GPU acceleration is provided by an external plugin APK discovered
 * through [PluginDiscovery].
 */
internal object CastRouting {
    /** Qwen3 4B: English and French, Apache-2.0. */
    const val QWEN = "cast"
    /** The English speaker ranker on CPU (profile en-speaker-ranker-v2, MIT). */
    const val RANKER = "cast-ranker"
    /** Optional external plugin APK profile: Hexagon v73 NPU (`en-speaker-ranker-v2-htp`). */
    const val RANKER_NPU = "cast-ranker-npu"
    /** Optional external plugin APK profile: Adreno GPU (`en-speaker-ranker-v2-gpu`). */
    const val RANKER_GPU = "cast-ranker-gpu"

    /** Core APK bundled Cast catalogs (100% permissive MIT/Apache-2.0). */
    val MODULES = listOf(QWEN, RANKER)

    const val RULES_PROFILE = "rules-en-fr-v2"
    const val RANKER_PROFILE = "en-speaker-ranker-v2"
    const val NPU_PROFILE = "en-speaker-ranker-v2-htp"
    const val GPU_PROFILE = "en-speaker-ranker-v2-gpu"
    const val QWEN_PROFILE = "neural-qwen3-4b-instruct-q4-v3"

    val NPU_SOCS = setOf("SM8735")

    fun npuDevice(socModel: String?): Boolean = socModel in NPU_SOCS

    fun gpuDevice(socManufacturer: String?): Boolean = socManufacturer == "QTI"

    fun socModel(socModel: String?, board: String?): String? =
        socModel?.takeIf { it.isNotBlank() }
            ?: board?.takeIf { it.isNotBlank() && it != "unknown" }?.uppercase(java.util.Locale.ROOT)

    fun socMaker(socManufacturer: String?, hardware: String?): String? =
        socManufacturer?.takeIf { it.isNotBlank() } ?: if (hardware == "qcom") "QTI" else null

    fun deviceSoc(): String? =
        socModel(
            if (android.os.Build.VERSION.SDK_INT >= 31) android.os.Build.SOC_MODEL else null,
            android.os.Build.BOARD,
        )

    fun deviceSocManufacturer(): String? =
        socMaker(
            if (android.os.Build.VERSION.SDK_INT >= 31) android.os.Build.SOC_MANUFACTURER else null,
            android.os.Build.HARDWARE,
        )

    fun module(
        language: String,
        selected: (String) -> Boolean,
        installed: (String) -> Boolean,
        npuDevice: Boolean,
        gpuDevice: Boolean,
    ): String? {
        if (language == "en" && selected(RANKER)) return RANKER
        return if (selected(QWEN)) QWEN else null
    }

    /** The pack a book's pinned Cast profile needs, or null for rules / external plugins. */
    fun moduleForProfile(profileId: String): String? =
        when (profileId) {
            QWEN_PROFILE -> QWEN
            RANKER_PROFILE -> RANKER
            NPU_PROFILE -> RANKER_NPU
            GPU_PROFILE -> RANKER_GPU
            "default", RULES_PROFILE -> null
            else -> error("This book’s character profile ($profileId) requires a newer app or plugin.")
        }
}
