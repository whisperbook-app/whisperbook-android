package com.whisperbook.modular

import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.Reader
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WindowPlanningInputsAcceptanceTest {
    @Test
    fun reconciledCandidateKeepsFirstIdOrEvidenceMatchInProposalOrder() {
        val evidence =
            """[{"mention_id":"original","mentions":{"schema_id":"whisperbook.mentions","schema_version":1,"sha256":"digest","byte_length":123,"media_type":"application/json"}}]"""
        val byEvidence =
            """{"evidence":$evidence,"labels":["Renamed"],"candidate_id":"changed-id"}"""
        val byId = """{"candidate_id":"original-id","labels":["Original"],"evidence":[]}"""
        val evidenceCanonical = canonical(JSONObject(byEvidence).getJSONArray("evidence"))
        fun lookup(rows: String) =
            WindowPlanningInputs.firstCandidate("""{"candidates":[$rows]}""".reader()) { row ->
                row.getString("candidate_id") == "original-id" ||
                    canonical(row.getJSONArray("evidence")) == evidenceCanonical
            }
        assertJsonEquals(JSONObject(byEvidence), lookup("$byEvidence,$byId")!!)
        assertJsonEquals(JSONObject(byId), lookup("$byId,$byEvidence")!!)
        assertNull(
            WindowPlanningInputs.firstCandidate("""{"candidates":[$byId]}""".reader()) { false }
        )
    }

    @Test
    fun oneLegacyScriptUtteranceCanBeReadBeyond64RowsWithoutLoadingTheWholeScript() {
        val target =
            """{"text":"Élodie \uD83D\uDE3A","block_id":"b-1024","range":{"start":0,"end":12},"speaker_kind":"narrator","voice_id":"voice","pause_after_ms":0,"utterance_id":"u-1024"}"""
        var generatedRows = 0
        val skippedText = "A skipped legacy passage. ".repeat(64)
        val input =
            ChunkReader(
                sequence {
                        yield(
                            """{"schema_id":"whisperbook.script","schema_version":1,"utterances":["""
                        )
                        repeat(2048) { index ->
                            if (index > 0) yield(",")
                            generatedRows++
                            yield(
                                if (index == 1024) target
                                else
                                    """{"utterance_id":"u-$index","text":"$skippedText","block_id":"b-$index","range":{"start":0,"end":4},"speaker_kind":"narrator","voice_id":"voice","pause_after_ms":0}"""
                            )
                        }
                        yield("]}")
                    }
                    .iterator()
            )
        val actual = WindowPlanningInputs.scriptUtterance(input, "u-1024")
        assertJsonEquals(JSONObject(target), actual!!)
        assertTrue("The exact row may be beyond a 64-item page", generatedRows > 64)
        assertTrue(
            "The legacy Script exceeds the bounded reader wire budget",
            input.charactersRead > 131072,
        )
        assertTrue("The unused Script suffix must stay unread", generatedRows < 2048)
        assertTrue(input.closed)
        assertNull(
            WindowPlanningInputs.scriptUtterance("""{"utterances":[$target]}""".reader(), "missing")
        )
    }

    @Test
    fun mentionSetsPreserveExactReferenceFieldsAndOrder() {
        val json =
            """{"candidates":[{"mention_sets":[{"sha256":"nested"}]}],"mention_sets":[
            {"schema_id":"whisperbook.mentions","sha256":"first","schema_version":1,"byte_length":9007199254740991,"media_type":"application/json"},
            {"media_type":"application/json","byte_length":20,"sha256":"second","schema_version":1,"schema_id":"whisperbook.mentions"}
        ]}"""
        val input = ChunkReader(sequenceOf(json).iterator())
        val actual = WindowPlanningInputs.mentionSets(input)
        val expected = JSONObject(json).getJSONArray("mention_sets")
        assertEquals(2, actual.size)
        repeat(expected.length()) { index ->
            assertJsonEquals(expected.getJSONObject(index), actual[index])
        }
        assertEquals(9007199254740991L, actual.first().getLong("byte_length"))
        assertEquals(listOf("first", "second"), actual.map { it.getString("sha256") })
        assertTrue(input.closed)
    }

    @Test
    fun selectedFullCandidatePreservesEvidenceWithIdLastAndStopsAtMatchedRow() {
        val evidence =
            """[{"mention_id":"mention-opaque","mentions":{"schema_id":"whisperbook.mentions","schema_version":1,"sha256":"digest","byte_length":123,"media_type":"application/json"}}]"""
        val target =
            """{"evidence":$evidence,"labels":["Élodie","E\\n","Élodie"],"candidate_id":"opaque-B"}"""
        val input =
            ChunkReader(
                sequence {
                        yield(
                            """{"candidates":[{"evidence":$evidence,"labels":["skip"],"candidate_id":"other"},$target"""
                        )
                        repeat(80_366) { index ->
                            yield(
                                """,{"candidate_id":"candidate-$index","labels":["Skip $index"],"evidence":$evidence}"""
                            )
                        }
                        yield("]}")
                    }
                    .iterator()
            )
        val selected = WindowPlanningInputs.candidate(input, "opaque-B")
        assertNotNull(selected)
        assertJsonEquals(JSONObject(target), selected!!)
        assertTrue(
            "A matched candidate must leave the huge suffix unread",
            input.charactersRead < 10_000,
        )
        assertTrue(input.closed)
        assertNull(
            WindowPlanningInputs.candidate("""{"candidates":[$target]}""".reader(), "missing")
        )
    }

    // Canonicalize only a small selected row, as production acceptance does for evidence.
    private fun canonical(value: Any): String =
        when (value) {
            is JSONObject ->
                value.keys().asSequence().toList().sorted().joinToString(
                    prefix = "{",
                    postfix = "}",
                ) {
                    JSONObject.quote(it) + ":" + canonical(value.get(it))
                }
            is org.json.JSONArray ->
                (0 until value.length()).joinToString(prefix = "[", postfix = "]") {
                    canonical(value.get(it))
                }
            is String -> JSONObject.quote(value)
            else -> value.toString()
        }

    private fun assertJsonEquals(expected: JSONObject, actual: JSONObject) {
        assertEquals(canonical(expected), canonical(actual))
    }

    @Test
    fun spanCountStreamsLargeSegmentationAndThresholdStopsEarly() {
        fun spans() = sequence {
            yield("""{"metadata":{"spans":[{}]},"spans":[""")
            repeat(80_366) { index ->
                if (index > 0) yield(",")
                yield(
                    """{"span_id":"s-$index","block_id":"b-$index","range":{"start":0,"end":12},"kind":"narration"}"""
                )
            }
            yield("]}")
        }
        val complete = ChunkReader(spans().iterator())
        assertEquals(80_366, WindowPlanningInputs.countSpans(complete))
        assertTrue(complete.closed)
        val threshold = ChunkReader(spans().iterator())
        assertTrue(WindowPlanningInputs.hasMoreThanSpans(threshold, 256))
        assertTrue(
            "A bounded probe must leave the huge suffix unread",
            threshold.charactersRead < 40_000,
        )
        assertTrue(threshold.closed)
        assertFalse(WindowPlanningInputs.hasMoreThanSpans("""{"spans":[{},{}]}""".reader(), 2))
        assertTrue(WindowPlanningInputs.hasMoreThanSpans("""{"spans":[{}]}""".reader(), 0))
        assertFalse(WindowPlanningInputs.hasMoreThanSpans("""{"spans":[]}""".reader(), 0))
    }

    @Test
    fun selectedLabelsKeepProposalRowsAndExactLabelOrder() {
        val json =
            """{"candidates":[
            {"labels":["unselected"],"evidence":[{"candidate_id":"chosen"}],"candidate_id":"skip"},
            {"labels":["Élodie","E\\n","Élodie"],"candidate_id":"opaque-B","evidence":[]},
            {"candidate_id":"opaque-A","evidence":[{"nested":[1,2,3]}],"labels":[]},
            {"candidate_id":"opaque-B","labels":["Second row"],"evidence":[]}
        ],"metadata":{"candidates":[{"candidate_id":"noise","labels":["noise"]}]}}"""
        val labels =
            WindowPlanningInputs.candidateLabels(json.reader(), linkedSetOf("opaque-A", "opaque-B"))
        assertEquals(listOf("opaque-B", "opaque-A", "opaque-B"), labels.map { it.candidateId })
        assertEquals(listOf("Élodie", "E\\n", "Élodie"), labels[0].labels)
        assertTrue(labels[1].labels.isEmpty())
        assertEquals(listOf("Second row"), labels[2].labels)
        assertTrue(WindowPlanningInputs.candidateLabels(json.reader(), emptySet()).isEmpty())
    }

    @Test
    fun labelsScanDoesNotRequireAMaterializedGlobalProposal() {
        val input =
            ChunkReader(
                sequence {
                        yield("""{"candidates":[""")
                        repeat(80_366) { index ->
                            if (index > 0) yield(",")
                            yield(
                                """{"candidate_id":"candidate-$index","labels":["Label $index"],"evidence":[{"mention_id":"mention-$index","mentions":{"sha256":"ignored"}}]}"""
                            )
                        }
                        yield("]}")
                    }
                    .iterator()
            )
        val selected =
            WindowPlanningInputs.candidateLabels(input, setOf("candidate-80365", "candidate-1"))
        assertEquals(listOf("candidate-1", "candidate-80365"), selected.map { it.candidateId })
        assertEquals(listOf("Label 80365"), selected.last().labels)
        assertTrue(input.closed)
    }

    @Test
    fun theRankersCandidatesWithoutEvidenceAreUsed() {
        // Cast's English speaker ranker names a speaker with "evidence":[] (Cast ranker.rs). The
        // Conductor's planner puts every candidate decision in the Script, evidence or not, and
        // refuses a fragment whose candidate was never accepted (unaccepted_character).
        val json =
            """{"decisions":[
            {"span_id":"s1","speaker_kind":"candidate","candidate_id":"ranked","confidence":null,"alternatives":[],"evidence":[]},
            {"span_id":"s2","speaker_kind":"unknown","confidence":null,"alternatives":[{"candidate_id":"alternative"}],"evidence":[]},
            {"span_id":"s3","speaker_kind":"candidate","candidate_id":"no-evidence-field"},
            {"span_id":"s4","speaker_kind":"candidate","candidate_id":"rule","evidence":[{"block_id":"b1","range":{"start":0,"end":1}}]},
            {"span_id":"s5","speaker_kind":"narrator","evidence":[]}
        ]}"""
        assertEquals(
            listOf("ranked", "no-evidence-field", "rule"),
            WindowPlanningInputs.usedCandidateIds(json.reader()).toList(),
        )
    }

    @Test
    fun usedAttributionIdsAreCandidateDecisionsWithoutAlternativeLeaks() {
        val json =
            """{"decisions":[
            {"evidence":[{"block_id":"b1","range":{"start":0,"end":1}}],"candidate_id":"B","speaker_kind":"candidate"},
            {"speaker_kind":"candidate","candidate_id":"A","evidence":[],"alternatives":[{"candidate_id":"alternative"}]},
            {"speaker_kind":"narrator","evidence":[{"candidate_id":"nested"}]},
            {"candidate_id":"A","speaker_kind":"candidate","evidence":[{}]},
            {"speaker_kind":"candidate","candidate_id":"B","evidence":[{}]},
            {"speaker_kind":"unknown","evidence":null,"alternatives":[{"candidate_id":"alternative"}]}
        ],"nested":{"decisions":[{"speaker_kind":"candidate","candidate_id":"nested","evidence":[{}]}]}}"""
        assertEquals(
            listOf("B", "A"),
            WindowPlanningInputs.usedCandidateIds(json.reader()).toList(),
        )
    }

    @Test
    fun attributionScanKeepsOnlyIdsAcrossLargeDecisionArray() {
        val input =
            ChunkReader(
                sequence {
                        yield("""{"decisions":[""")
                        repeat(80_366) { index ->
                            if (index > 0) yield(",")
                            yield(
                                """{"span_id":"s-$index","speaker_kind":"candidate","candidate_id":"candidate-${index % 3}","evidence":[{"block_id":"b-$index","range":{"start":0,"end":12}}],"alternatives":[]}"""
                            )
                        }
                        yield("]}")
                    }
                    .iterator()
            )
        assertEquals(
            listOf("candidate-0", "candidate-1", "candidate-2"),
            WindowPlanningInputs.usedCandidateIds(input).toList(),
        )
        assertTrue(input.closed)
    }

    @Test
    fun scansRejectMissingArraysAndTrailingJson() {
        assertTrue(runCatching { WindowPlanningInputs.countSpans("{}".reader()) }.isFailure)
        assertTrue(
            runCatching { WindowPlanningInputs.countSpans("""{"spans":[]}{}""".reader()) }.isFailure
        )
        assertTrue(
            runCatching { WindowPlanningInputs.candidateLabels("{}".reader(), emptySet()) }
                .isFailure
        )
        assertTrue(runCatching { WindowPlanningInputs.usedCandidateIds("{}".reader()) }.isFailure)
        assertTrue(
            runCatching { WindowPlanningInputs.hasMoreThanSpans("""{"spans":[]}""".reader(), -1) }
                .isFailure
        )
    }

    /** Generates one row at a time; test fixtures do not allocate the global input either. */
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
