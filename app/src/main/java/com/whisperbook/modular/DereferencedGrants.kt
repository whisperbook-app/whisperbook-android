package com.whisperbook.modular

import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure Contracts v2.1 dereferenced grant resolution matching `whisperbook-contracts`
 * `grants.dereferenced` and `whisperbook-conductor/src/grants.rs`.
 *
 * Supplies ONLY the artifacts each operation actually dereferences — never walking ancestor
 * closures (`raw_book`, `source_bytes`, `mention_sets`, `segmentations`, `chapter_slices`)
 * into `voice.*`, `conductor.plan*`, or `cast.segment`/`cast.mentions` calls.
 */
internal object DereferencedGrants {
    /** SemVer major-2 wire compatibility (`2.x.y`, optional `-pre`/`+build`). */
    fun isCompatibleWireVersion(version: String?): Boolean {
        if (version.isNullOrBlank()) return false
        val core = version.substringBefore('-').substringBefore('+')
        val parts = core.split('.')
        if (parts.size != 3) return false
        return parts[0] == "2" &&
            parts[1].isNotEmpty() && parts[1].all { it.isDigit() } &&
            parts[2].isNotEmpty() && parts[2].all { it.isDigit() }
    }

    fun resolve(
        operationId: String,
        payload: JSONObject,
        loadArtifact: (JSONObject) -> JSONObject,
        fallbackClosure: () -> List<JSONObject>,
    ): List<JSONObject> {
        val out = LinkedHashMap<String, JSONObject>()

        fun add(ref: JSONObject?) {
            if (ref == null) return
            val sha = ref.optString("sha256")
            val schema = ref.optString("schema_id")
            if (sha.isNotEmpty() && schema.isNotEmpty()) {
                out.putIfAbsent("$schema:$sha", ref)
            }
        }

        fun addArray(arr: JSONArray?) {
            if (arr == null) return
            for (i in 0 until arr.length()) add(arr.optJSONObject(i))
        }

        fun collectRefs(node: Any?) {
            when (node) {
                is JSONObject -> {
                    val sha = node.optString("sha256")
                    val schema = node.optString("schema_id")
                    if (sha.isNotEmpty() && schema.isNotEmpty() && node.has("byte_length")) {
                        add(node)
                    } else {
                        val keys = node.keys()
                        while (keys.hasNext()) {
                            collectRefs(node.opt(keys.next()))
                        }
                    }
                }
                is JSONArray -> {
                    for (i in 0 until node.length()) {
                        collectRefs(node.opt(i))
                    }
                }
            }
        }

        fun addDirect() {
            collectRefs(payload)
        }

        fun addPrepareSet(scriptRef: JSONObject) {
            add(scriptRef)
            val script = loadArtifact(scriptRef)
            add(script.optJSONObject("reading_book"))
            val vaRef = script.optJSONObject("voice_assignment")
            if (vaRef != null) {
                add(vaRef)
                val va = loadArtifact(vaRef)
                add(va.optJSONObject("voice_library"))
            }
            add(script.optJSONObject("pronunciations"))
        }

        return when (operationId) {
            "cast.segment",
            "cast.mentions",
            "conductor.plan",
            "conductor.plan_window",
            "voice.suggest",
            "voice.preview" -> {
                addDirect()
                out.values.toList()
            }
            "cast.attribute" -> {
                addDirect()
                val candidatesRef = payload.optJSONObject("cast_candidates")
                if (candidatesRef != null) {
                    val candidates = loadArtifact(candidatesRef)
                    addArray(candidates.optJSONArray("mention_sets"))
                }
                out.values.toList()
            }
            "voice.prepare",
            "voice.render" -> {
                val scriptRef = payload.optJSONObject("script") ?: return fallbackClosure()
                addPrepareSet(scriptRef)
                add(payload.optJSONObject("pronunciations"))
                out.values.toList()
            }
            "voice.synthesize" -> {
                val rrRef = payload.optJSONObject("render_request") ?: return fallbackClosure()
                add(rrRef)
                val rr = loadArtifact(rrRef)
                add(rr.optJSONObject("pronunciations"))
                val scriptRef = rr.optJSONObject("script") ?: return fallbackClosure()
                addPrepareSet(scriptRef)
                out.values.toList()
            }
            "voice.timing" -> {
                val takeRef = payload.optJSONObject("take") ?: return fallbackClosure()
                val rrRef = payload.optJSONObject("render_request") ?: return fallbackClosure()
                add(takeRef)
                add(rrRef)
                val take = loadArtifact(takeRef)
                add(take.optJSONObject("audio"))
                out.values.toList()
            }
            "voice.export" -> {
                addDirect()
                val scripts = payload.optJSONArray("scripts")
                if (scripts != null) {
                    for (i in 0 until scripts.length()) {
                        scripts.optJSONObject(i)?.let(::addPrepareSet)
                    }
                }
                val takes = payload.optJSONArray("takes")
                if (takes != null) {
                    for (i in 0 until takes.length()) {
                        val takeRef = takes.optJSONObject(i) ?: continue
                        add(takeRef)
                        val take = loadArtifact(takeRef)
                        add(take.optJSONObject("audio"))
                        val rrRef = take.optJSONObject("render_request")
                        if (rrRef != null) {
                            add(rrRef)
                            add(loadArtifact(rrRef).optJSONObject("pronunciations"))
                        }
                    }
                }
                out.values.toList()
            }
            else -> fallbackClosure()
        }
    }
}
