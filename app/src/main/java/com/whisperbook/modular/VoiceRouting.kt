package com.whisperbook.modular

/**
 * Contracts v2.0 voice routing defaults (ADR 0024).
 *
 * Core APK ships permissive MIT/OpenRAIL-M Supertonic 3 (`supertonic3-v2`) for both English and
 * French. Optional GPL-3.0 Piper French (`piper-fr-v2`) is discovered dynamically via
 * [PluginDiscovery] when the user installs the separate Piper plugin APK.
 */
internal object VoiceRouting {
    const val SUPERTONIC_PROFILE = "supertonic3-v2"
    const val PIPER_PLUGIN_PROFILE = "piper-fr-v2"
    const val SYSTEM_TTS_PROFILE = "android-system-tts-v2"
    const val ADAPTER_VERSION = "2.1.0"

    fun defaultAdapterVersion(module: String): String = ADAPTER_VERSION

    fun moduleForLanguage(language: String): String =
        when (language) {
            "en", "fr" -> "voice"
            else -> error("Narration supports English and French only.")
        }

    fun moduleForProfile(profileId: String): String? =
        when (profileId) {
            SUPERTONIC_PROFILE -> "voice"
            PIPER_PLUGIN_PROFILE -> "voice-plugin-piper"
            SYSTEM_TTS_PROFILE -> null
            else -> error("This book’s narration profile ($profileId) requires a newer app or plugin.")
        }

    fun legacyFrenchWarning(language: String, profileId: String): String? = null
}
