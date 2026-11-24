package com.whisperbook.modular

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

class RemoteImportRulesTest {
    @Test
    fun english_pins_the_ranker_when_the_server_holds_it() {
        assertEquals("cast-ranker", RemoteImport.castModule("en") { true })
    }

    @Test
    fun english_falls_back_to_qwen_and_never_to_a_phone_only_ranker() {
        val asked = mutableListOf<String>()
        val module =
            RemoteImport.castModule("en") {
                asked += it
                it == "cast"
            }
        assertEquals("cast", module)
        assertEquals(listOf("cast-ranker", "cast"), asked)
    }

    @Test
    fun french_never_asks_for_the_english_ranker() {
        val asked = mutableListOf<String>()
        assertEquals(
            "cast",
            RemoteImport.castModule("fr") {
                asked += it
                true
            },
        )
        assertEquals(listOf("cast"), asked)
    }

    @Test
    fun nothing_held_means_the_rules_stay_local() {
        assertNull(RemoteImport.castModule("en") { false })
    }

    @Test
    fun french_route_never_contains_voice() {
        val stages =
            RemoteImport.stages(
                "fr",
                castLocal = false,
                voiceLocal = false,
                castHeld = true,
                voiceHeld = true,
            )
        assertEquals(setOf(Stage.CAST), stages)
        val forced = RemoteImport.route("fr", setOf(Stage.CAST, Stage.VOICE), "p")
        assertFalse(Stage.VOICE in forced!!.remote)
        assertNull(RemoteImport.route("fr", setOf(Stage.VOICE), "p"))
    }

    @Test
    fun a_phone_that_runs_the_models_is_offered_nothing() {
        assertEquals(
            emptySet<Stage>(),
            RemoteImport.stages(
                "en",
                castLocal = true,
                voiceLocal = true,
                castHeld = true,
                voiceHeld = true,
            ),
        )
        assertEquals(
            setOf(Stage.CAST, Stage.VOICE),
            RemoteImport.stages(
                "en",
                castLocal = false,
                voiceLocal = false,
                castHeld = true,
                voiceHeld = true,
            ),
        )
        assertEquals(
            setOf(Stage.VOICE),
            RemoteImport.stages(
                "en",
                castLocal = true,
                voiceLocal = false,
                castHeld = true,
                voiceHeld = true,
            ),
        )
    }
}
