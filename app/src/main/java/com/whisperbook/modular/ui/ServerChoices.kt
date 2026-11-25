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
        keepsCopy: Boolean = true,
    ): ServerChoice? {
        if (route != null && route.remote.isNotEmpty())
            return ServerChoice(
                offer?.server ?: routeServer ?: "the server",
                cast = Stage.CAST in route.remote,
                voice = Stage.VOICE in route.remote,
                chosen = true,
                keepsCopy = keepsCopy,
            )
        return offer?.let {
            ServerChoice(
                it.server,
                cast = Stage.CAST in it.route.remote,
                voice = Stage.VOICE in it.route.remote,
                chosen = false,
                keepsCopy = keepsCopy,
            )
        }
    }

    /**
     * A chosen route that the answered server no longer holds the models for. [Asked.offer] is what
     * the server holds, whatever this phone's packs: a route chosen on a phone that runs the models
     * itself stays. A route with fewer stages than the offer (Voice declined) is still offered.
     */
    fun stale(route: StageRoute?, asked: Asked): Boolean {
        if (route == null || !asked.settled) return false
        val offered = asked.offer?.route ?: return true
        return offered.pairingId != route.pairingId || !offered.remote.containsAll(route.remote)
    }

    /** The companion panel's link to Supertonic 3's licence: reading it accepts nothing. */
    const val LICENCE_LINK = "Read the Supertonic 3 licence"

    /**
     * Under [LICENCE_LINK]: where the use restrictions are accepted (the sheet that turning the
     * switch on opens), or that they already are for [server]'s pairing.
     */
    fun licenceNote(server: String, accepted: Boolean): String =
        if (accepted) "You accepted its use restrictions for $server."
        else "Reading it accepts nothing. The switch asks you to accept its use restrictions first."

    /**
     * What the companion panel says before a disconnect (or a pairing as another device,
     * [replacing]) when [count] deleted stories' copies are still on [server]: after it, this phone
     * cannot delete them.
     */
    fun copiesLeft(count: Int, server: String, replacing: Boolean = false): String {
        val them = if (count == 1) "it" else "them"
        val stories =
            if (count == 1) "1 deleted story still has its copy"
            else "$count deleted stories still have their copies"
        val after = if (replacing) "Once you pair as another device or with another server" else "Once you disconnect"
        return "$stories on $server, which could not be told to delete $them. $after, this phone cannot delete $them."
    }
}
