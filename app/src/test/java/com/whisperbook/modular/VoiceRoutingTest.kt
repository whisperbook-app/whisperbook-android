package com.whisperbook.modular

import org.junit.Assert.*
import org.junit.Test

class VoiceRoutingTest {
    @Test
    fun coreVoiceUsesThePhononCapableVoiceAdapter() {
        assertEquals("2.2.2", VoiceRouting.CORE_VOICE_ADAPTER_VERSION)
        assertEquals("2.2.2", VoiceRouting.defaultAdapterVersion("voice"))
        assertEquals("2.1.0", VoiceRouting.defaultAdapterVersion("cast"))
        assertEquals("2.1.0", VoiceRouting.defaultAdapterVersion("document"))
        assertEquals("2.1.0", VoiceRouting.defaultAdapterVersion("conductor"))
    }

    @Test
    fun newBookDefaultsUseCoreSupertonic3ForEnAndFr() {
        assertEquals("voice", VoiceRouting.moduleForLanguage("en"))
        assertEquals("voice", VoiceRouting.moduleForLanguage("fr"))
    }

    @Test
    fun pinnedProfilesResolveTheirOwnPackRegardlessOfNewDefaults() {
        assertEquals("voice", VoiceRouting.moduleForProfile("supertonic3-v2"))
        assertEquals("voice-plugin-piper", VoiceRouting.moduleForProfile("piper-fr-v2"))
        assertNull(VoiceRouting.moduleForProfile("android-system-tts-v2"))
    }

    @Test
    fun noLegacyFrenchWarningInV2() {
        assertNull(VoiceRouting.legacyFrenchWarning("fr", "supertonic3-v2"))
        assertNull(VoiceRouting.legacyFrenchWarning("en", "supertonic3-v2"))
        assertNull(VoiceRouting.legacyFrenchWarning("fr", "android-system-tts-v2"))
    }

    @Test(expected = IllegalStateException::class)
    fun unsupportedLanguageCannotSilentlyUseAnotherVoice() {
        VoiceRouting.moduleForLanguage("es")
    }

    @Test(expected = IllegalStateException::class)
    fun unknownPinnedProfileCannotFallBackToSystemSpeech() {
        VoiceRouting.moduleForProfile("unrecognized-future-profile")
    }
}
