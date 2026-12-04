package com.whisperbook.modular

import org.junit.Assert.assertEquals
import org.junit.Test

class PlanSemanticsTest {
    @Test
    fun conductorV2RequiresNoLegacyFeatureFlags() {
        assertEquals(emptyList<String>(), PlanSemantics.requiredFeatures("conductor.plan_window"))
        assertEquals(emptyList<String>(), PlanSemantics.requiredFeatures("conductor.plan"))
        assertEquals(emptyList<String>(), PlanSemantics.requiredFeatures("voice.render"))
    }

    @Test
    fun windowsAreKeyedByThePassagePlan() {
        assertEquals("whisperbook.conductor.plan_window.v2", PlanSemantics.PLAN_WINDOW)
    }
}
