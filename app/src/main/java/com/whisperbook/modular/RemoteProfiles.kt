package com.whisperbook.modular

/**
 * Raised when a remote Voice book would name model files that this app's Conductor cannot take
 * unheld.
 */
class UnheldModelsUnsupported :
    IllegalStateException(
        "This app's library cannot yet read a story whose voices run on your server. Update the app."
    )

/**
 * A stage a paired server runs holds no pack on the phone: its profile is pinned from the bundled
 * catalog alone, and the phone's book may name model files it never held.
 */
internal object RemoteProfiles {
    /** Advertised by the Conductor's `describe` (on `conductor.plan`); never sent as required. */
    const val UNHELD_MODELS_FEATURE = "conductor.unheld_model_assets.v1"

    /** Whether [stage]'s profile is pinned from the catalog, never from installed files. */
    fun catalogOnly(route: StageRoute, stage: Stage): Boolean = stage in route.remote

    /**
     * A route with Voice takes render requests that name unheld model files; [supported] is asked
     * only then, so a book with no route never asks the Conductor.
     */
    fun requireUnheldSupport(route: StageRoute, supported: () -> Boolean) {
        if (Stage.VOICE in route.remote && !supported()) throw UnheldModelsUnsupported()
    }
}
