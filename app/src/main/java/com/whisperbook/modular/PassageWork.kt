package com.whisperbook.modular

import org.json.JSONObject

/** What the windowed preparation loop needs to do a passage's Voice work ahead of its turn. */
internal object PassageWork {
    /**
     * A work item as its whole canonical JSON. Work prepared ahead is used only for the very same item: any
     * change to it on the Conductor's side, such as a correction, sends it to be prepared again.
     */
    fun key(work: JSONObject): String = NativeComposition.canonical(work)

    /**
     * Applies a work item's seed and variant to the loop's voice [settings], as the loop always has: a seed
     * stays until an item names another, and a variant only while the item names one. Returns a copy for this
     * item's own calls, which later items cannot change.
     */
    fun applySettings(settings: JSONObject, work: JSONObject): JSONObject {
        val profile = work.getJSONObject("execution_profile")
        val wanted = profile.optJSONObject("semantic_settings") ?: profile.optJSONObject("settings") ?: JSONObject()
        if (wanted.has("seed")) settings.put("seed", wanted.get("seed"))
        if (wanted.has("variant_id")) settings.put("variant_id", wanted.getString("variant_id"))
        else settings.remove("variant_id")
        return JSONObject(settings.toString())
    }

    /** Puts the loop's [settings] back as they were [before] an item was applied ahead and then dropped. */
    fun restore(settings: JSONObject, before: JSONObject) {
        settings.keys().asSequence().toList().forEach { settings.remove(it) }
        before.keys().forEach { settings.put(it, before.get(it)) }
    }
}
