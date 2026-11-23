package com.whisperbook.modular

import org.junit.Assert.*
import org.junit.Test

class VoiceGendersTest {
    @Test
    fun supertonicPresetsZeroToFourAreFemaleAndFiveToNineMale() {
        assertEquals((0..4).map { "female" }, (0..4).map { VoiceGenders.supertonic(it.toString()) })
        assertEquals((5..9).map { "male" }, (5..9).map { VoiceGenders.supertonic(it.toString()) })
        assertEquals("unknown", VoiceGenders.supertonic("10"))
        assertEquals("unknown", VoiceGenders.supertonic("siwis"))
    }

    @Test
    fun aSystemVoiceHasAGenderOnlyWhenItsNameSaysSo() {
        assertEquals("female", VoiceGenders.system("en-us-x-sfg#female_1-local"))
        assertEquals("male", VoiceGenders.system("en-us-x-sfg#male_2-local"))
        assertEquals("unknown", VoiceGenders.system("en-us-x-iol-local"))
    }

    @Test
    fun theListenersChoiceWinsThenTheSuggestionThenTheFirstVoice() {
        val voices = (0..9).map { it.toString() }
        // The listener chose preset 2: it stays, whatever Voice suggests.
        assertEquals("2", VoiceGenders.narrator("2", "5", voices))
        // Nobody chose: Voice's suggestion (a male storyteller gets preset 5).
        assertEquals("5", VoiceGenders.narrator(null, "5", voices))
        // No suggestion, or one outside the library: the first voice, as before.
        assertEquals("0", VoiceGenders.narrator(null, null, voices))
        assertEquals("0", VoiceGenders.narrator(null, "gone", voices))
        // A chosen voice that is no longer installed is not replaced silently.
        assertNull(VoiceGenders.narrator("gone", "5", voices))
        assertNull(VoiceGenders.narrator(null, null, emptyList()))
    }

    @Test
    fun genderedCandidatesAreAskedOnlyOfThisAppsOwnCast() {
        assertTrue(VoiceGenders.castRunsLocally("default", offloading = false))
        assertFalse(VoiceGenders.castRunsLocally("default", offloading = true))
        // A local ranker profile never runs on a companion.
        assertTrue(VoiceGenders.castRunsLocally("en-speaker-ranker-v1", offloading = true))
    }

    @Test
    fun aJsonArtifactIsReferencedUnderTheVersionItStates() {
        // 1.5.31 wrote the version-2 library under a version-1 reference, and Voice refused it.
        assertEquals(2, NativeComposition.statedVersion(2))
        assertEquals(1, NativeComposition.statedVersion(1))
        assertEquals(1, NativeComposition.statedVersion(null))
        assertThrows(IllegalArgumentException::class.java) { NativeComposition.statedVersion("2") }
        assertThrows(IllegalArgumentException::class.java) { NativeComposition.statedVersion(0) }
    }
}
