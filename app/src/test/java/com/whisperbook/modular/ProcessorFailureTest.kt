package com.whisperbook.modular

import org.junit.Assert.*
import org.junit.Test

class ProcessorFailureTest {
    @Test fun neuralCastLimitKeepsItsTypedCodeAndExplainsExplicitFastAnalysisRetry() {
        for (code in listOf("resource_exhausted", "limit_exceeded")) {
            val failure = ProcessorFailure("cast", "cast.attribute", "qwen3-test-profile", code, "limit_exceeded: chapter input limit")
            assertEquals(code, failure.code)
            assertEquals("limit_exceeded: chapter input limit", failure.detail)
            assertEquals("qwen3-test-profile", failure.profileId)
            assertTrue(failure.message!!.contains("In Models, turn off"))
            assertTrue(failure.message!!.contains("retry this import"))
            assertTrue(failure.message!!.contains("fast local character analysis"))
            assertTrue(failure.message!!.contains("short chapters and small casts"))
        }
    }

    @Test fun existingPinnedBookRequiresReimportRatherThanPromisingDefaultChangesApplyToIt() {
        val failure = ProcessorFailure("cast", "cast.attribute", "qwen3-test-profile", "resource_exhausted", "chapter input limit")
        assertTrue(failure.userMessage(true).contains("import a new copy"))
        assertEquals("qwen3-test-profile", failure.profileId)
    }

    @Test fun baselineCastVoiceAndNonCapacityFailuresKeepTheOriginalDiagnostic() {
        for (failure in listOf(
            ProcessorFailure("cast", "cast.attribute", "default", "resource_exhausted", "artifact limit"),
            ProcessorFailure("voice", "voice.synthesize", "neural-voice", "resource_exhausted", "voice limit"),
            ProcessorFailure("cast", "cast.attribute", "qwen3-test-profile", "integrity_failure", "model bytes changed"),
            ProcessorFailure("cast", "cast.attribute", "qwen3-test-profile", "unavailable", "model unavailable"))) {
            assertEquals(failure.detail, failure.message)
            assertEquals(failure.detail, failure.userMessage(true))
        }
    }
}
