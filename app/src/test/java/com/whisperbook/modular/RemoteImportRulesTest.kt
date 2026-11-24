package com.whisperbook.modular

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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

    @Test
    fun a_phone_that_holds_the_packs_is_offered_what_the_server_holds_in_the_panel() {
        // The owner's phone runs every model itself: the panel still offers the server.
        val offer =
            RemoteImport.offer(
                "nas.local",
                "en",
                "p",
                castLocal = true,
                voiceLocal = true,
                castHeld = true,
                voiceHeld = true,
            )!!
        assertEquals(StageRoute(setOf(Stage.CAST, Stage.VOICE), "p"), offer.route)
        // "Add a story" offers the server only for what this phone cannot run: nothing here.
        assertNull(offer.forImport())
        // French: Cast only, whatever the phone holds.
        assertEquals(
            setOf(Stage.CAST),
            RemoteImport.offer("nas.local", "fr", "p", true, true, castHeld = true, voiceHeld = true)!!
                .route
                .remote,
        )
        // A server that holds nothing is offered nowhere.
        assertNull(RemoteImport.offer("nas.local", "en", "p", true, true, castHeld = false, voiceHeld = false))
    }

    @Test
    fun add_a_story_offers_only_what_this_phone_cannot_run() {
        val offer =
            RemoteImport.offer(
                "nas.local",
                "en",
                "p",
                castLocal = true,
                voiceLocal = false,
                castHeld = true,
                voiceHeld = true,
            )!!
        assertEquals(setOf(Stage.CAST, Stage.VOICE), offer.route.remote)
        assertEquals(StageRoute(setOf(Stage.VOICE), "p"), offer.forImport()!!.route)
        assertEquals("nas.local", offer.forImport()!!.server)
    }

    @Test
    fun only_an_import_with_a_remote_route_owes_a_server_anything() {
        assertFalse(RemoteImport.owesServer(null))
        assertFalse(RemoteImport.owesServer(StageRoute.LOCAL))
        assertTrue(RemoteImport.owesServer(StageRoute(setOf(Stage.CAST), "p")))
    }
}
