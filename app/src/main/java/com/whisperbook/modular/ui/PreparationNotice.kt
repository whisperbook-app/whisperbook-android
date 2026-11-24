package com.whisperbook.modular.ui

import org.json.JSONObject

/** The note the reader shows for a preparation's status: a problem, or a quiet wait for a server. */
internal object PreparationNotice {
    fun of(status: JSONObject, closedAt: Long, tryAgain: String, onTryAgain: () -> Unit): Notice? {
        val at = status.optLong("updated_at")
        if (at == closedAt) return null
        return when (status.optString("state")) {
            "error" ->
                Notice(
                    status.optString("message"),
                    action = tryAgain,
                    onAction = onTryAgain,
                    problem = true,
                    id = at,
                )
            // Waiting for a server is not a failure: nothing to retry, nothing to fix.
            "waiting" -> Notice(status.optString("message"), id = at)
            else -> null
        }
    }
}
