package com.whisperbook.modular

import org.junit.Assert.*
import org.junit.Test

class StageRoutingTest {
    private val remoteRoute = StageRoute(setOf(Stage.CAST, Stage.VOICE), "pairing")

    @Test
    fun where_table() {
        var rows = 0
        for (stage in Stage.values()) for (remote in listOf(false, true)) for (reachable in
            listOf(false, true)) for (holds in listOf(false, true)) {
            val route = if (remote) StageRoute(setOf(stage), "p") else StageRoute.LOCAL
            // ADR 0021 (Q7): a routed stage runs on its server or waits for it; it never moves to
            // the phone on its own, even when the phone could run it.
            val expected =
                when {
                    !remote -> Where.LOCAL
                    reachable && holds -> Where.REMOTE
                    else -> Where.WAIT
                }
            assertEquals(
                "$stage remote=$remote reachable=$reachable holds=$holds",
                expected,
                StageRouting.where(stage, route, reachable, holds),
            )
            rows++
        }
        assertEquals(24, rows)
        // A stage outside the route is always LOCAL.
        assertEquals(Where.LOCAL, StageRouting.where(Stage.DOCUMENT, remoteRoute, true, true))
        assertEquals(Where.REMOTE, StageRouting.where(Stage.CAST, remoteRoute, true, true))
        assertEquals(Where.WAIT, StageRouting.where(Stage.VOICE, remoteRoute, true, false))
        assertEquals(Where.WAIT, StageRouting.where(Stage.VOICE, remoteRoute, false, true))
    }

    @Test
    fun a_step_runs_where_its_passage_input_was_made() {
        // Nothing made yet: the step goes where it would alone.
        for (alone in Where.values()) assertEquals(alone, StageRouting.continuing(null, alone))
        // Made on the server: there, or waiting for it; never here (the phone's Voice refuses it).
        assertEquals(Where.REMOTE, StageRouting.continuing(Where.REMOTE, Where.REMOTE))
        assertEquals(Where.WAIT, StageRouting.continuing(Where.REMOTE, Where.WAIT))
        assertNull(StageRouting.continuing(Where.REMOTE, Where.LOCAL))
        // Made here: here, even when the server is back.
        for (alone in Where.values()) assertEquals(
            Where.LOCAL,
            StageRouting.continuing(Where.LOCAL, alone),
        )
    }

    @Test
    fun backoff_doubles_and_caps() {
        assertEquals(5_000L, StageRouting.backoffMillis(0))
        assertEquals(10_000L, StageRouting.backoffMillis(1))
        assertEquals(20_000L, StageRouting.backoffMillis(2))
        assertEquals(300_000L, StageRouting.backoffMillis(10))
        assertEquals(300_000L, StageRouting.backoffMillis(1000))
    }

    @Test
    fun route_is_written_once_and_never_merged_over() {
        val stored = mapOf<String, Any?>("id" to "b", "metadata_revision" to 1L)
        val incoming = mapOf<String, Any?>("id" to "b", "metadata_revision" to 1L, "route" to "R")
        assertFalse("route" in BookMetadata.merge(stored, incoming))
        val routed = stored + ("route" to "old")
        assertEquals("old", BookMetadata.merge(routed, incoming)["route"])
        assertEquals("R", BookMetadata.merge(null, incoming)["route"])
    }
}
