package com.whisperbook.modular

import org.json.JSONObject

/** Native head/chapter proofs only; this keeps no mutable authority or registration cache. */
internal object WindowInputRegistration {
    fun requiredRoots(head: JSONObject, chapter: JSONObject, manifest: JSONObject, inputs: JSONObject): List<JSONObject> {
        fun identity(value: JSONObject) = NativeComposition.canonical(value)
        check(identity(manifest.getJSONObject("inputs")) == identity(inputs)) { "The planned inputs changed. Retry preparation." }
        check(chapter.getString("chapter_id") == manifest.getString("chapter_id")) { "This chapter changed. Retry preparation." }
        check(head.optJSONObject("reading_book")?.let(::identity) == identity(inputs.getJSONObject("reading_book"))) {
            "The book’s reading changed. Retry preparation."
        }
        // Match Conductor's window_plan_key. Bounds and cursors do not identify a plan.
        val basis = JSONObject(inputs.toString()).put("schema_version", 2)
        val expected = NativeComposition.digest(identity(basis).toByteArray(Charsets.UTF_8))
        check(manifest.getString("plan_key") == expected) { "The planned input identity changed. Retry preparation." }
        val accepted = chapter.getJSONObject("coverage").optString("plan_key").takeIf { it.isNotEmpty() && it != "null" }
        if (accepted == expected) return emptyList()
        check(accepted == null) { "This chapter has a different active plan. Retry preparation." }
        // The current native reading_book is already accepted. Re-registering it would rebuild
        // the large reading tree. First adoption needs only these three new basis inputs.
        return listOf("segmentation", "attribution", "voice_assignment").map { inputs.getJSONObject(it) }
    }
}
