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
        // "the doctor" must not become a name of Mr. Losberne's: no aliases travel.
        assertEquals(0, binding.getJSONArray("aliases").length())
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

    private fun ref(sha: String) =
        JSONObject()
            .put("schema_id", "x")
            .put("schema_version", 1)
            .put("sha256", sha)
            .put("media_type", "application/json")
            .put("byte_length", 1)

    private fun evidence(set: String, mention: String) =
        JSONArray().put(JSONObject().put("mentions", ref(set)).put("mention_id", mention))

    /** A fake store: the book, its candidates, two mention sets and one chapter's attribution. */
    private class Store {
        val objects = mutableMapOf<String, JSONObject>()
        fun put(sha: String, value: JSONObject) = value.also { objects[sha] = it }
        val read: (JSONObject) -> JSONObject = { objects.getValue(it.getString("sha256")) }
    }

    private fun fixture(store: Store): JSONObject {
        store.put(
            "m-doctor",
            JSONObject()
                .put("mentions", JSONArray().put(JSONObject().put("mention_id", "d1").put("kind", "description"))),
        )
        store.put(
            "m-losberne",
            JSONObject()
                .put("mentions", JSONArray().put(JSONObject().put("mention_id", "n1").put("kind", "name"))),
        )
        store.put(
            "cands",
            JSONObject()
                .put(
                    "candidates",
                    JSONArray()
                        .put(
                            JSONObject()
                                .put("candidate_id", "cand-doctor")
                                .put("labels", JSONArray().put("the doctor"))
                                .put("evidence", evidence("m-doctor", "d1"))
                        )
                        .put(
                            JSONObject()
                                .put("candidate_id", "cand-losberne")
                                .put("labels", JSONArray().put("Mr. Losberne"))
                                .put("evidence", evidence("m-losberne", "n1"))
                        ),
                ),
        )
        fun decision(n: Int) =
            JSONObject()
                .put("span_id", "s$n")
                .put("speaker_kind", "candidate")
                .put("candidate_id", "cand-doctor")
                .put("confidence", JSONObject.NULL)
                .put(
                    "alternatives",
                    JSONArray()
                        .put(JSONObject().put("candidate_id", "cand-losberne").put("confidence", 0.7)),
                )
        store.put("attr", JSONObject().put("decisions", JSONArray((1..4).map { decision(it) })))
        return JSONObject()
            .put("candidates", ref("cands"))
            .put("chapter_plans", JSONArray().put(JSONObject().put("chapter_id", "c1").put("attribution", ref("attr"))))
    }

    @Test
    fun facts_reads_the_suggestion_from_the_books_artifacts() {
        val store = Store()
        val book = fixture(store)
        val bound =
            SamePerson.resolve(
                mapOf(
                    "cand-doctor" to SamePerson.Bound("character-D", "cand-doctor", ref("cands")),
                    "cand-losberne" to SamePerson.Bound("character-N", "cand-losberne", ref("cands")),
                ),
                store.objects.getValue("cands"),
                "cands",
            ) { store.objects[it.getString("sha256")] }
        val facts = SamePerson.facts(book, store.read, bound)
        assertEquals(listOf(Suggestion("cand-doctor", "cand-losberne", 4, 4)), facts.suggestions)
        val asks = SamePerson.asks(facts.suggestions, facts.bindings, facts.labels) { true }
        assertEquals(setOf("character-D"), asks.keys)
        assertEquals("Mr. Losberne", asks.getValue("character-D").namedName)
        // Yes: one accept_cast for the description's own binding.
        val sent = mutableListOf<JSONObject>()
        SamePerson.confirm({ _, p -> sent.add(p) }, { 5L }, bound, "cand-doctor", "cand-losberne")
        assertEquals("character-N", sent.single().getJSONArray("characters").getJSONObject(0).getString("logical_character_id"))
    }

    @Test
    fun a_description_accepted_under_a_reconciled_proposal_is_still_asked_about_and_rebound_under_it() {
        val store = Store()
        val book = fixture(store)
        // Chapter 5's reconciliation renumbered the description: the Conductor holds it as
        // "cand-doctor-r2" under a proposal of its own, with the same evidence.
        store.put(
            "reconciled",
            JSONObject()
                .put(
                    "candidates",
                    JSONArray()
                        .put(
                            JSONObject()
                                .put("candidate_id", "cand-doctor-r2")
                                .put("labels", JSONArray().put("the doctor"))
                                .put("evidence", evidence("m-doctor", "d1"))
                        ),
                ),
        )
        val raw =
            mapOf(
                "cand-doctor-r2" to SamePerson.Bound("character-cand-doctor", "cand-doctor-r2", ref("reconciled")),
                "cand-losberne" to SamePerson.Bound("character-N", "cand-losberne", ref("cands")),
            )
        val bound =
            SamePerson.resolve(raw, store.objects.getValue("cands"), "cands") {
                store.objects[it.getString("sha256")]
            }
        // Keyed by the id the attributions use...
        assertEquals(setOf("cand-doctor", "cand-losberne"), bound.keys)
        val facts = SamePerson.facts(book, store.read, bound)
        assertEquals(setOf("character-cand-doctor"), SamePerson.asks(facts.suggestions, facts.bindings, facts.labels) { true }.keys)
        // ...and yes uses the id and the proposal the binding has.
        val sent = mutableListOf<JSONObject>()
        SamePerson.confirm({ _, p -> sent.add(p) }, { 9L }, bound, "cand-doctor", "cand-losberne")
        val payload = sent.single()
        assertEquals("reconciled", payload.getJSONObject("proposal").getString("sha256"))
        assertEquals("cand-doctor-r2", payload.getJSONArray("characters").getJSONObject(0).getString("candidate_id"))
    }
}
