package com.whisperbook.modular

import org.json.JSONObject

/** One attributed line: its candidate and the ranker's alternatives as (candidate id, confidence). */
data class Decision(val candidateId: String?, val alternatives: List<Pair<String, Double?>>)

/** "Description [description] is probably named [named]": [votes] of [lines] lines said so. */
data class Suggestion(val description: String, val named: String, val votes: Int, val lines: Int)

private const val MIN_CONFIDENCE = 0.5
private const val MIN_VOTES = 3
private const val MIN_SHARE = 0.75

/**
 * A vote is an alternative with confidence >= 0.5 for a named candidate. A description D gets a
 * suggestion for the named candidate with the most votes when it has at least 3 and votes / lines
 * >= 0.75, where lines counts every decision of D, weak or empty ones included. Ordered by lines
 * descending, then description.
 */
fun suggestions(
    decisions: List<Decision>,
    descriptionIds: Set<String>,
    namedIds: Set<String>,
): List<Suggestion> =
    decisions
        .filter { it.candidateId in descriptionIds }
        .groupBy { it.candidateId!! }
        .mapNotNull { (description, lines) ->
            val votes =
                lines
                    .mapNotNull { line ->
                        line.alternatives
                            .firstOrNull { (id, p) ->
                                id in namedIds && p != null && p >= MIN_CONFIDENCE
                            }
                            ?.first
                    }
                    .groupingBy { it }
                    .eachCount()
            // Ties cannot reach the 0.75 share together, so the maximum is unambiguous.
            val best = votes.maxByOrNull { it.value } ?: return@mapNotNull null
            if (best.value >= MIN_VOTES && best.value.toDouble() / lines.size >= MIN_SHARE)
                Suggestion(description, best.key, best.value, lines.size)
            else null
        }
        .sortedWith(compareByDescending<Suggestion> { it.lines }.thenBy { it.description })

/**
 * Candidates whose evidence is all `description` mentions. [mentionSets] maps a mention set's
 * sha256 to its parsed JSON. A candidate with no evidence, or evidence in a set that is missing,
 * is not a description.
 */
fun descriptionIds(candidates: JSONObject, mentionSets: Map<String, JSONObject>): Set<String> {
    val kinds =
        mentionSets.mapValues { (_, set) ->
            val mentions = set.optJSONArray("mentions")
            buildMap {
                for (i in 0 until (mentions?.length() ?: 0)) {
                    val m = mentions!!.getJSONObject(i)
                    put(m.getString("mention_id"), m.optString("kind"))
                }
            }
        }
    val list = candidates.optJSONArray("candidates") ?: return emptySet()
    val out = mutableSetOf<String>()
    for (i in 0 until list.length()) {
        val c = list.getJSONObject(i)
        val evidence = c.optJSONArray("evidence") ?: continue
        if (evidence.length() == 0) continue
        val all =
            (0 until evidence.length()).all {
                val e = evidence.getJSONObject(it)
                kinds[e.getJSONObject("mentions").optString("sha256")]?.get(e.getString("mention_id")) ==
                    "description"
            }
        if (all) out.add(c.getString("candidate_id"))
    }
    return out
}
