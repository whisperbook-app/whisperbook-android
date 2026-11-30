package com.whisperbook.modular

import org.junit.Assert.*
import org.junit.Test

class VoiceRoutingTest {
    @Test
    fun freshDocumentAndVoiceDefaultsDoNotBumpIndependentCastAdapter() {
        // Voice 1.4.0: a take that ends a sentence keeps a sentence's pause after it.
        assertEquals("1.4.0", VoiceRouting.defaultAdapterVersion("voice"))
        assertEquals("1.4.0", VoiceRouting.defaultAdapterVersion("voice-fr"))
        assertEquals("1.0.0", VoiceRouting.defaultAdapterVersion("cast"))
        // Document 1.6.0 is the first that keeps a PDF paragraph whole where a printed line
        // ends a sentence or the next starts with a capital (the page layout decides).
        assertEquals("1.6.0", VoiceRouting.defaultAdapterVersion("document"))
        assertEquals("1.0.0", VoiceRouting.defaultAdapterVersion("conductor"))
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
