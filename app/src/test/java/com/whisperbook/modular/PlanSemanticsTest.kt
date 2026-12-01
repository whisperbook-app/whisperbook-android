package com.whisperbook.modular

import org.junit.Assert.assertEquals
import org.junit.Test

class PlanSemanticsTest {
    @Test
    fun everyPlanningRequestAsksForPassages() {
        assertEquals("conductor.passages.v1", PlanSemantics.PASSAGES)
        assertEquals(
            listOf(WindowReader.FEATURE, PlanSemantics.PASSAGES),
            PlanSemantics.requiredFeatures("conductor.plan_window"),
        )
        assertEquals(listOf(PlanSemantics.PASSAGES), PlanSemantics.requiredFeatures("conductor.plan"))
        assertEquals(emptyList<String>(), PlanSemantics.requiredFeatures("voice.prepare"))
    }

    @Test
    fun windowsAreKeyedByThePassagePlan() {
        assertEquals("whisperbook.conductor.plan_window.v2", PlanSemantics.PLAN_WINDOW)
    }
}
