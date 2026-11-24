package com.whisperbook.modular

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PassagePlaceTest {
    @Test
    fun a_moved_passage_starts_again_from_its_first_step_with_a_new_place() = runBlocking {
        val steps = mutableListOf<String>()
        val places = mutableListOf<PassagePlace>()
        val moved = mutableListOf<PassageMoved>()
        val result =
            PassagePlace.voiced(onMoved = { moved += it }) { place ->
                places += place
                steps += "prepare"
                if (places.size == 1) {
                    place.madeAt = Where.REMOTE
                    steps += "synthesize"
                    throw PassageMoved(Where.REMOTE, Where.LOCAL)
                }
                // Not tried again where it just failed: the restart runs where the passage moved.
                assertEquals(Where.LOCAL, place.madeAt)
                steps += "synthesize"
                "take"
            }
        assertEquals("take", result)
        assertEquals(listOf("prepare", "synthesize", "prepare", "synthesize"), steps)
        assertEquals(2, places.size)
        assertNotSame(places[0], places[1])
        assertEquals(1, moved.size)
        assertEquals(Where.REMOTE, moved[0].madeAt)
        assertEquals(Where.LOCAL, moved[0].now)
    }

    @Test
    fun a_passage_that_keeps_moving_stops_after_two_restarts() = runBlocking {
        var tries = 0
        val failure =
            runCatching {
                    PassagePlace.voiced<String> {
                        tries++
                        throw PassageMoved(Where.REMOTE, Where.LOCAL)
                    }
                }
                .exceptionOrNull()
        assertEquals(1 + PassagePlace.MAX_RESTARTS, tries)
        assertTrue(failure is IllegalStateException)
        assertFalse("not a move any more", failure is PassageMoved)
        assertTrue(failure!!.cause is PassageMoved)
    }

    @Test
    fun a_held_render_request_is_voiced_as_it_is_when_accepted() {
        val calls = mutableListOf<String>()
        val (ref, take) =
            PassagePlace.voiceHeld(
                PassagePlace(),
                "held",
                prepare = { calls += "prepare"; "made" },
                synthesize = { r, _ -> calls += "synthesize $r"; "take of $r" },
            )
        assertEquals("held", ref)
        assertEquals("take of held", take)
        assertEquals(listOf("synthesize held"), calls)
    }

    @Test
    fun a_held_render_request_another_voice_made_is_prepared_again_where_it_is_voiced() {
        // Review of F-P1: a render request the Conductor already holds, made by the server's Voice
        // before a switch, is refused by this phone's; preparing it again here voices the passage.
        val calls = mutableListOf<String>()
        val place = PassagePlace()
        val (ref, take) =
            PassagePlace.voiceHeld(
                place,
                "held",
                prepare = { at -> calls += "prepare"; at.madeAt = Where.LOCAL; "made" },
                synthesize = { r, at ->
                    calls += "synthesize $r at ${at.madeAt}"
                    if (r == "held")
                        throw ProcessorFailure("voice", "voice.synthesize", "supertonic3-v1", "invalid_render",
                            "Render does not match frozen script, voice library and current intended normalization")
                    "take of $r"
                },
            )
        assertEquals("made", ref)
        assertEquals("take of made", take)
        assertEquals(listOf("synthesize held at null", "prepare", "synthesize made at LOCAL"), calls)
    }

    @Test
    fun a_held_render_request_failing_otherwise_is_not_prepared_again() {
        var prepared = false
        val failure =
            runCatching {
                    PassagePlace.voiceHeld(
                        PassagePlace(),
                        "held",
                        prepare = { prepared = true; "made" },
                        synthesize = { _, _ -> throw ProcessorFailure("voice", "voice.synthesize", "p", "limit_exceeded", "too long") },
                    )
                }
                .exceptionOrNull()
        assertTrue(failure is ProcessorFailure)
        assertFalse(prepared)
    }

    @Test
    fun a_held_render_request_passes_a_move_and_a_second_refusal_on() {
        val moved =
            runCatching {
                    PassagePlace.voiceHeld(PassagePlace(), "held", prepare = { "made" },
                        synthesize = { _, _ -> throw PassageMoved(Where.REMOTE, Where.LOCAL) })
                }
                .exceptionOrNull()
        assertTrue("$moved", moved is PassageMoved)
        val refusedTwice =
            runCatching {
                    PassagePlace.voiceHeld(PassagePlace(), "held", prepare = { "made" },
                        synthesize = { r, _ ->
                            throw ProcessorFailure("voice", "voice.synthesize", "p", "invalid_render", "refused $r")
                        })
                }
                .exceptionOrNull()
        assertTrue(refusedTwice is ProcessorFailure)
        assertTrue("the second refusal is the made one's", refusedTwice!!.message!!.contains("refused made"))
    }

    @Test
    fun other_failures_are_not_restarts() = runBlocking {
        var tries = 0
        val failure =
            runCatching {
                    PassagePlace.voiced<String> {
                        tries++
                        error("audio_quality: mostly silent")
                    }
                }
                .exceptionOrNull()
        assertEquals(1, tries)
        assertEquals("audio_quality: mostly silent", failure?.message)
    }
}
