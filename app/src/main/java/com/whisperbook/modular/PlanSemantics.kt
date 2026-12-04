package com.whisperbook.modular

/**
 * Contracts v2.0 Conductor planning semantics: passage planning and windowed scripts are built-in
 * baseline behaviors in `whisperbook-conductor` 2.0.0 (`conductor-v2` takes empty `required_features`).
 */
internal object PlanSemantics {
    const val PASSAGES = "conductor.passages.v2"
    const val PLAN_WINDOW = "whisperbook.conductor.plan_window.v2"

    /** Contracts v2.0 Conductor operations require no opt-in feature flags. */
    fun requiredFeatures(operation: String): List<String> = emptyList()
}
