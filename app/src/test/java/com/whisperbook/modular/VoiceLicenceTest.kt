package com.whisperbook.modular

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceLicenceTest {
    private val hash = "a".repeat(64)
    private val both = StageRoute(setOf(Stage.CAST, Stage.VOICE), "p1")
    private val voiceOnly = StageRoute(setOf(Stage.VOICE), "p1")
    private val castOnly = StageRoute(setOf(Stage.CAST), "p1")

    @Test
    fun voice_route_needs_accepted_licence() {
        assertTrue(VoiceLicence.needsAcceptance(both, "p1", hash, emptySet()))
        assertTrue(VoiceLicence.needsAcceptance(voiceOnly, "p1", hash, emptySet()))
        assertFalse(VoiceLicence.needsAcceptance(both, "p1", hash, setOf("p1" to hash)))
        // another pairing, or another licence text, asks again
        assertTrue(VoiceLicence.needsAcceptance(both, "p1", hash, setOf("p2" to hash)))
        assertTrue(VoiceLicence.needsAcceptance(both, "p1", hash, setOf("p1" to "b".repeat(64))))
    }

    @Test
    fun a_route_without_voice_never_asks() {
        assertFalse(VoiceLicence.needsAcceptance(castOnly, "p1", hash, emptySet()))
        assertFalse(VoiceLicence.needsAcceptance(null, "p1", hash, emptySet()))
        assertFalse(VoiceLicence.needsAcceptance(StageRoute.LOCAL, "p1", hash, emptySet()))
    }

    @Test
    fun declining_keeps_voice_local_and_cast_possible() {
        assertEquals(castOnly, VoiceLicence.withoutVoice(both))
        assertNull(VoiceLicence.withoutVoice(voiceOnly))
        assertEquals(castOnly, VoiceLicence.withoutVoice(castOnly))
    }

    @Test
    fun attachment_a_is_the_restrictions_section_verbatim() {
        val text = "terms\nEND OF TERMS AND CONDITIONS\n\nAttachment A\n\nUse Restrictions\n\n(a) x\n(b) y\n"
        assertEquals("Attachment A\n\nUse Restrictions\n\n(a) x\n(b) y\n", VoiceLicence.attachmentA(text))
        // a mention of Attachment A inside the terms is not the heading
        val mention = "5. The restrictions in Attachment A apply.\nAttachment A\nUse Restrictions\n(a) z"
        assertEquals("Attachment A\nUse Restrictions\n(a) z", VoiceLicence.attachmentA(mention))
    }
}
