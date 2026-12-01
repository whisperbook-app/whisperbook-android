package com.whisperbook.modular

import com.whisperbook.modular.ui.Line
import com.whisperbook.modular.ui.SpeakerSheet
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

    private fun character(id: String, name: String) =
        JSONObject().put("aliases", JSONArray().put(name)).put("voice_id", "v-$id")

    private fun snapshotOf(vararg who: Pair<String, String>): JSONObject =
        JSONObject()
            .put(
                "characters",
                JSONObject().also { o -> who.forEach { (id, name) -> o.put(id, character(id, name)) } },
            )
            .put("utterances", JSONArray())

    @Test
    fun a_character_bound_to_nothing_is_not_listed_but_one_the_read_never_saw_is() {
        val snapshot = snapshotOf("character-N" to "Mr. Losberne", "character-D" to "the doctor")
        // Before the confirm both are bound: nobody is an orphan.
        val before = mapOf("cand-losberne" to "character-N", "cand-doctor" to "character-D")
        val seen = listOf("character-N", "character-D")
        assertEquals(emptySet<String>(), SamePerson.orphans(seen, before))
        // After the re-bind nothing is bound to character-D any more.
        val after = mapOf("cand-losberne" to "character-N", "cand-doctor" to "character-N")
        val orphans = SamePerson.orphans(seen, after)
        assertEquals(setOf("character-D"), orphans)
        assertEquals(
            listOf("character-N"),
            StateReader.people(snapshot, true, null, orphans).map { it.id },
        )
        // With the bindings unknown (none read), nobody is an orphan.
        assertEquals(emptySet<String>(), SamePerson.orphans(seen, emptyMap()))
    }

    @Test
    fun a_character_accepted_after_the_facts_were_read_stays_listed_on_people_and_the_sheet() {
        val store = Store()
        val book = fixture(store)
        val bound =
            SamePerson.resolve(
                mapOf(
                    "cand-doctor" to SamePerson.Bound("character-N", "cand-doctor", ref("cands")),
                    "cand-losberne" to SamePerson.Bound("character-N", "cand-losberne", ref("cands")),
                ),
                store.objects.getValue("cands"),
                "cands",
            ) { store.objects[it.getString("sha256")] }
        // The read saw N and D; D has nothing bound to it.
        val facts = SamePerson.facts(book, store.read, bound, listOf("character-N", "character-D"))
        assertEquals(setOf("character-D"), facts.orphans)
        // Preparation then accepts a new chapter's character: the facts do not know it.
        val snapshot =
            snapshotOf("character-N" to "Mr. Losberne", "character-D" to "the doctor", "character-new" to "Fagin")
        assertEquals(
            setOf("character-N", "character-new"),
            StateReader.people(snapshot, true, null, facts.orphans).map { it.id }.toSet(),
        )
        // And the speaker sheet over a line says the same.
        val lines = listOf(line("u1", "character-new"))
        val model =
            SpeakerSheet.build("u1", lines, StateReader.people(snapshot, true, "u1", facts.orphans))!!
        assertTrue(model.choices.any { it.id == "character-new" && it.selected })
    }

    private fun line(id: String, speaker: String) =
        Line(
            key = id,
            id = id,
            chapterId = "c1",
            blockId = null,
            text = "Hello.",
            speakerId = speaker,
            recorded = true,
            heard = true,
        )

    @Test
    fun only_a_named_character_the_listener_has_met_is_asked_about() {
        val suggestion = Suggestion("cand-doctor", "cand-losberne", votes = 4, lines = 4)
        val bindings = mapOf("cand-doctor" to "character-D", "cand-losberne" to "character-N")
        val labels = mapOf("cand-losberne" to "Mr. Losberne")
        val unmet = SamePerson.asks(listOf(suggestion), bindings, labels, met = { it != "character-N" }) { true }
        assertTrue(unmet.isEmpty())
        val met = SamePerson.asks(listOf(suggestion), bindings, labels, met = { it == "character-N" }) { true }
        assertEquals(setOf("character-D"), met.keys)
    }

    @Test
    fun undo_binds_the_description_back_to_its_own_character_and_is_not_asked_again() {
        // Confirmed: the description is bound to N, remembered with the character it had.
        var confirmedStore = emptySet<String>()
        var declinedStore = emptySet<String>()
        val confirmed = SamePersonConfirmed({ confirmedStore }, { confirmedStore = it })
        val declines = SamePersonDeclines({ declinedStore }, { declinedStore = it })
        confirmed.confirm("b1", "s1", "cand-doctor", "character-cand-doctor")
        assertEquals(mapOf("cand-doctor" to "character-cand-doctor"), confirmed.confirmed("b1", "s1"))
        assertTrue(confirmed.confirmed("b2", "s1").isEmpty())
        assertTrue(confirmed.confirmed("b1", "s2").isEmpty())

        val merged = mapOf("cand-doctor" to "character-N", "cand-losberne" to "character-N")
        val labels = mapOf("cand-doctor" to "the doctor", "cand-losberne" to "Mr. Losberne")
        val also = SamePerson.alsoSpeaksAs(confirmed.confirmed("b1", "s1").keys, merged, labels)
        assertEquals(mapOf("character-N" to listOf(SamePerson.Also("cand-doctor", "the doctor"))), also)
        val seen = listOf("character-N", "character-cand-doctor")
        assertEquals(setOf("character-cand-doctor"), SamePerson.orphans(seen, merged))

        // Undo: the same path as a confirm, the logical id reversed.
        val sent = mutableListOf<Pair<String, JSONObject>>()
        SamePerson.rebind(
            send = { kind, payload -> sent.add(kind to payload) },
            revision = { 3L },
            castCandidates = cast,
            description = "cand-doctor",
            namedLogicalId = confirmed.confirmed("b1", "s1").getValue("cand-doctor"),
        )
        confirmed.forget("b1", "s1", "cand-doctor")
        declines.decline("b1", "s1", "cand-doctor")

        val (kind, payload) = sent.single()
        assertEquals("accept_cast", kind)
        val binding = payload.getJSONArray("characters").getJSONObject(0)
        assertEquals("cand-doctor", binding.getString("candidate_id"))
        assertEquals("character-cand-doctor", binding.getString("logical_character_id"))
        assertEquals(0, binding.getJSONArray("aliases").length())
        assertFalse(binding.has("confirmed_merge"))
        assertFalse(payload.has("confirmed_merge"))
        assertTrue(confirmed.confirmed("b1", "s1").isEmpty())
        assertTrue(declines.declined("b1", "s1", "cand-doctor"))
        // The facts reloaded: the description is bound to its own character again, no orphan, no line.
        val split = mapOf("cand-doctor" to "character-cand-doctor", "cand-losberne" to "character-N")
        assertEquals(emptySet<String>(), SamePerson.orphans(seen, split))
        assertTrue(SamePerson.alsoSpeaksAs(confirmed.confirmed("b1", "s1").keys, split, labels).isEmpty())
        // And the question is not asked again.
        val suggestion = Suggestion("cand-doctor", "cand-losberne", votes = 4, lines = 4)
        assertTrue(
            SamePerson.asks(listOf(suggestion), split, labels) { !declines.declined("b1", "s1", it) }.isEmpty()
        )
    }

    @Test
    fun a_confirmed_description_no_longer_merged_shows_no_line() {
        val labels = mapOf("cand-doctor" to "the doctor")
        val alone = mapOf("cand-doctor" to "character-D", "cand-losberne" to "character-N")
        assertTrue(SamePerson.alsoSpeaksAs(setOf("cand-doctor"), alone, labels).isEmpty())
    }

    @Test
    fun retrying_runs_again_after_a_lost_race_and_gives_up_after_the_last_attempt() {
        var calls = 0
        val paused = mutableListOf<Int>()
        val value =
            SamePerson.retrying(3, { paused.add(it) }) {
                if (++calls < 3) throw IllegalStateException("revision_conflict") else "done"
            }
        assertEquals("done", value)
        assertEquals(listOf(0, 1), paused)
        calls = 0
        try {
            SamePerson.retrying(3) {
                calls++
                throw IllegalStateException("still lost")
            }
            fail()
        } catch (e: IllegalStateException) {
            assertEquals(3, calls)
        }
        // Anything else is not a race: no second attempt.
        calls = 0
        try {
            SamePerson.retrying(3) {
                calls++
                throw IllegalArgumentException("bad")
            }
            fail()
        } catch (e: IllegalArgumentException) {
            assertEquals(1, calls)
        }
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
