package com.whisperbook.modular

import android.util.JsonReader
import android.util.JsonToken
import java.io.Reader
import org.json.JSONArray
import org.json.JSONObject

/**
 * Private Android summaries of an immutable cast snapshot, never portable Character objects or an
 * authority cache. The caller must verify the CAS object's bytes before supplying its reader.
 */
internal object CharacterSummaries {
    const val VIEW = "android.character_summary_page.v1"
    const val ROW_VIEW = "android.character_summary.v1"
    const val MAX_SUMMARY_STRING_BYTES = 131072
    private const val SCHEMA = "whisperbook.cast_snapshot"
    private const val MAX_INTEGER = 9007199254740991L
    private val referenceFields =
        setOf("schema_id", "schema_version", "sha256", "media_type", "byte_length")

    /**
     * Retains at most 64 summaries and 128 KiB of their UTF-8 string data plus two bytes per
     * string, including empty labels and the current row. JsonReader.nextString may transiently
     * materialize one larger source field before this presentation limit rejects it; this is not a
     * universal parser heap bound. Offsets index the immutable characters array, and a different
     * five-field reference invalidates the page.
     */
    fun read(
        ref: JSONObject,
        reader: Reader,
        cursor: JSONObject? = null,
        maxItems: Int = 64,
    ): JSONObject {
        require(maxItems in 1..64) { "A character page must contain between 1 and 64 items" }
        val reference = copyReference(ref)
        val offset = if (cursor == null) 0L else cursorOffset(cursor, reference)
        val rows = JSONArray()
        val strings = StringBudget()
        var count = 0L
        JsonReader(reader).use { input ->
            var schema: String? = null
            var version: Long? = null
            var foundCharacters = false
            input.beginObject()
            while (input.hasNext()) {
                when (input.nextName()) {
                    "schema_id" -> {
                        require(schema == null) { "Cast snapshot has duplicate schema_id fields" }
                        schema = string(input)
                    }
                    "schema_version" -> {
                        require(version == null) {
                            "Cast snapshot has duplicate schema_version fields"
                        }
                        require(input.peek() == JsonToken.NUMBER) {
                            "Invalid cast snapshot version"
                        }
                        version = input.nextString().toLongOrNull()
                        require(version == 1L) { "Unsupported cast snapshot version" }
                    }
                    "characters" -> {
                        require(!foundCharacters) {
                            "Cast snapshot has duplicate characters arrays"
                        }
                        foundCharacters = true
                        input.beginArray()
                        while (input.hasNext()) {
                            if (offset != null && count >= offset && rows.length() < maxItems) {
                                rows.put(summary(input, strings))
                            } else input.skipValue()
                            require(count < MAX_INTEGER) { "Too many cast snapshot characters" }
                            count++
                        }
                        input.endArray()
                    }
                    else -> input.skipValue()
                }
            }
            input.endObject()
            require(schema == SCHEMA && version == 1L && foundCharacters) {
                "Expected a version 1 cast snapshot with characters"
            }
            require(input.peek() == JsonToken.END_DOCUMENT) { "Cast snapshot has trailing JSON" }
        }
        val reset = offset == null || offset > count
        val nextOffset = if (reset) null else offset + rows.length()
        return JSONObject()
            .put("view_type", VIEW)
            .put("cast_snapshot_ref", reference)
            .put("items", rows)
            .put(
                "next_cursor",
                if (nextOffset != null && nextOffset < count) {
                    JSONObject()
                        .put("cast_snapshot_ref", copyReference(reference))
                        .put("offset", nextOffset)
                } else JSONObject.NULL,
            )
            .put("reset_required", reset)
    }

    private fun summary(input: JsonReader, strings: StringBudget): JSONObject {
        strings.retain(ROW_VIEW)
        var id: String? = null
        var labels: JSONArray? = null
        var anchorCount: Long? = null
        var voice: String? = null
        input.beginObject()
        while (input.hasNext()) {
            when (input.nextName()) {
                "logical_character_id" -> {
                    require(id == null) { "Character has duplicate logical_character_id fields" }
                    id =
                        strings.retain(string(input)).also {
                            require(it.isNotEmpty()) { "Empty character ID" }
                        }
                }
                "labels" -> {
                    require(labels == null) { "Character has duplicate labels arrays" }
                    labels = JSONArray()
                    input.beginArray()
                    while (input.hasNext()) labels.put(strings.retain(string(input)))
                    input.endArray()
                }
                "anchors" -> {
                    require(anchorCount == null) { "Character has duplicate anchors arrays" }
                    var count = 0L
                    input.beginArray()
                    while (input.hasNext()) {
                        // Anchor trees can contain arbitrarily large text/evidence. Never retain
                        // one.
                        input.skipValue()
                        require(count < MAX_INTEGER) { "Too many character anchors" }
                        count++
                    }
                    input.endArray()
                    anchorCount = count
                }
                "voice_id" -> {
                    require(voice == null) { "Character has duplicate voice_id fields" }
                    voice =
                        strings.retain(string(input)).also {
                            require(it.isNotEmpty()) { "Empty voice ID" }
                        }
                }
                else -> input.skipValue()
            }
        }
        input.endObject()
        return JSONObject()
            .put("view_type", ROW_VIEW)
            .put("logical_character_id", requireNotNull(id) { "Character has no ID" })
            .put("aliases", requireNotNull(labels) { "Character has no labels" })
            .put("anchor_count", requireNotNull(anchorCount) { "Character has no anchors" })
            .apply { if (voice != null) put("voice_id", voice) }
    }

    private fun string(input: JsonReader): String {
        require(input.peek() == JsonToken.STRING) { "Expected a JSON string" }
        return input.nextString()
    }

    /** Counts UTF-8 plus a quoted-string allowance, bounding even repeated empty labels. */
    private class StringBudget {
        private var remaining = MAX_SUMMARY_STRING_BYTES

        fun retain(value: String): String {
            remaining -= 2
            requireCapacity()
            var index = 0
            while (index < value.length) {
                val character = value[index++]
                remaining -=
                    when {
                        character.code < 0x80 -> 1
                        character.code < 0x800 -> 2
                        character.isHighSurrogate() &&
                            index < value.length &&
                            value[index].isLowSurrogate() -> {
                            index++
                            4
                        }
                        else -> 3
                    }
                requireCapacity()
            }
            return value
        }

        private fun requireCapacity() {
            check(remaining >= 0) {
                "resource_exhausted: character summary strings exceed the 131072-byte budget"
            }
        }
    }

    private fun cursorOffset(cursor: JSONObject, reference: JSONObject): Long? {
        if (cursor.length() != 2 || !cursor.has("offset")) return null
        val bound = cursor.optJSONObject("cast_snapshot_ref") ?: return null
        if (bound.length() != referenceFields.size || !referenceFields.all { bound.has(it) })
            return null
        if (listOf("schema_id", "sha256", "media_type").any { bound.opt(it) != reference.get(it) })
            return null
        if (
            listOf("schema_version", "byte_length").any {
                integer(bound.opt(it)) != integer(reference.get(it))
            }
        )
            return null
        return integer(cursor.opt("offset"))
    }

    private fun copyReference(ref: JSONObject): JSONObject {
        require(ref.length() == referenceFields.size && referenceFields.all { ref.has(it) }) {
            "Expected the complete five-field cast snapshot reference"
        }
        require(ref.opt("schema_id") == SCHEMA && integer(ref.opt("schema_version")) == 1L) {
            "Expected a version 1 cast snapshot reference"
        }
        require(
            ref.opt("sha256") is String && ref.getString("sha256").matches(Regex("[a-f0-9]{64}"))
        ) {
            "Invalid cast snapshot digest"
        }
        require(ref.opt("media_type") is String && ref.getString("media_type").isNotEmpty()) {
            "Invalid cast snapshot media type"
        }
        require(integer(ref.opt("byte_length")) != null) { "Invalid cast snapshot byte length" }
        return JSONObject().apply { referenceFields.forEach { put(it, ref.get(it)) } }
    }

    private fun integer(value: Any?): Long? {
        if (value !is Number) return null
        val number = value.toDouble()
        if (!number.isFinite() || number < 0 || number > MAX_INTEGER.toDouble()) return null
        return value.toLong().takeIf { it.toDouble() == number }
    }
}
