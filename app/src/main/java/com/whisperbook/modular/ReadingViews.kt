package com.whisperbook.modular

import android.util.JsonReader
import android.util.JsonToken
import java.io.Reader
import org.json.JSONArray
import org.json.JSONObject

/** Private Android views. These objects are never written to the portable artifact store. */
internal object ReadingViews {
    // "title" is the optional reading_book.title of the contract: the book's own title.
    private val readingFields = setOf("blocks", "chapters", "language", "coverage", "raw_book", "title")
    private val blockFields = setOf("block_id", "role", "text", "source_ranges")

    fun reading(input: Reader): JSONObject = JsonReader(input).use { reading(it, verifyEnvelope = true) }
    fun summary(input: Reader): JSONObject = JsonReader(input).use { reader ->
        val result = JSONObject().put("view_type", "android.book-summary.v1")
        reader.beginObject()
        while (reader.hasNext()) {
            val key = reader.nextName()
            if (key in setOf("id", "name", "title", "language", "opened_at")) result.put(key, value(reader))
            else reader.skipValue()
        }
        reader.endObject()
        result
    }
    fun book(input: Reader, reference: String? = null, cached: JSONObject? = null, actualReference: String? = null): JSONObject = JsonReader(input).use { objectValue(it, "book", reference, cached, actualReference) }
    fun observation(input: String, reference: String? = null, cached: JSONObject? = null): JSONObject {
        val actual = this.reference(input.reader(), listOf("result", "snapshot", "reading_book"))
        return JsonReader(input.reader()).use { objectValue(it, "response", reference, cached, actual) }
    }

    fun reference(input: Reader, path: List<String>): String? = referenceObject(input, path)?.optString("sha256")
    fun referenceObject(input: Reader, path: List<String>): JSONObject? = JsonReader(input).use { findReference(it, path) }
    private fun findReference(reader: JsonReader, path: List<String>): JSONObject? {
        reader.beginObject()
        while (reader.hasNext()) {
            if (reader.nextName() == path.first()) {
                if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                    reader.skipValue()
                    return null
                }
                return if (path.size == 1) objectValue(reader)
                else findReference(reader, path.drop(1))
            }
            reader.skipValue()
        }
        return null
    }

    private fun reading(reader: JsonReader, verifyEnvelope: Boolean = false): JSONObject {
        val result = JSONObject().put("view_type", "android.reading.v1")
        var schema: String? = null
        var version: Int? = null
        reader.beginObject()
        while (reader.hasNext()) {
            val key = reader.nextName()
            when {
                key == "schema_id" -> if (reader.peek() == JsonToken.STRING) schema = reader.nextString() else reader.skipValue()
                key == "schema_version" -> if (reader.peek() == JsonToken.NUMBER) version = reader.nextInt() else reader.skipValue()
                key !in readingFields -> reader.skipValue()
                key == "blocks" -> {
                    val blocks = JSONArray()
                    reader.beginArray()
                    while (reader.hasNext()) {
                        val block = JSONObject()
                        reader.beginObject()
                        while (reader.hasNext()) {
                            val field = reader.nextName()
                            if (field in blockFields) block.put(field, value(reader))
                            else reader.skipValue()
                        }
                        reader.endObject()
                        blocks.put(block)
                    }
                    reader.endArray()
                    result.put(key, blocks)
                }
                else -> result.put(key, value(reader))
            }
        }
        reader.endObject()
        if (verifyEnvelope) require(schema == "whisperbook.reading_book" && version == 1) { "Reading artifact envelope differs from reference" }
        return result
    }

    private fun objectValue(reader: JsonReader, context: String = "", reference: String? = null, cached: JSONObject? = null, actualReference: String? = null): JSONObject {
        val result = JSONObject()
        reader.beginObject()
        while (reader.hasNext()) {
            val key = reader.nextName()
            result.put(
                key,
                when {
                    key == "reading" && context in setOf("book", "snapshot") && reader.peek() == JsonToken.BEGIN_OBJECT -> {
                        val ref = actualReference ?: result.optJSONObject(if (context == "book") "reading_ref" else "reading_book")?.optString("sha256")
                        if (reference != null && ref == reference && cached != null) {
                            reader.skipValue()
                            cached
                        } else reading(reader)
                    }
                    context == "response" && key == "result" -> objectValue(reader, "observation", reference, cached, actualReference)
                    context == "observation" && key == "snapshot" -> objectValue(reader, "snapshot", reference, cached, actualReference)
                    else -> value(reader)
                },
            )
        }
        reader.endObject()
        return result
    }

    private fun value(reader: JsonReader): Any = when (reader.peek()) {
        JsonToken.BEGIN_OBJECT -> objectValue(reader)
        JsonToken.BEGIN_ARRAY -> JSONArray().also { array ->
            reader.beginArray()
            while (reader.hasNext()) array.put(value(reader))
            reader.endArray()
        }
        JsonToken.NULL -> { reader.nextNull(); JSONObject.NULL }
        JsonToken.BOOLEAN -> reader.nextBoolean()
        JsonToken.NUMBER -> reader.nextString().let { it.toLongOrNull() ?: it.toDouble() }
        else -> reader.nextString()
    }

    /** Select provenance rows before materialization, retaining the immutable artifact coordinates. */
    fun select(input: Reader, arrayName: String, key: String, ids: Set<String>): JSONObject =
        JsonReader(input).use { reader ->
            val result = JSONObject()
            reader.beginObject()
            while (reader.hasNext()) {
                val field = reader.nextName()
                if (field == arrayName) {
                    val rows = JSONArray()
                    reader.beginArray()
                    while (reader.hasNext()) {
                        val row = objectValue(reader)
                        if (row.optString(key) in ids) rows.put(row)
                    }
                    reader.endArray()
                    result.put(field, rows)
                } else if (field in setOf("raw_book", "source_text")) result.put(field, value(reader))
                else reader.skipValue()
            }
            reader.endObject()
            result
        }
}
