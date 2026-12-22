package com.whisperbook.modular

/**
 * Capability-driven voice routing (ADR 0024 + ADR 0030).
 *
 * Resolves any voice profile against the active [ModelCatalog] (pure-permissive core packs such as
 * Supertonic 3 or Phonon) and any discovered external plugin APKs ([PluginDiscovery]) instead of
 * hardcoding a static per-engine `when (profileId)` table.
 */
internal sealed interface VoiceTarget {
    data object SystemTts : VoiceTarget

    data class CorePack(val pack: PackManifest) : VoiceTarget

    data class ExternalPlugin(val profileId: String) : VoiceTarget

    data class Unknown(val profileId: String) : VoiceTarget
}

internal object VoiceRouting {
    const val SUPERTONIC_PROFILE = "supertonic3-v2"
    const val PIPER_PLUGIN_PROFILE = "piper-fr-v2"
    const val SYSTEM_TTS_PROFILE = "android-system-tts-v2"
    const val ADAPTER_VERSION = "2.1.0"
    const val CORE_VOICE_ADAPTER_VERSION = "2.2.2"

    fun defaultAdapterVersion(module: String): String =
        if (module == "voice") CORE_VOICE_ADAPTER_VERSION else ADAPTER_VERSION

    fun moduleForLanguage(language: String): String =
        when (language) {
            "en", "fr" -> "voice"
            else -> error("Narration supports English and French only.")
        }

    /**
     * Resolves a book's pinned voice [profileId] against [catalog] and [pluginProfileIds].
     * Any new core catalog voice pack (e.g. Phonon) or external plugin APK works with zero
     * hardcoded routing changes.
     */
    fun resolveProfile(
        profileId: String,
        catalog: ModelCatalog,
        pluginProfileIds: Set<String> = emptySet(),
    ): VoiceTarget {
        if (profileId == SYSTEM_TTS_PROFILE) return VoiceTarget.SystemTts
        catalog.findByProfileId(profileId)?.takeIf { it.isVoice }?.let {
            return VoiceTarget.CorePack(it)
        }
        if (profileId == PIPER_PLUGIN_PROFILE || profileId in pluginProfileIds) {
            return VoiceTarget.ExternalPlugin(profileId)
        }
        return VoiceTarget.Unknown(profileId)
    }

    /**
     * Legacy helper kept for callers that pass only [profileId]; prefer [resolveProfile] when a
     * [ModelCatalog] is available.
     */
    fun moduleForProfile(
        profileId: String,
        catalog: ModelCatalog? = null,
        pluginProfileIds: Set<String> = emptySet(),
    ): String? {
        if (catalog != null) {
            return when (val target = resolveProfile(profileId, catalog, pluginProfileIds)) {
                VoiceTarget.SystemTts -> null
                is VoiceTarget.CorePack -> target.pack.packId
                is VoiceTarget.ExternalPlugin ->
                    if (target.profileId == PIPER_PLUGIN_PROFILE) "voice-plugin-piper"
                    else "voice-plugin:${target.profileId}"
                is VoiceTarget.Unknown ->
                    error("This book’s narration profile ($profileId) requires a newer app or plugin.")
            }
        }
        return when (profileId) {
            SUPERTONIC_PROFILE -> "voice"
            PIPER_PLUGIN_PROFILE -> "voice-plugin-piper"
            SYSTEM_TTS_PROFILE -> null
            else -> error("This book’s narration profile ($profileId) requires a newer app or plugin.")
        }
    }

    fun legacyFrenchWarning(language: String, profileId: String): String? = null
}
