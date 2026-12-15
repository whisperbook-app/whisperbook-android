package com.whisperbook.modular

import org.junit.Assert.*
import org.junit.Test

class VoiceReadingPolicyTest {
    @Test
    fun v2VoiceAlwaysUsesBuiltInEnfrReadingV2() {
        assertEquals("enfr-reading-v2", VoiceReadingPolicy.textNormalization(null, "supertonic3-v2", "2.1.0"))
        assertEquals("enfr-reading-v2", VoiceReadingPolicy.textNormalization("anything", "android-system-tts-v2", "2.1.0"))
    }

    @Test
    fun existingBookNeverGetsANewProfileOrACapabilityLookup() {
        var asked = 0
        assertNull(VoiceReadingPolicy.profileToOpen(mapOf("snapshot" to 1)) { asked++ })
        assertEquals(0, asked)
        assertEquals(
            "fresh",
            VoiceReadingPolicy.profileToOpen(null) {
                asked++
                "fresh"
            },
        )
        assertEquals(1, asked)
    }
}
