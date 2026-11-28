package com.whisperbook.modular

/**
 * How the Conductor plans this app's books: one utterance per passage, one speaker's consecutive
 * sentences in a paragraph (Conductor 1.5.0, `conductor.passages.v1`). Every planning request asks
 * for it, so every book is spoken in passages; windows are keyed by the passage plan's semantics.
 */
internal object PlanSemantics {
    const val PASSAGES = "conductor.passages.v1"
    const val PLAN_WINDOW = "whisperbook.conductor.plan_window.v2"

    /** The required features of a request for [operation]. */
    fun requiredFeatures(operation: String): List<String> =
        when (operation) {
            "conductor.plan_window" -> listOf(WindowReader.FEATURE, PASSAGES)
            "conductor.plan" -> listOf(PASSAGES)
            else -> emptyList()
        }
}
