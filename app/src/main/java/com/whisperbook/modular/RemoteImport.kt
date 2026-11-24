package com.whisperbook.modular

import org.json.JSONObject

/** What the app needs to know of the paired server when an import is offered or starts. */
internal interface ServerFacts {
    /** The paired server's address and pairing id, or null when none is paired. */
    fun paired(): Pair<String, String>?

    /** Whether the server lets this phone create its own books (`client_books`). */
    fun ownBooks(): Boolean

    /** Whether the server holds every model file [profile] names. */
    fun holds(profile: JSONObject): Boolean

    /** Asks the server again what it can do. */
    fun refresh()

    /**
     * Removes the server's copy of [bookId] if the pairing is still [pairingId] (nothing is sent
     * otherwise); throws when the server cannot be told.
     */
    fun deleteBook(bookId: String, pairingId: String)
}

/** [ServerFacts] from the paired [client]. */
internal class ClientFacts(private val client: CompanionClient) : ServerFacts {
    override fun paired() = client.connectionSummary()?.let { it.endpoint to it.pairingId }

    override fun ownBooks() = client.ownBooks()

    override fun holds(profile: JSONObject) = client.holds(profile)

    override fun refresh() = client.refreshCapabilities()

    override fun deleteBook(bookId: String, pairingId: String) =
        client.deleteBook(bookId, pairingId)
}

/**
 * Which stages of a new import a paired server may run, and which Cast model it runs. Nothing here
 * sends anything: a route is written only after the listener's tap.
 */
internal object RemoteImport {
    /** A server the listener can choose for one import, and what it would run. */
    data class Offer(val server: String, val route: StageRoute)

    /**
     * The Cast pack a remote route pins, taken from what the server holds and not from this phone's
     * packs: English, the CPU ranker, else Qwen, else none (the rules stay local). The NPU and GPU
     * rankers run only on a phone.
     */
    fun castModule(language: String, held: (String) -> Boolean): String? {
        if (language == "en" && held(CastRouting.RANKER)) return CastRouting.RANKER
        if (held(CastRouting.QWEN)) return CastRouting.QWEN
        return null
    }

    /**
     * The stages to offer: Cast when this phone cannot run it and the server holds a Cast model;
     * Voice, English only (French Voice stays on the phone), when this phone has no Voice pack and
     * the server holds the voice.
     */
    fun stages(
        language: String,
        castLocal: Boolean,
        voiceLocal: Boolean,
        castHeld: Boolean,
        voiceHeld: Boolean,
    ): Set<Stage> = buildSet {
        if (!castLocal && castHeld) add(Stage.CAST)
        if (language == "en" && !voiceLocal && voiceHeld) add(Stage.VOICE)
    }

    /**
     * The route for [stages] on the server named [pairingId]; null when there is nothing to run.
     */
    fun route(language: String, stages: Set<Stage>, pairingId: String): StageRoute? {
        val allowed =
            stages.filter { it != Stage.DOCUMENT && (it != Stage.VOICE || language == "en") }
        return if (allowed.isEmpty()) null else StageRoute(allowed.toSet(), pairingId)
    }
}
