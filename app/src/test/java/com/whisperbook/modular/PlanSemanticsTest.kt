package com.whisperbook.modular

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class PlanSemanticsTest {
    @Test
    fun conductorV2RequiresNoLegacyFeatureFlags() {
        assertEquals(emptyList<String>(), PlanSemantics.requiredFeatures("conductor.plan_window"))
        assertEquals(emptyList<String>(), PlanSemantics.requiredFeatures("conductor.plan"))
        assertEquals(emptyList<String>(), PlanSemantics.requiredFeatures("voice.render"))
    }

    /** Fixed Conductor v2 output for the built-in English sample. Do not derive its key on Android. */
    @Test
    fun acceptsTheKeyEmittedByConductorForPhononNarration() {
        val raw = checkNotNull(javaClass.getResourceAsStream("/plan-window-v2.json")).bufferedReader().use { it.readText() }
        val manifest = JSONObject(raw)
        val inputs = manifest.getJSONObject("inputs")
        val head = JSONObject().put("reading_book", inputs.getJSONObject("reading_book"))
        val chapter = JSONObject().put("chapter_id", manifest.getString("chapter_id")).put("coverage", JSONObject())
        assertEquals(3, WindowInputRegistration.requiredRoots(head, chapter, manifest, inputs).size)
    }

    @Test
    fun windowsAreKeyedByThePassagePlan() {
        assertEquals("whisperbook.conductor.plan_window.v2", PlanSemantics.PLAN_WINDOW)
    }
}
