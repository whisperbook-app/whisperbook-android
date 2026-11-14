package com.whisperbook.modular

import org.junit.Assert.*
import org.junit.Test

class VoiceRoutingTest {
    @Test
    fun freshVoiceDefaultsDoNotBumpIndependentCastAdapter() {
        assertEquals("1.1.0", VoiceRouting.defaultAdapterVersion("voice"))
        assertEquals("1.1.0", VoiceRouting.defaultAdapterVersion("voice-fr"))
        assertEquals("1.0.0", VoiceRouting.defaultAdapterVersion("cast"))
        assertEquals("1.0.0", VoiceRouting.defaultAdapterVersion("document"))
    }

    @Test
    fun newBookDefaultsAreLanguageSpecific() {
        assertEquals("voice", VoiceRouting.moduleForLanguage("en"))
        assertEquals("voice-fr", VoiceRouting.moduleForLanguage("fr"))
    }

    @Test
    fun pinnedProfilesResolveTheirOwnPackRegardlessOfNewDefaults() {
        assertEquals("voice", VoiceRouting.moduleForProfile("supertonic3-v1"))
        assertEquals("voice-fr", VoiceRouting.moduleForProfile("piper-fr-v1"))
        assertNull(VoiceRouting.moduleForProfile("android-system-tts-v1"))
    }

    @Test
    fun onlyLegacyFrenchSupertonicHasTheKnownQualityWarning() {
        assertNotNull(VoiceRouting.legacyFrenchWarning("fr", "supertonic3-v1"))
        assertNull(VoiceRouting.legacyFrenchWarning("en", "supertonic3-v1"))
        assertNull(VoiceRouting.legacyFrenchWarning("fr", "piper-fr-v1"))
        assertNull(VoiceRouting.legacyFrenchWarning("fr", "android-system-tts-v1"))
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
