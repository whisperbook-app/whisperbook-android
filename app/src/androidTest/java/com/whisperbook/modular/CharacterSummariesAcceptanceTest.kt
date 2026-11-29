package com.whisperbook.modular

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.whisperbook.modular.ui.StateReader
import java.io.Reader
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CharacterSummariesAcceptanceTest {
    @Test
    fun pagesPreserveCharacterOrderAndBindEveryReferenceField() {
        val json = snapshot((0 until 130).joinToString(",") { character("opaque-$it") })
        val ref = reference()
        val first = CharacterSummaries.read(ref, json.reader())
        assertEquals(CharacterSummaries.VIEW, first.getString("view_type"))
        assertFalse(first.getBoolean("reset_required"))
        assertEquals(64, first.getJSONArray("items").length())
        assertEquals(
            "opaque-0",
            first.getJSONArray("items").getJSONObject(0).getString("logical_character_id"),
        )
        val firstCursor = first.getJSONObject("next_cursor")
        assertEquals(64L, firstCursor.getLong("offset"))
        assertReference(ref, first.getJSONObject("cast_snapshot_ref"))
        assertReference(ref, firstCursor.getJSONObject("cast_snapshot_ref"))

        val second = CharacterSummaries.read(ref, json.reader(), firstCursor)
        assertEquals(64, second.getJSONArray("items").length())
        assertEquals(
            "opaque-64",
            second.getJSONArray("items").getJSONObject(0).getString("logical_character_id"),
        )
        assertEquals(128L, second.getJSONObject("next_cursor").getLong("offset"))
        val last = CharacterSummaries.read(ref, json.reader(), second.getJSONObject("next_cursor"))
        assertEquals(2, last.getJSONArray("items").length())
        assertEquals(
            "opaque-129",
            last.getJSONArray("items").getJSONObject(1).getString("logical_character_id"),
        )
        assertTrue(last.isNull("next_cursor"))
        assertFalse(last.getBoolean("reset_required"))
        assertEquals(5, firstCursor.getJSONObject("cast_snapshot_ref").length())
        assertEquals(
            9007199254740991L,
            firstCursor.getJSONObject("cast_snapshot_ref").getLong("byte_length"),
        )
    }

    @Test
    fun unicodeLabelsOptionalVoiceAndEmptyCollectionsRemainExact() {
        val json =
            snapshot(
                """{"voice_id":"voix-É😺","anchors":[{},{}],"labels":["Élodie","E\\n","مرحبا 😺","Élodie"],"logical_character_id":"opaque-\u00e9/😺"},
                {"labels":[],"logical_character_id":"second","anchors":[]}"""
            )
        val rows = CharacterSummaries.read(reference(), json.reader()).getJSONArray("items")
        val row = rows.getJSONObject(0)
        assertEquals(CharacterSummaries.ROW_VIEW, row.getString("view_type"))
        assertEquals("opaque-é/😺", row.getString("logical_character_id"))
        assertEquals(
            listOf("Élodie", "E\\n", "مرحبا 😺", "Élodie"),
            strings(row.getJSONArray("aliases")),
        )
        assertEquals("voix-É😺", row.getString("voice_id"))
        assertEquals(2L, row.getLong("anchor_count"))
        assertFalse(row.has("anchors"))
        assertFalse(row.has("labels"))
        assertFalse(row.has("schema_id"))
        assertEquals(0, rows.getJSONObject(1).getJSONArray("aliases").length())
        assertEquals(0L, rows.getJSONObject(1).getLong("anchor_count"))
        assertFalse(rows.getJSONObject(1).has("voice_id"))
        val empty = CharacterSummaries.read(reference(), snapshot("").reader())
        assertEquals(0, empty.getJSONArray("items").length())
        assertTrue(empty.isNull("next_cursor"))
    }

    @Test
    fun cursorChangesResetEmptyInsteadOfReusingOffsetOrRetainedAuthority() {
        val json = snapshot("${character("first")},${character("second")}")
        val ref = reference()
        val cursor =
            CharacterSummaries.read(ref, json.reader(), maxItems = 1).getJSONObject("next_cursor")
        val changes =
            listOf(
                "sha256" to "b".repeat(64),
                "byte_length" to 123L,
                "media_type" to "application/other+json",
                "schema_id" to "whisperbook.other",
                "schema_version" to 2,
            )
        changes.forEach { (field, value) ->
            val changed = JSONObject(cursor.toString())
            changed.getJSONObject("cast_snapshot_ref").put(field, value)
            assertReset(CharacterSummaries.read(ref, json.reader(), changed))
        }
        val freshRef = reference().put("sha256", "c".repeat(64))
        assertReset(CharacterSummaries.read(freshRef, json.reader(), cursor))
        val fresh = CharacterSummaries.read(freshRef, snapshot(character("new-authority")).reader())
        assertEquals(
            "new-authority",
            fresh.getJSONArray("items").getJSONObject(0).getString("logical_character_id"),
        )
        assertEquals("c".repeat(64), fresh.getJSONObject("cast_snapshot_ref").getString("sha256"))
        // The returned reference and cursor are independent values, not the caller's mutable
        // object.
        ref.put("sha256", "d".repeat(64))
        assertEquals("a".repeat(64), cursor.getJSONObject("cast_snapshot_ref").getString("sha256"))
    }

    @Test
    fun largeAnchorTreesBeforeIdsAreCountedWithoutBecomingSummaryData() {
        var anchorsGenerated = 0
        val input =
            ChunkReader(
                sequence {
                        yield("""{"characters":[{"anchors":[""")
                        repeat(20_000) { index ->
                            if (index > 0) yield(",")
                            anchorsGenerated++
                            yield(
                                """{"block_id":"b-$index","range":{"start":0,"end":16},"ignored":{"characters":[{"logical_character_id":"spoof","labels":["spoof"]}],"text":"${"ignored text ".repeat(128)}"}}"""
                            )
                        }
                        yield(
                            """],"labels":["Élodie 😺","Élodie 😺"],"voice_id":"voice-last","logical_character_id":"id-last"},${character("second")}],"bindings":[],"redirects":[],"revision_id":"r","schema_version":1,"schema_id":"whisperbook.cast_snapshot"}"""
                        )
                    }
                    .iterator()
            )
        val page = CharacterSummaries.read(reference(), input, maxItems = 1)
        assertTrue(input.closed)
        assertEquals(20_000, anchorsGenerated)
        assertTrue(input.charactersRead > 20_000_000L)
        val row = page.getJSONArray("items").getJSONObject(0)
        assertEquals(20_000L, row.getLong("anchor_count"))
        assertEquals("id-last", row.getString("logical_character_id"))
        assertEquals(listOf("Élodie 😺", "Élodie 😺"), strings(row.getJSONArray("aliases")))
        assertEquals("voice-last", row.getString("voice_id"))
        assertTrue(page.toString().length < 1500)
        assertFalse(page.toString().contains("spoof"))
        assertEquals(1L, page.getJSONObject("next_cursor").getLong("offset"))
    }

    @Test
    fun summaryStringBudgetCoversIdsAliasesVoicesAndTheEntirePageWithoutTruncation() {
        fun row(id: String = "id", label: String = "label", voice: String? = null) =
            JSONObject()
                .put("logical_character_id", id)
                .put("labels", JSONArray().put(label))
                .put("anchors", JSONArray())
                .apply { if (voice != null) put("voice_id", voice) }
                .toString()

        val oversizedAlias = "😺".repeat(32_769)
        listOf(
                row(label = oversizedAlias),
                row(id = "i".repeat(CharacterSummaries.MAX_SUMMARY_STRING_BYTES + 1)),
                row(voice = "v".repeat(CharacterSummaries.MAX_SUMMARY_STRING_BYTES + 1)),
                "${row(label = "é".repeat(33_000))},${row(label = "é".repeat(33_000))}",
            )
            .forEach { rows ->
                val input = ChunkReader(sequenceOf(snapshot(rows)).iterator())
                val failure =
                    runCatching { CharacterSummaries.read(reference(), input) }.exceptionOrNull()
                assertNotNull("Oversized presentation strings must fail, never truncate", failure)
                assertTrue(failure!!.message!!.startsWith("resource_exhausted:"))
                assertTrue(input.closed)
            }
        val exactLabel = "é".repeat(32_700)
        val page =
            CharacterSummaries.read(
                reference(),
                snapshot("${row(label = exactLabel)},${row(label = exactLabel)}").reader(),
            )
        assertEquals(2, page.getJSONArray("items").length())
        repeat(2) { index ->
            assertEquals(
                exactLabel,
                page.getJSONArray("items").getJSONObject(index).getJSONArray("aliases").getString(0),
            )
        }
    }

    @Test
    fun repeatedEmptyLabelsExhaustThePresentationBudgetBeforeTheLazyArrayFinishes() {
        var labelsGenerated = 0
        val input =
            ChunkReader(
                sequence {
                        yield(
                            """{"schema_id":"whisperbook.cast_snapshot","schema_version":1,"characters":[{"logical_character_id":"empty-labels","anchors":[],"labels":["""
                        )
                        repeat(1_000_000) { index ->
                            if (index > 0) yield(",")
                            labelsGenerated++
                            yield("\"\"")
                        }
                        yield("]}]}")
                    }
                    .iterator()
            )
        val failure = runCatching { CharacterSummaries.read(reference(), input) }.exceptionOrNull()
        assertNotNull("An unbounded empty-label array must fail, never truncate", failure)
        assertTrue(failure!!.message!!.startsWith("resource_exhausted:"))
        assertTrue(input.closed)
        assertTrue(labelsGenerated in 64_000..65_536)
    }

    @Test
    fun envelopeIsVerifiedEvenWhenAfterCharactersOrWhenCursorRequiresReset() {
        val ref = reference()
        val cursor =
            JSONObject()
                .put("cast_snapshot_ref", reference().put("sha256", "b".repeat(64)))
                .put("offset", 1)
        listOf(
                """{"characters":[],"schema_id":"whisperbook.other","schema_version":1}""",
                """{"characters":[],"schema_id":"whisperbook.cast_snapshot","schema_version":2}""",
                """{"characters":[],"schema_version":1}""",
                """{"characters":[],"schema_id":"whisperbook.cast_snapshot"}""",
                """{"schema_id":"whisperbook.cast_snapshot","schema_version":1}""",
                snapshot(character("one")) + "{}",
                """{"schema_id":"whisperbook.cast_snapshot","schema_version":1,"characters":[],"characters":[]}""",
            )
            .forEach { json ->
                assertTrue(runCatching { CharacterSummaries.read(ref, json.reader()) }.isFailure)
                assertTrue(
                    runCatching { CharacterSummaries.read(ref, json.reader(), cursor) }.isFailure
                )
            }
    }

    @Test
    fun malformedCursorsResetAndPageLimitIsEnforced() {
        val ref = reference()
        val json = snapshot(character("one"))
        val cursor = JSONObject().put("cast_snapshot_ref", reference()).put("offset", 0)
        listOf(-1, 0.5, "1", JSONObject.NULL, 2).forEach { offset ->
            assertReset(
                CharacterSummaries.read(
                    ref,
                    json.reader(),
                    JSONObject(cursor.toString()).put("offset", offset),
                )
            )
        }
        assertReset(
            CharacterSummaries.read(
                ref,
                json.reader(),
                JSONObject(cursor.toString()).put("extra", true),
            )
        )
        val partial = JSONObject(cursor.toString())
        partial.getJSONObject("cast_snapshot_ref").remove("media_type")
        assertReset(CharacterSummaries.read(ref, json.reader(), partial))
        listOf(0, -1, 65).forEach { limit ->
            assertTrue(
                runCatching { CharacterSummaries.read(ref, json.reader(), maxItems = limit) }
                    .isFailure
            )
        }
        val atEnd =
            CharacterSummaries.read(
                ref,
                json.reader(),
                JSONObject(cursor.toString()).put("offset", 1),
            )
        assertFalse(atEnd.getBoolean("reset_required"))
        assertEquals(0, atEnd.getJSONArray("items").length())
        assertTrue(atEnd.isNull("next_cursor"))
    }

    /**
     * "Said the doctor" four times, each with Mr. Losberne as the ranker's alternative: the People
     * page asks once. After "Same person" (the one re-bind the Conductor then applies to the cast
     * snapshot) the page lists one Mr. Losberne, the doctor's row is gone, and the question too.
     */
    @Test
    fun confirmingASuggestionLeavesOneMrLosberneAndNoDoctor() {
        val attribution =
            JSONObject()
                .put(
                    "decisions",
                    JSONArray(
                        (1..4).map {
                            JSONObject()
                                .put("span_id", "s$it")
                                .put("speaker_kind", "candidate")
                                .put("candidate_id", "cand-doctor")
                                .put("confidence", JSONObject.NULL)
                                .put(
                                    "alternatives",
                                    JSONArray()
                                        .put(
                                            JSONObject()
                                                .put("candidate_id", "cand-losberne")
                                                .put("confidence", 0.8)
                                        ),
                                )
                        }
                    ),
                )
        val decisions = SamePerson.decisions(attribution)
        val suggestions =
            suggestions(decisions, setOf("cand-doctor"), setOf("cand-losberne"))
        assertEquals(listOf(Suggestion("cand-doctor", "cand-losberne", 4, 4)), suggestions)

        val labels = mapOf("cand-losberne" to "Mr. Losberne", "cand-doctor" to "the doctor")
        fun character(name: String) =
            JSONObject().put("aliases", JSONArray().put(name)).put("voice_id", "v")
        val view =
            JSONObject()
                .put(
                    "characters",
                    JSONObject()
                        .put("character-cand-losberne", character("Mr. Losberne"))
                        .put("character-cand-doctor", character("the doctor")),
                )
                .put("utterances", JSONArray())
        fun listed(bindings: Map<String, String>) =
            StateReader.people(view, true, null, SamePerson.boundCharacters(bindings)).map {
                it.name
            }

        val before =
            mapOf(
                "cand-losberne" to "character-cand-losberne",
                "cand-doctor" to "character-cand-doctor",
            )
        assertEquals(listOf("Mr. Losberne", "the doctor"), listed(before))
        val asked = SamePerson.asks(suggestions, before, labels) { true }
        assertEquals("Mr. Losberne", asked.getValue("character-cand-doctor").namedName)

        val sent = mutableListOf<JSONObject>()
        SamePerson.rebind(
            { kind, payload ->
                assertEquals("accept_cast", kind)
                sent.add(payload)
            },
            { 3L },
            reference(),
            "cand-doctor",
            before.getValue("cand-losberne"),
            listOf("the doctor"),
        )
        assertEquals(1, sent.single().getJSONArray("characters").length())
        val after = before + ("cand-doctor" to before.getValue("cand-losberne"))
        assertEquals(listOf("Mr. Losberne"), listed(after))
        assertTrue(SamePerson.asks(suggestions, after, labels) { true }.isEmpty())
    }

    private fun snapshot(rows: String) =
        """{"schema_id":"whisperbook.cast_snapshot","schema_version":1,"revision_id":"r","characters":[$rows],"bindings":[],"redirects":[]}"""

    private fun character(id: String) =
        """{"logical_character_id":"$id","labels":["Label $id"],"anchors":[]}"""

    private fun reference() =
        JSONObject()
            .put("schema_id", "whisperbook.cast_snapshot")
            .put("schema_version", 1)
            .put("sha256", "a".repeat(64))
            .put("media_type", "application/json")
            .put("byte_length", 9007199254740991L)

    private fun assertReference(expected: JSONObject, actual: JSONObject) {
        assertEquals(5, actual.length())
        expected.keys().forEach { assertEquals(expected.get(it), actual.get(it)) }
    }

    private fun assertReset(page: JSONObject) {
        assertTrue(page.getBoolean("reset_required"))
        assertEquals(0, page.getJSONArray("items").length())
        assertTrue(page.isNull("next_cursor"))
    }

    private fun strings(array: JSONArray) = (0 until array.length()).map { array.getString(it) }

    /**
     * Supplies only a chunk at a time, so the large fixture cannot hide a full-input allocation.
     */
    private class ChunkReader(private val chunks: Iterator<String>) : Reader() {
        private var chunk = ""
        private var position = 0
        var charactersRead = 0L
            private set

        var closed = false
            private set

        override fun read(buffer: CharArray, offset: Int, length: Int): Int {
            check(!closed)
            if (length == 0) return 0
            while (position == chunk.length) {
                if (!chunks.hasNext()) return -1
                chunk = chunks.next()
                position = 0
            }
            val count = minOf(length, chunk.length - position)
            chunk.toCharArray(buffer, offset, position, position + count)
            position += count
            charactersRead += count
            return count
        }

        override fun close() {
            closed = true
        }
    }
}
