package com.whisperbook.modular

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class DescriptionSuggestionsTest {
    private val named = setOf("N1", "N2")

    private fun lines(d: String, n: Int, vararg votes: Pair<String, Double?>?) =
        (0 until n).map { i ->
            Decision(d, votes.getOrNull(i)?.let { listOf(it) } ?: emptyList())
        }

    private fun same(d: String, n: Int, id: String, p: Double?) =
        (0 until n).map { Decision(d, listOf(id to p)) }

    private fun run(decisions: List<Decision>, desc: Set<String> = setOf("D1", "D2")) =
        suggestions(decisions, desc, named)

    @Test
    fun fourOfFourAtPointSixSuggests() {
        assertEquals(listOf(Suggestion("D1", "N1", 4, 4)), run(same("D1", 4, "N1", 0.6)))
    }

    @Test
    fun twoVotesAreTooFew() {
        assertTrue(run(same("D1", 2, "N1", 0.9)).isEmpty())
    }

    @Test
    fun threeOfFiveIsBelowShare() {
        assertTrue(run(same("D1", 3, "N1", 0.9) + lines("D1", 2)).isEmpty())
    }

    @Test
    fun belowHalfIsNoVote() {
        assertTrue(run(same("D1", 4, "N1", 0.49)).isEmpty())
    }

    @Test
    fun votesForADescriptionIdAreIgnored() {
        assertTrue(run(same("D1", 4, "D2", 0.9)).isEmpty())
    }

    @Test
    fun orderedByLinesThenDescription() {
        val out =
            run(same("D2", 5, "N1", 0.9) + same("D1", 3, "N2", 0.9) + same("D3", 3, "N1", 0.9),
                setOf("D1", "D2", "D3"))
        assertEquals(listOf("D2", "D1", "D3"), out.map { it.description })
    }

    @Test
    fun threeOfFourIsOnTheBoundary() {
        assertEquals(
            listOf(Suggestion("D1", "N1", 3, 4)),
            run(same("D1", 3, "N1", 0.7) + lines("D1", 1)),
        )
    }

    @Test
    fun exactlyHalfCounts() {
        assertEquals(1, run(same("D1", 3, "N1", 0.5)).size)
    }

    @Test
    fun splitVotesGiveNone() {
        assertTrue(run(same("D1", 2, "N1", 0.9) + same("D1", 2, "N2", 0.9)).isEmpty())
    }

    @Test
    fun weakVotesStayInTheDenominator() {
        // 3 strong votes + 1 weak: 3/4 passes; with 2 weak: 3/5 fails.
        assertEquals(1, run(same("D1", 3, "N1", 0.9) + same("D1", 1, "N1", 0.2)).size)
        assertTrue(run(same("D1", 3, "N1", 0.9) + same("D1", 2, "N1", 0.2)).isEmpty())
    }

    @Test
    fun nullConfidenceIsNotAVote() {
        assertTrue(run(same("D1", 4, "N1", null)).isEmpty())
    }

    @Test
    fun otherCandidatesAndNullIdsAreNotLines() {
        val extra = listOf(Decision(null, emptyList()), Decision("N2", emptyList()))
        assertEquals(1, run(same("D1", 3, "N1", 0.9) + extra).size)
    }

    // descriptionIds

    private fun mentionSet(vararg kinds: Pair<String, String>) =
        JSONObject()
            .put(
                "mentions",
                JSONArray(
                    kinds.map { JSONObject().put("mention_id", it.first).put("kind", it.second) }
                ),
            )

    private fun candidate(id: String, vararg ev: Pair<String, String>) =
        JSONObject()
            .put("candidate_id", id)
            .put(
                "evidence",
                JSONArray(
                    ev.map {
                        JSONObject()
                            .put("mentions", JSONObject().put("sha256", it.first))
                            .put("mention_id", it.second)
                    }
                ),
            )

    @Test
    fun descriptionIdsAreCandidatesWithOnlyDescriptionEvidence() {
        val candidates =
            JSONObject()
                .put(
                    "candidates",
                    JSONArray(
                        listOf(
                            candidate("D", "s1" to "m1", "s2" to "m1"),
                            candidate("N", "s1" to "m2"),
                            candidate("P", "s1" to "m1", "s1" to "m2"),
                            candidate("E"),
                            candidate("U", "s9" to "m1"),
                        )
                    ),
                )
        val sets =
            mapOf(
                "s1" to mentionSet("m1" to "description", "m2" to "name"),
                "s2" to mentionSet("m1" to "description"),
            )
        assertEquals(setOf("D"), descriptionIds(candidates, sets))
    }
}
