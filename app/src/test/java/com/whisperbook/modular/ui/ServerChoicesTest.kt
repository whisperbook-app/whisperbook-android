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
}
