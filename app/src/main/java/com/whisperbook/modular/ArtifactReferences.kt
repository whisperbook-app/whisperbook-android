package com.whisperbook.modular

import android.util.JsonReader
import android.util.JsonToken
import java.io.Reader
import org.json.JSONObject

/** Scans reference objects without retaining document text, blocks or provenance maps. */
internal object ArtifactReferences {
    private val required = setOf("sha256", "byte_length", "media_type", "schema_id")
    private val fields = required + "schema_version"

    fun scan(input: Reader): List<JSONObject> = JsonReader(input).use { reader ->
        require(reader.peek() == JsonToken.BEGIN_OBJECT) { "Artifact JSON must be an object" }
        value(reader)
    }

    private fun value(reader: JsonReader): List<JSONObject> = when (reader.peek()) {
        JsonToken.BEGIN_OBJECT -> objectValue(reader)
        JsonToken.BEGIN_ARRAY -> {
            var found: MutableList<JSONObject>? = null
            reader.beginArray()
            while (reader.hasNext()) {
                val child = value(reader)
                if (child.isNotEmpty()) {
                    if (found == null) found = ArrayList()
                    found.addAll(child)
                }
            }
            reader.endArray()
            found ?: emptyList()
        }
        else -> { reader.skipValue(); emptyList() }
    }

    private fun objectValue(reader: JsonReader): List<JSONObject> {
        var reference: JSONObject? = null
        var nested: MutableList<JSONObject>? = null
        var unknownField = false
        fun add(child: List<JSONObject>) {
            if (child.isNotEmpty()) {
                if (nested == null) nested = ArrayList()
                nested!!.addAll(child)
            }
        }
        reader.beginObject()
        while (reader.hasNext()) {
            val key = reader.nextName()
            if (key in fields) {
                if (reference == null) reference = JSONObject()
                val scalar: Any = when (reader.peek()) {
                    JsonToken.NULL -> { reader.nextNull(); JSONObject.NULL }
                    JsonToken.BOOLEAN -> reader.nextBoolean()
                    JsonToken.NUMBER -> reader.nextString().let { it.toLongOrNull() ?: it.toDouble() }
                    JsonToken.STRING -> reader.nextString()
                    else -> { add(value(reader)); JSONObject.NULL }
                }
                reference.put(key, scalar)
            } else {
                unknownField = true
                add(value(reader))
            }
        }
        reader.endObject()
        // A reference is a leaf, matching the existing DOM traversal's reference recognition.
        val candidate = reference
        return if (candidate != null && required.all { candidate.has(it) }) {
            require(!unknownField && fields.all { candidate.has(it) }) { "Artifact reference has an incompatible shape" }
            listOf(candidate)
        } else nested ?: emptyList()
    }
}
