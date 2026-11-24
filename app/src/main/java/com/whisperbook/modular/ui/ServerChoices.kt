package com.whisperbook.modular.ui

import com.whisperbook.modular.RemoteImport
import com.whisperbook.modular.Stage
import com.whisperbook.modular.StageRoute

/** What the add-story sheet shows of the server: a route already chosen is never hidden. */
internal object ServerChoices {
    /** What asking the server for an offer came to; [settled] once it has answered. */
    data class Asked(val settled: Boolean, val offer: RemoteImport.Offer?)

    fun choice(
        route: StageRoute?,
        offer: RemoteImport.Offer?,
        routeServer: String?,
    ): ServerChoice? {
        if (route != null && route.remote.isNotEmpty())
            return ServerChoice(
                offer?.server ?: routeServer ?: "the server",
                cast = Stage.CAST in route.remote,
                voice = Stage.VOICE in route.remote,
                chosen = true,
            )
        return offer?.let {
            ServerChoice(
                it.server,
                cast = Stage.CAST in it.route.remote,
                voice = Stage.VOICE in it.route.remote,
                chosen = false,
            )
        }
    }

    /**
     * A chosen route that the answered server no longer offers. A route with fewer stages than the
     * offer (Voice declined) is still offered.
     */
    fun stale(route: StageRoute?, asked: Asked): Boolean {
        if (route == null || !asked.settled) return false
        val offered = asked.offer?.route ?: return true
        return offered.pairingId != route.pairingId || !offered.remote.containsAll(route.remote)
    }
}
