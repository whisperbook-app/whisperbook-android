package com.whisperbook.modular

import org.json.JSONArray
import org.json.JSONObject

/** A stage of the book pipeline; [module] is the name the model module goes by. */
enum class Stage(val module: String) {
    DOCUMENT("document"),
    CAST("cast"),
    VOICE("voice"),
}

/** Which stages a paired server runs for one book, recorded once at import. */
data class StageRoute(val remote: Set<Stage>, val pairingId: String?) {
    companion object {
        val LOCAL = StageRoute(emptySet(), null)

        /** A missing or empty route, and the legacy `companion` key, are LOCAL. */
        fun parse(json: JSONObject?): StageRoute {
            if (json == null) return LOCAL
            val names = json.optJSONArray("remote") ?: return LOCAL
            val stages =
                (0 until names.length())
                    .mapNotNull { i ->
                        Stage.values().firstOrNull { it.module == names.optString(i) }
                    }
                    .toSet()
            if (stages.isEmpty()) return LOCAL
            return StageRoute(stages, json.optString("pairing_id").takeIf { it.isNotEmpty() })
        }
    }
}

/** Stored under the book key `route`. */
fun StageRoute.json(): JSONObject =
    JSONObject()
        .put("remote", JSONArray(Stage.values().filter { it in remote }.map { it.module }))
        .apply { if (pairingId != null) put("pairing_id", pairingId) }
