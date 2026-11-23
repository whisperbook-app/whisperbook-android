package com.whisperbook.modular.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceNamesTest {
    @Test
    fun everySupertonicPresetHasItsOwnName() {
        val names = (0..9).map { VoiceNames.of("Supertonic 3", it.toString(), null)!!.name }
        assertEquals(10, names.toSet().size)
    }

    @Test
    fun theRecordedLabelDecidesTheVoiceAndItsGender() {
        assertEquals(VoiceNames.Gender.Female, VoiceNames.of("Supertonic 3", "0", "Supertonic F1")!!.gender)
        assertEquals(VoiceNames.Gender.Female, VoiceNames.of("Supertonic 3", "4", "Supertonic F5")!!.gender)
        assertEquals(VoiceNames.Gender.Male, VoiceNames.of("Supertonic 3", "5", "Supertonic M1")!!.gender)
        assertEquals(VoiceNames.Gender.Male, VoiceNames.of("Supertonic 3", "9", "Supertonic M5")!!.gender)
        // The label wins over the preset id when both are recorded.
        assertEquals(
            VoiceNames.of("Supertonic 3", "5", null),
            VoiceNames.of("Supertonic 3", "0", "Supertonic M1"),
        )
    }

    @Test
    fun theStorytellersDefaultVoiceIsAFemaleVoice() {
        // Preset 0 is what a new book's storyteller gets; measured at 190 Hz on the phone.
        val storyteller = VoiceNames.of("Supertonic 3", "0", "Supertonic F1")!!
        assertEquals("Claire", storyteller.name)
        assertEquals(VoiceNames.Gender.Female, storyteller.gender)
    }

    @Test
    fun noPaceIsClaimedWhereTooLittleWasMeasured() {
        assertNull(VoiceNames.of("Supertonic 3", "3", "Supertonic F4")!!.pace)
        assertNull(VoiceNames.of("Supertonic 3", "7", "Supertonic M3")!!.pace)
    }

    @Test
    fun piperVoicesKeepTheirOwnNamesWithoutTheEngineAndClaimNoGender() {
        val siwis = VoiceNames.of("Piper", "siwis", "Piper Siwis")!!
        assertEquals("Siwis", siwis.name)
        assertNull(siwis.gender)
    }

    @Test
    fun aSystemVoiceIsLeftAsRecorded() {
        assertNull(VoiceNames.of("Android system", "en-us-x-sfg-local", "English (United States)"))
    }
}
