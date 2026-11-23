package com.whisperbook.modular

/** Host metadata ownership; Conductor remains the authority for scripts and listening state. */
internal object BookMetadata {
    private val requestFields =
        setOf("requested_chapter_id", "requested_chapter_token", "requested_chapter_command")
    private val cacheFields = setOf("voice", "voices", "sample_rate", "pcm_normalization")

    private fun number(value: Any?): Long = (value as? Number)?.toLong() ?: 0

    @Suppress("UNCHECKED_CAST")
    private fun record(value: Any?): Map<String, Any?> = value as? Map<String, Any?> ?: emptyMap()

    private fun rows(value: Any?): List<Map<String, Any?>> =
        (value as? List<*>)?.map { record(it) } ?: emptyList()

    private fun mergeRows(
        stored: Any?,
        incoming: Any?,
        key: String,
        storedWins: Boolean = true,
    ): List<Map<String, Any?>> {
        val result = linkedMapOf<String, Map<String, Any?>>()
        for (row in rows(stored) + rows(incoming)) {
            val id = row[key] as? String ?: continue
            if (!storedWins || id !in result) result[id] = row
        }
        return result.values.toList()
    }

    /** Worker snapshots can add stage results, but cannot rewrite listener-owned requests. */
    fun merge(stored: Map<String, Any?>?, incoming: Map<String, Any?>, readingOrder: List<String>? = null): Map<String, Any?> {
        if (stored == null) return incoming + ("metadata_revision" to 1L)
        require(stored["id"] == incoming["id"]) { "Book metadata identity changed." }
        val result = stored.toMutableMap()
        // `route` is written once, at import (stored == null above), and never added later.
        for ((key, value) in incoming)
            if (key !in requestFields && key != "route" && key !in result) result[key] = value
        val stale = number(incoming["metadata_revision"]) < number(stored["metadata_revision"])
        val fresherScript = number(incoming["script_revision"]) > number(stored["script_revision"])
        if (!stale || fresherScript)
            for (field in cacheFields) {
                if (field in incoming) result[field] = incoming[field]
            }
        result["opened_at"] = maxOf(number(stored["opened_at"]), number(incoming["opened_at"]))
        for ((field, key) in
            listOf(
                "chapter_segments" to "chapter_id",
                "chapter_plans" to "chapter_id",
                "grants" to "sha256",
            )) {
            if (field in stored || field in incoming)
                result[field] = mergeRows(stored[field], incoming[field], key)
        }
        val order =
            readingOrder ?: rows(record(result["reading"])["chapters"]).mapNotNull { it["chapter_id"] as? String }
        if ("chapter_plans" in result)
            result["chapter_plans"] =
                rows(result["chapter_plans"]).sortedBy { order.indexOf(it["chapter_id"]) }
        if ("chapter_segments" in result) {
            val planned = rows(result["chapter_plans"]).map { it["chapter_id"] }.toSet()
            result["pending_chapters"] =
                rows(result["chapter_segments"])
                    .mapNotNull { it["chapter_id"] as? String }
                    .filter { it !in planned }
        }
        if ("script_refs" in stored || "script_refs" in incoming) {
            val old = record(stored["script_refs"])
            val fresh = record(incoming["script_refs"])
            result["script_refs"] = if (stale && !fresherScript) fresh + old else old + fresh
        }
        if ("script" in stored || "script" in incoming)
            result["script"] =
                mapOf(
                    "utterances" to
                        mergeRows(
                            record(stored["script"])["utterances"],
                            record(incoming["script"])["utterances"],
                            "utterance_id",
                            stale && !fresherScript,
                        )
                )
        result["script_revision"] =
            maxOf(number(stored["script_revision"]), number(incoming["script_revision"]))
        if ("source_sample_rates" in stored || "source_sample_rates" in incoming)
            result["source_sample_rates"] =
                ((stored["source_sample_rates"] as? List<*>).orEmpty() +
                        (incoming["source_sample_rates"] as? List<*>).orEmpty())
                    .distinct()
        result["metadata_revision"] = number(stored["metadata_revision"]) + 1
        return result
    }

    fun request(stored: Map<String, Any?>, chapterId: String, token: String): Map<String, Any?> {
        require(chapterId.isNotEmpty() && token.isNotEmpty())
        return (stored - "requested_chapter_command") +
            mapOf(
                "requested_chapter_id" to chapterId,
                "requested_chapter_token" to token,
                "metadata_revision" to number(stored["metadata_revision"]) + 1,
            )
    }

    /** A stale worker may neither consume a renewed request nor reintroduce a consumed one. */
    fun consume(stored: Map<String, Any?>, chapterId: String, token: String?): Map<String, Any?>? {
        if (
            stored["requested_chapter_id"] != chapterId ||
                stored["requested_chapter_token"] != token
        )
            return null
        return (stored - requestFields) +
            ("metadata_revision" to number(stored["metadata_revision"]) + 1)
    }

    fun cancelRequest(stored: Map<String, Any?>): Map<String, Any?> =
        if (requestFields.none { it in stored }) stored
        else
            (stored - requestFields) +
                ("metadata_revision" to number(stored["metadata_revision"]) + 1)

    /** Preserve the entire original envelope across crashes, including its expected revision. */
    fun journalConsumption(
        stored: Map<String, Any?>,
        chapterId: String,
        token: String?,
        proposedCommand: Map<String, Any?>,
    ): Map<String, Any?>? {
        if (consume(stored, chapterId, token) == null) return null
        if (stored["requested_chapter_command"] is Map<*, *>) return stored
        return stored +
            mapOf(
                "requested_chapter_command" to proposedCommand,
                "metadata_revision" to number(stored["metadata_revision"]) + 1,
            )
    }

    /** Called only after Conductor returned this envelope's durable revision-conflict receipt. */
    fun retireRejectedCommand(stored: Map<String, Any?>, commandId: String): Map<String, Any?>? {
        if (record(stored["requested_chapter_command"])["command_id"] != commandId) return null
        return (stored - "requested_chapter_command") +
            ("metadata_revision" to number(stored["metadata_revision"]) + 1)
    }
}
