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

    @Test
    fun attachment_a_reflows_into_headings_a_lead_and_whole_items() {
        val text =
            "Attachment A\n\nUse Restrictions\n\nYou agree not to use the Model:\n" +
                "(a) In any way that violates any\nlaw or regulation;\n(b) For the purpose of\nharm;\n"
        assertEquals(
            listOf(
                VoiceLicence.Piece.Heading("Attachment A"),
                VoiceLicence.Piece.Heading("Use Restrictions"),
                VoiceLicence.Piece.Lead("You agree not to use the Model:"),
                VoiceLicence.Piece.Item("(a)", "In any way that violates any law or regulation;"),
                VoiceLicence.Piece.Item("(b)", "For the purpose of harm;"),
            ),
            VoiceLicence.pieces(text),
        )
    }

    @Test
    fun reflow_keeps_every_word_of_the_bundled_licence() {
        val licence = java.io.File("src/main/assets/licences/supertonic3-openrail-m.txt").readText()
        val restrictions = VoiceLicence.attachmentA(licence)
        val shown =
            VoiceLicence.pieces(restrictions).joinToString(" ") {
                when (it) {
                    is VoiceLicence.Piece.Heading -> it.text
                    is VoiceLicence.Piece.Lead -> it.text
                    is VoiceLicence.Piece.Item -> it.label + " " + it.text
                }
            }
        assertEquals(restrictions.trim().split(Regex("\\s+")), shown.split(Regex("\\s+")))
        assertEquals(13, VoiceLicence.pieces(restrictions).count { it is VoiceLicence.Piece.Item })
        assertTrue(VoiceLicence.pieces(restrictions).none { it is VoiceLicence.Piece.Item && it.text.length < 12 })
    }

    @Test
    fun the_full_licences_words_survive_pieces() {
        val licence = java.io.File("src/main/assets/licences/supertonic3-openrail-m.txt").readText()
        val joined =
            VoiceLicence.pieces(licence).joinToString(" ") {
                when (it) {
                    is VoiceLicence.Piece.Heading -> it.text
                    is VoiceLicence.Piece.Lead -> it.text
                    is VoiceLicence.Piece.Item -> it.label + " " + it.text
                }
            }
        assertEquals(licence.trim().split(Regex("\\s+")), joined.trim().split(Regex("\\s+")))
    }
}
