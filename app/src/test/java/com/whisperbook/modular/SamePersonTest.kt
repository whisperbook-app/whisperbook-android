package com.whisperbook.modular

import com.whisperbook.modular.ui.StateReader
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/**
 * "Same person as Mr. Losberne?": a description ("the doctor") that the ranker named N three times
 * in four is asked about under its row. Yes re-binds only that candidate; no is remembered.
 */
class SamePersonTest {
    private val cast =
        JSONObject()
            .put("schema_id", "whisperbook.cast_candidates")
            .put("schema_version", 1)
            .put("sha256", "c".repeat(64))
            .put("media_type", "application/json")
            .put("byte_length", 100)

    @Test
    fun confirm_rebinds_only_the_description_candidate() {
        val sent = mutableListOf<Pair<String, JSONObject>>()
        SamePerson.rebind(
            send = { kind, payload -> sent.add(kind to payload) },
            revision = { 7L },
            castCandidates = cast,
            description = "cand-doctor",
            namedLogicalId = "character-cand-losberne",
            aliases = listOf("the doctor"),
        )
        assertEquals(1, sent.size)
        val (kind, payload) = sent.single()
        assertEquals("accept_cast", kind)
        assertEquals(cast.toString(), payload.getJSONObject("proposal").toString())
        assertEquals(7L, payload.getLong("base_revision"))
        val characters = payload.getJSONArray("characters")
        assertEquals(1, characters.length())
        val binding = characters.getJSONObject(0)
        assertEquals("cand-doctor", binding.getString("candidate_id"))
        assertEquals("character-cand-losberne", binding.getString("logical_character_id"))
        assertFalse(binding.has("confirmed_merge"))
        assertFalse(payload.has("confirmed_merge"))
    }

    @Test
    fun declined_suggestion_is_never_shown_again() {
        // The preferences file outlives the library: a reload makes a new SamePersonDeclines over it.
        var stored = emptySet<String>()
        fun declines() = SamePersonDeclines({ stored }, { stored = it })
        val suggestion = Suggestion("cand-doctor", "cand-losberne", votes = 4, lines = 4)
        val bindings = mapOf("cand-doctor" to "character-cand-doctor", "cand-losberne" to "character-cand-losberne")
        val labels = mapOf("cand-losberne" to "Mr. Losberne")
        fun asks(book: String, sha: String, d: SamePersonDeclines) =
            SamePerson.asks(listOf(suggestion), bindings, labels) { !d.declined(book, sha, it) }

        assertEquals(setOf("character-cand-doctor"), asks("b1", "s1", declines()).keys)
        assertEquals("Mr. Losberne", asks("b1", "s1", declines()).getValue("character-cand-doctor").namedName)

        declines().decline("b1", "s1", "cand-doctor")
        assertTrue(declines().declined("b1", "s1", "cand-doctor"))
        // Across a reload of the library, still none.
        assertTrue(asks("b1", "s1", declines()).isEmpty())
        // Another book, or another analysis of the same book, is a new question.
        assertEquals(1, asks("b2", "s1", declines()).size)
        assertEquals(1, asks("b1", "s2", declines()).size)
    }

    @Test
    fun a_confirmed_or_unbound_description_is_not_asked_about() {
        val suggestion = Suggestion("cand-doctor", "cand-losberne", votes = 4, lines = 4)
        val labels = mapOf("cand-losberne" to "Mr. Losberne")
        // Already the same character: confirmed.
        val same = mapOf("cand-doctor" to "character-N", "cand-losberne" to "character-N")
        assertTrue(SamePerson.asks(listOf(suggestion), same, labels) { true }.isEmpty())
        // The named one is not accepted yet: nothing to be the same as.
        val partial = mapOf("cand-doctor" to "character-D")
        assertTrue(SamePerson.asks(listOf(suggestion), partial, labels) { true }.isEmpty())
    }

    @Test
    fun unbound_character_is_not_listed() {
        fun character(id: String, name: String) =
            JSONObject().put("aliases", JSONArray().put(name)).put("voice_id", "v-$id")
        val snapshot =
            JSONObject()
                .put(
                    "characters",
                    JSONObject()
                        .put("character-N", character("n", "Mr. Losberne"))
                        .put("character-D", character("d", "the doctor")),
                )
                .put("utterances", JSONArray())
        // Before the confirm both are bound.
        val before = mapOf("cand-losberne" to "character-N", "cand-doctor" to "character-D")
        assertEquals(
            listOf("character-N", "character-D"),
            StateReader.people(snapshot, true, null, SamePerson.boundCharacters(before)).map { it.id },
        )
        // After the re-bind nothing is bound to character-D any more.
        val after = mapOf("cand-losberne" to "character-N", "cand-doctor" to "character-N")
        assertEquals(
            listOf("character-N"),
            StateReader.people(snapshot, true, null, SamePerson.boundCharacters(after)).map { it.id },
        )
        // With the bindings unknown (none read), nobody is hidden.
        assertEquals(2, StateReader.people(snapshot, true, null, SamePerson.boundCharacters(emptyMap())).size)
    }
}
