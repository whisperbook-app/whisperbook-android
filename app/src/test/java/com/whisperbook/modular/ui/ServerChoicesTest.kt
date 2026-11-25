package com.whisperbook.modular.ui

import com.whisperbook.modular.RemoteImport
import com.whisperbook.modular.Stage
import com.whisperbook.modular.StageRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerChoicesTest {
    private val route = StageRoute(setOf(Stage.CAST, Stage.VOICE), "p")
    private val offer = RemoteImport.Offer("nas.local", route)

    @Test
    fun a_route_already_chosen_is_shown_while_the_offer_loads() {
        val choice = ServerChoices.choice(route, null, "nas.local")!!
        assertTrue(choice.chosen)
        assertEquals("nas.local", choice.server)
        assertTrue(choice.cast && choice.voice)
    }

    @Test
    fun an_offer_not_yet_tapped_is_shown_off() {
        assertFalse(ServerChoices.choice(null, offer, null)!!.chosen)
        assertNull(ServerChoices.choice(null, null, null))
    }

    @Test
    fun a_chosen_route_the_server_no_longer_offers_is_dropped_once_it_answered() {
        assertFalse(ServerChoices.stale(route, ServerChoices.Asked(false, null)))
        assertFalse(ServerChoices.stale(route, ServerChoices.Asked(true, offer)))
        assertTrue(ServerChoices.stale(route, ServerChoices.Asked(true, null)))
        assertTrue(
            ServerChoices.stale(
                route,
                ServerChoices.Asked(
                    true,
                    RemoteImport.Offer("nas.local", StageRoute(setOf(Stage.CAST), "p")),
                ),
            )
        )
        assertFalse(ServerChoices.stale(null, ServerChoices.Asked(true, null)))
    }

    @Test
    fun a_route_with_voice_declined_is_still_offered() {
        val castOnly = StageRoute(setOf(Stage.CAST), "p")
        assertFalse(ServerChoices.stale(castOnly, ServerChoices.Asked(true, offer)))
        assertTrue(ServerChoices.stale(StageRoute(setOf(Stage.CAST), "other"), ServerChoices.Asked(true, offer)))
    }

    @Test
    fun a_chosen_route_stays_when_the_phone_holds_the_packs() {
        // The server holds Cast and Voice; this phone runs both itself, so the import needs neither.
        val held = RemoteImport.Offer("nas.local", route, needed = emptySet())
        assertFalse(ServerChoices.stale(route, ServerChoices.Asked(true, held)))
        // "Add a story" offers nothing of its own, but shows the route chosen in the panel.
        assertNull(ServerChoices.choice(null, held.forImport(), "nas.local"))
        val shown = ServerChoices.choice(route, held.forImport(), "nas.local")!!
        assertTrue(shown.chosen && shown.cast && shown.voice)
    }

    @Test
    fun copies_left_on_the_server_are_counted_for_the_listener() {
        assertEquals(
            "1 deleted story still has its copy on nas.local, which could not be told to delete it. Once you disconnect, this phone cannot delete it.",
            ServerChoices.copiesLeft(1, "nas.local"),
        )
        assertEquals(
            "3 deleted stories still have their copies on nas.local, which could not be told to delete them. Once you disconnect, this phone cannot delete them.",
            ServerChoices.copiesLeft(3, "nas.local"),
        )
        assertTrue(
            ServerChoices.copiesLeft(2, "nas.local", replacing = true)
                .endsWith("Once you pair as another device or with another server, this phone cannot delete them.")
        )
    }

    @Test
    fun the_licence_link_reads_as_reading_and_says_where_acceptance_happens() {
        // F-P2 (phone run 2026-11-24): "Supertonic 3 licence" was taken for the acceptance; reading
        // it accepted nothing and the switch stayed off.
        assertEquals("Read the Supertonic 3 licence", ServerChoices.LICENCE_LINK)
        assertEquals(
            "Reading it accepts nothing. The switch asks you to accept its use restrictions first.",
            ServerChoices.licenceNote("nas.local", accepted = false),
        )
        assertEquals(
            "You accepted its use restrictions for nas.local.",
            ServerChoices.licenceNote("nas.local", accepted = true),
        )
    }

    @Test
    fun a_routed_story_never_says_on_this_device() {
        assertEquals(StoryPlace.DEVICE, StoryPlace.of(StageRoute.LOCAL))
        assertEquals(StoryPlace.VOICES_ON_SERVER, StoryPlace.of(route))
        assertEquals(StoryPlace.VOICES_ON_SERVER, StoryPlace.of(StageRoute(setOf(Stage.VOICE), "p")))
        assertEquals(StoryPlace.CHARACTERS_ON_SERVER, StoryPlace.of(StageRoute(setOf(Stage.CAST), "p")))
    }

    @Test
    fun a_server_that_keeps_no_book_state_is_said_to_hold_the_text_only_while_preparing() {
        // ADR 0021: Companion 0.3.0 and later delete a story's text once its jobs are collected.
        assertTrue(ServerChoices.choice(route, null, "nas.local")!!.keepsCopy)
        assertFalse(ServerChoices.choice(route, null, "nas.local", keepsCopy = false)!!.keepsCopy)
        assertFalse(ServerChoices.choice(null, offer, null, keepsCopy = false)!!.keepsCopy)
    }
}
