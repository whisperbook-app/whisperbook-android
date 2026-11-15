package com.whisperbook.modular

import android.util.JsonReader
import android.util.JsonToken
import java.io.Reader
import org.json.JSONArray
import org.json.JSONObject

/** Small planning metadata views of validated artifacts; never retains spans or decisions. */
internal object WindowPlanningInputs {
    data class CandidateLabels(val candidateId: String, val labels: List<String>)

    /** Reads only top-level mention references, preserving reconcile input order and ref fields. */
    fun mentionSets(input: Reader): List<JSONObject> =
        JsonReader(input).use { reader ->
            val references = ArrayList<JSONObject>()
            arrayField(reader, "mention_sets") {
                references.add(
                    jsonValue(reader) as? JSONObject ?: error("Mention reference must be an object")
                )
            }
            references
        }

    /**
     * Keeps one candidate row at a time until its ID is known, then skips unselected row fields. A
     * selected row retains its complete original labels/evidence for explicit acceptance.
     */
    fun candidate(input: Reader, candidateId: String): JSONObject? =
        objectById(input, "candidates", "candidate_id", candidateId)

    /** A legacy whole Script may be large; an exact placement needs only its own utterance. */
    fun scriptUtterance(input: Reader, utteranceId: String): JSONObject? =
        objectById(input, "utterances", "utterance_id", utteranceId)

    /**
     * Evaluates in proposal order, retaining only one row; preserves ID-or-evidence first match.
     */
    fun firstCandidate(input: Reader, matches: (JSONObject) -> Boolean): JSONObject? =
        JsonReader(input).use { reader ->
            arrayField(reader, "candidates") {
                val row = jsonValue(reader) as? JSONObject ?: error("Candidate must be an object")
                if (matches(row)) return@use row
            }
            null
        }

    private fun objectById(
        input: Reader,
        arrayName: String,
        idName: String,
        wantedId: String,
    ): JSONObject? =
        JsonReader(input).use { reader ->
            arrayField(reader, arrayName) {
                var row: JSONObject? = JSONObject()
                var id: String? = null
                reader.beginObject()
                while (reader.hasNext()) {
                    val key = reader.nextName()
                    if (key == idName) {
                        id = reader.nextString()
                        if (id != wantedId) row = null else row?.put(key, id)
                    } else {
                        val current = row
                        if (current == null) reader.skipValue()
                        else current.put(key, jsonValue(reader))
                    }
                }
                reader.endObject()
                requireNotNull(id) { "Artifact row has no $idName" }
                if (id == wantedId) return@use row
            }
            null
        }

    fun countSpans(input: Reader): Int =
        JsonReader(input).use { reader ->
            var count = 0
            arrayField(reader, "spans") {
                require(count < Int.MAX_VALUE) { "Too many segmentation spans" }
                reader.skipValue()
                count++
            }
            count
        }

    /** Stops after maximum + 1 spans, so this threshold probe is not artifact validation. */
    fun hasMoreThanSpans(input: Reader, maximum: Int): Boolean {
        require(maximum >= 0) { "A span threshold cannot be negative" }
        return JsonReader(input).use { reader ->
            reader.beginObject()
            while (reader.hasNext()) {
                if (reader.nextName() != "spans") {
                    reader.skipValue()
                    continue
                }
                reader.beginArray()
                var count = 0
                while (reader.hasNext()) {
                    if (count == maximum) return@use true
                    reader.skipValue()
                    count++
                }
                reader.endArray()
                return@use false
            }
            error("Segmentation has no spans array")
        }
    }

    /**
     * Proposal order, opaque IDs and label order match candidates.filter without a proposal DOM.
     */
    fun candidateLabels(input: Reader, selectedIds: Set<String>): List<CandidateLabels> =
        JsonReader(input).use { reader ->
            val selected = ArrayList<CandidateLabels>()
            arrayField(reader, "candidates") {
                var candidateId: String? = null
                var labels: List<String>? = null
                reader.beginObject()
                while (reader.hasNext()) {
                    when (reader.nextName()) {
                        "candidate_id" -> candidateId = reader.nextString()
                        "labels" -> {
                            // JSON field order is unrestricted. Before seeing the ID, retain at
                            // most this row's labels; after it, skip unselected labels entirely.
                            if (candidateId == null || candidateId in selectedIds) {
                                val values = ArrayList<String>()
                                reader.beginArray()
                                while (reader.hasNext()) values.add(reader.nextString())
                                reader.endArray()
                                labels = values
                            } else reader.skipValue()
                        }
                        else -> reader.skipValue()
                    }
                }
                reader.endObject()
                val id = requireNotNull(candidateId) { "Candidate has no candidate_id" }
                if (id in selectedIds) {
                    selected.add(
                        CandidateLabels(id, requireNotNull(labels) { "Candidate has no labels" })
                    )
                }
            }
            selected
        }

    /** Same acceptance filter as the existing attribution DOM path; alternatives never qualify. */
    fun usedCandidateIds(input: Reader): Set<String> =
        JsonReader(input).use { reader ->
            val selected = linkedSetOf<String>()
            arrayField(reader, "decisions") {
                var candidateId: String? = null
                var speakerKind: String? = null
                var evidenced = false
                reader.beginObject()
                while (reader.hasNext()) {
                    when (reader.nextName()) {
                        "candidate_id" -> candidateId = reader.nextString()
                        "speaker_kind" -> speakerKind = reader.nextString()
                        "evidence" -> {
                            if (reader.peek() == JsonToken.BEGIN_ARRAY) {
                                reader.beginArray()
                                evidenced = reader.hasNext()
                                while (reader.hasNext()) reader.skipValue()
                                reader.endArray()
                            } else reader.skipValue()
                        }
                        else -> reader.skipValue()
                    }
                }
                reader.endObject()
                if (speakerKind == "candidate" && evidenced) {
                    selected.add(
                        requireNotNull(candidateId) { "Candidate decision has no candidate_id" }
                    )
                }
            }
            selected
        }

    private inline fun arrayField(reader: JsonReader, name: String, item: () -> Unit) {
        var found = false
        reader.beginObject()
        while (reader.hasNext()) {
            if (reader.nextName() == name) {
                require(!found) { "Artifact has duplicate $name arrays" }
                found = true
                reader.beginArray()
                while (reader.hasNext()) item()
                reader.endArray()
            } else reader.skipValue()
        }
        reader.endObject()
        require(found) { "Artifact has no $name array" }
        require(reader.peek() == JsonToken.END_DOCUMENT) { "Artifact has trailing JSON" }
    }

    private fun jsonValue(reader: JsonReader): Any =
        when (reader.peek()) {
            JsonToken.BEGIN_OBJECT -> {
                val value = JSONObject()
                reader.beginObject()
                while (reader.hasNext()) value.put(reader.nextName(), jsonValue(reader))
                reader.endObject()
                value
            }
            JsonToken.BEGIN_ARRAY -> {
                val value = JSONArray()
                reader.beginArray()
                while (reader.hasNext()) value.put(jsonValue(reader))
                reader.endArray()
                value
            }
            JsonToken.STRING -> reader.nextString()
            JsonToken.NUMBER -> reader.nextString().let { it.toLongOrNull() ?: it.toDouble() }
            JsonToken.BOOLEAN -> reader.nextBoolean()
            JsonToken.NULL -> {
                reader.nextNull()
                JSONObject.NULL
            }
            else -> error("Expected a JSON value")
        }
}
