package com.whisperbook.modular

import android.util.JsonReader
import android.util.JsonToken
import java.io.Reader
import org.json.JSONObject

/** Scans reference objects without retaining document text, blocks or provenance maps. */
internal object ArtifactReferences {
    private val required = setOf("sha256", "byte_length", "media_type", "schema_id")
    private val fields = required + "schema_version"

    fun scan(input: Reader): List<JSONObject> = buildList { forEach(input) { add(it) } }

    /** Emits in legacy depth-first order without collecting references at container boundaries. */
    fun forEach(input: Reader, accept: (JSONObject) -> Unit) {
        JsonReader(input).use { reader ->
            require(reader.peek() == JsonToken.BEGIN_OBJECT) { "Artifact JSON must be an object" }
            value(reader, accept)
        }
    }

    private fun value(reader: JsonReader, accept: (JSONObject) -> Unit) {
        when (reader.peek()) {
            JsonToken.BEGIN_OBJECT -> objectValue(reader, accept)
            JsonToken.BEGIN_ARRAY -> {
                reader.beginArray()
                while (reader.hasNext()) value(reader, accept)
                reader.endArray()
            }
            else -> reader.skipValue()
        }
    }

    private fun objectValue(reader: JsonReader, accept: (JSONObject) -> Unit) {
        var reference: JSONObject? = null
        var unknownField = false
        var malformedField = false
        reader.beginObject()
        while (reader.hasNext()) {
            val key = reader.nextName()
            if (key in fields) {
                if (reference == null) reference = JSONObject()
                val expected =
                    if (key == "byte_length" || key == "schema_version") JsonToken.NUMBER
                    else JsonToken.STRING
                if (reader.peek() != expected) malformedField = true
                val scalar: Any =
                    when (reader.peek()) {
                        JsonToken.NULL -> {
                            reader.nextNull()
                            JSONObject.NULL
                        }
                        JsonToken.BOOLEAN -> reader.nextBoolean()
                        JsonToken.NUMBER ->
                            reader.nextString().let { it.toLongOrNull() ?: it.toDouble() }
                        JsonToken.STRING -> reader.nextString()
                        // A reserved key can be ordinary metadata containing reference children.
                        // Such a container cannot itself be a well-shaped reference leaf.
                        else -> {
                            value(reader, accept)
                            JSONObject.NULL
                        }
                    }
                reference.put(key, scalar)
            } else {
                unknownField = true
                value(reader, accept)
            }
        }
        reader.endObject()
        // A reference is a leaf, matching the existing DOM traversal's reference recognition.
        val candidate = reference
        if (candidate != null && required.all { candidate.has(it) }) {
            require(!unknownField && !malformedField && fields.all { candidate.has(it) }) {
                "Artifact reference has an incompatible shape"
            }
            accept(candidate)
        }
    }
}
