package com.whisperbook.modular

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Pure bounded-view regressions: no host, native module, book import or audio engine is opened. */
@RunWith(AndroidJUnit4::class)
class WindowReaderAcceptanceTest {
    @Test
    fun wireLimitCountsTheFullUtf8EnvelopeIncludingSupplementaryCharacters() {
        val prefix = "{\"ok\":true,\"result\":{\"text\":\""
        val suffix = "\"}}"
        for (unit in listOf("a", "é", "€", "\uD83D\uDE3A")) {
            val overhead = (prefix + suffix).toByteArray(Charsets.UTF_8).size
            val unitBytes = unit.toByteArray(Charsets.UTF_8).size
            val payloadBytes = WindowReader.MAX_BYTES - overhead
            val body = unit.repeat(payloadBytes / unitBytes) + "x".repeat(payloadBytes % unitBytes)
            val response = prefix + body + suffix
            assertEquals(131072, response.toByteArray(Charsets.UTF_8).size)
            assertEquals(body, JSONObject(response).getJSONObject("result").getString("text"))
            WindowReader.requireWireBound(response)
            assertTrue(
                runCatching { WindowReader.requireWireBound(prefix + body + "x" + suffix) }
                    .isFailure
            )
        }
        val resultOnlyAtLimit = "x".repeat(WindowReader.MAX_BYTES)
        WindowReader.requireWireBound(resultOnlyAtLimit)
        assertTrue(
            "The result budget cannot exclude its wire envelope",
            runCatching { WindowReader.requireWireBound(prefix + resultOnlyAtLimit + suffix) }
                .isFailure,
        )
    }

    @Test
    fun stateKeepsOnlyTheSupplied64RowsPerCollectionAndItsPrivateMarker() {
        val rows = (0 until 64).map { row(it.toLong(), chapter = "c-$it") }
        val chapters = (0 until 64).map { chapter("c-$it") }
        val characters =
            (0 until 64).map { index ->
                val id = "character-$index"
                JSONObject()
                    .put("logical_character_id", id)
                    .put(
                        "character",
                        JSONObject()
                            .put("logical_character_id", id)
                            .put("aliases", JSONArray().put("Character $index"))
                            .put("voice_id", "voice")
                            .put("anchors", JSONArray()),
                    )
            }
        val bindings =
            (0 until 64).map { index ->
                JSONObject()
                    .put("candidate_id", "candidate-$index")
                    .put("logical_character_id", "character-$index")
            }
        val blocks =
            (0 until 64).map { index ->
                JSONObject()
                    .put("chapter_id", "c-$index")
                    .put(
                        "block",
                        JSONObject()
                            .put("block_id", "b-$index")
                            .put("role", "narration")
                            .put("source_ranges", JSONArray())
                            .put("text", "Text $index"),
                    )
                    .put("source_map", JSONArray())
            }
        val corrections = (0 until 64).map { correction(it) }
        val state =
            WindowReader.state(
                head(),
                page("utterances", rows),
                page("chapters", chapters),
                page("characters", characters),
                page("corrections", corrections),
                page("candidate_bindings", bindings),
                page("reading_blocks", blocks),
                1024,
            )
        assertEquals(WindowReader.VIEW, state.getString("view_type"))
        assertTrue(WindowReader.isWindowView(state))
        assertFalse(WindowReader.isWindowView(head()))
        assertEquals(
            80_366,
            state.getJSONObject("window_head").getJSONObject("counts").getInt("utterances"),
        )
        for (name in
            listOf(
                "window_rows",
                "utterances",
                "window_chapters",
                "corrections",
                "window_bindings",
                "window_reading_rows",
            )) {
            assertEquals(name, 64, state.getJSONArray(name).length())
        }
        assertEquals(64, state.getJSONObject("characters").length())
        assertEquals(64, state.getJSONObject("candidate_bindings").length())
        assertEquals(64, state.getJSONObject("reading").getJSONArray("blocks").length())
        assertEquals(64, state.getJSONObject("reading").getJSONArray("chapters").length())
        assertEquals(0, state.getJSONObject("script_refs").length())
        assertEquals(1024L, state.getLong("window_offset"))
    }

    @Test
    fun statePreservesEachPublicPlacementScriptInsteadOfInventingOneChapterScript() {
        val first = row(64, scriptTag = 164)
        val second = row(65, scriptTag = 165)
        val state = view(listOf(first, second))
        assertNotEquals(
            first.getJSONObject("script").getString("sha256"),
            second.getJSONObject("script").getString("sha256"),
        )
        val retained = state.getJSONArray("window_rows")
        assertEquals(
            first.getJSONObject("script").toString(),
            retained.getJSONObject(0).getJSONObject("script").toString(),
        )
        assertEquals(
            second.getJSONObject("script").toString(),
            retained.getJSONObject(1).getJSONObject("script").toString(),
        )
        assertEquals(
            listOf(64L, 65L),
            ReaderLibrary.objects(retained).map { it.getLong("ordinal") },
        )
        assertEquals(0, state.getJSONObject("script_refs").length())
    }

    @Test
    fun sameChapterOrdinalGapStopsQueueAndAnExplicitDistantStartRemainsPlayable() {
        val state = view(listOf(row(0), row(2), row(3)), savedId = logicalId(0))
        assertEquals(listOf(logicalId(0)), ids(WindowReader.playlist("book", state, null, null)))
        assertEquals(
            listOf(logicalId(2), logicalId(3)),
            ids(WindowReader.playlist("book", state, logicalId(2), null)),
        )
    }

    @Test
    fun missingPlaybackCursorNeverAutoplaysADistantAcceptedWindow() {
        val distant = view(listOf(row(500), row(501)))
        assertEquals(0, WindowReader.playlist("book", distant, null, null).length())
        assertEquals(
            listOf(logicalId(500), logicalId(501)),
            ids(WindowReader.playlist("book", distant, logicalId(500), null)),
        )
        val priorCursorOutsideWindow =
            view(listOf(row(500)), savedId = logicalId(0), savedOrdinal = 0)
        assertEquals(
            0,
            WindowReader.playlist("book", priorCursorOutsideWindow, null, null).length(),
        )
    }

    @Test
    fun nextPageStartsAtTheAdjacentOrdinalRecordedByTheSavedPlaybackLocator() {
        val nextPage = view(listOf(row(64), row(65)), savedId = logicalId(63), savedOrdinal = 63)
        assertEquals(
            listOf(logicalId(64), logicalId(65)),
            ids(WindowReader.playlist("book", nextPage, logicalId(64), logicalId(63))),
        )
    }

    @Test
    fun nextPageCannotSkipAnOrdinalWhenThePriorRowIsOutsideThePage() {
        val afterGap = view(listOf(row(66), row(67)), savedId = logicalId(63), savedOrdinal = 63)
        assertEquals(
            "An absent prior row must still use the saved locator to reject a gap",
            0,
            WindowReader.playlist("book", afterGap, logicalId(66), logicalId(63)).length(),
        )
    }

    @Test
    fun nextPageWithAnUnlocatableContinuityIdFailsClosed() {
        val nextPage = view(listOf(row(64), row(65)), savedId = logicalId(10), savedOrdinal = 10)
        assertEquals(
            "A different missing continuity ID has no ordinal proof",
            0,
            WindowReader.playlist("book", nextPage, logicalId(64), logicalId(63)).length(),
        )
    }

    @Test
    fun chapterTransitionNeedsCompleteCoverageAndTheNextChapterOrdinalZero() {
        val old = row(63)
        val next = row(0, chapter = "c-2")
        val complete = view(listOf(old, next), chapters = listOf(chapter("c-1"), chapter("c-2")))
        assertEquals(
            listOf("logical-c-2-0"),
            ids(WindowReader.playlist("book", complete, "logical-c-2-0", logicalId(63))),
        )
        val incomplete =
            view(
                listOf(old, next),
                chapters = listOf(chapter("c-1", complete = false), chapter("c-2")),
            )
        assertEquals(
            0,
            WindowReader.playlist("book", incomplete, "logical-c-2-0", logicalId(63)).length(),
        )
        val nonzero =
            view(
                listOf(old, row(1, chapter = "c-2")),
                chapters = listOf(chapter("c-1"), chapter("c-2")),
            )
        assertEquals(
            0,
            WindowReader.playlist("book", nonzero, "logical-c-2-1", logicalId(63)).length(),
        )
    }

    @Test
    fun unselectedPartialChapterIsSkippedBeforeItsOrdinalGapsCanBlockSelectedChapters() {
        val first = row(0)
        val hiddenA = row(5, chapter = "c-2").apply { getJSONObject("utterance").put("included", false) }
        val hiddenB = row(9, chapter = "c-2").apply { getJSONObject("utterance").put("included", false) }
        val third = row(0, chapter = "c-3")
        val state = view(listOf(first, hiddenA, hiddenB, third), savedId = logicalId(0),
            chapters = listOf(chapter("c-1"), chapter("c-2", complete = false).put("selected", false), chapter("c-3")))
        assertEquals(listOf(logicalId(0), "logical-c-3-0"), ids(WindowReader.playlist("book", state, null, null)))
        assertFalse(hiddenA.getJSONObject("utterance").getBoolean("heard_complete"))
    }

    @Test
    fun excludedPassagesStillProveCoveredOrdinalsWithinASelectedChapter() {
        val excluded = row(1).apply { getJSONObject("utterance").put("included", false) }
        val state = view(listOf(row(0), excluded, row(2)), savedId = logicalId(0))
        assertEquals(listOf(logicalId(0), logicalId(2)), ids(WindowReader.playlist("book", state, null, null)))
        assertEquals(listOf(logicalId(2)), ids(WindowReader.playlist("book", state, logicalId(2), logicalId(0))))
        val afterGap = view(listOf(row(0), row(2).apply { getJSONObject("utterance").put("included", false) }, row(3)), savedId = logicalId(0))
        assertEquals(listOf(logicalId(0)), ids(WindowReader.playlist("book", afterGap, null, null)))
    }

    @Test
    fun acceptedFinalTailCannotProveCompleteChapterCoverage() {
        val first = chapter("c-1", complete = false).apply {
            getJSONObject("coverage").put("accepted_through", 64).put("total_utterances", 180)
        }
        val state = view(listOf(row(179), row(0, chapter = "c-2")), savedId = logicalId(179), chapters = listOf(first, chapter("c-2")))
        assertEquals(listOf(logicalId(179)), ids(WindowReader.playlist("book", state, null, null)))
    }

    @Test
    fun deselectedSoundingChapterCannotAuthorizeAFarNextChapterButItsCoveredPrefixCanResume() {
        val previous = row(3, chapter = "c-2").apply {
            getJSONObject("utterance").put("included", false)
        }
        val previousId = "logical-c-2-3"
        val far = row(100, chapter = "c-3")
        val farId = "logical-c-3-100"
        fun state(rows: List<JSONObject>, acceptedThrough: Long): JSONObject =
            view(
                rows,
                savedId = previousId,
                chapters = listOf(
                    chapter("c-2", complete = false).put("selected", false),
                    chapter("c-3", complete = false).apply {
                        getJSONObject("coverage").put("accepted_through", acceptedThrough)
                            .put("total_utterances", 180)
                    },
                ),
            ).apply {
                getJSONObject("window_head").put("chapter_selection_mode", "explicit")
                    .put("playback_locator", JSONObject().put("chapter_id", "c-2")
                        .put("ordinal", 3).put("utterance_offset", 0))
                put("chapter_selection", JSONArray().put("c-3"))
                getJSONObject("playback").put("intent", "playing")
                    .put("finish_current_utterance", true)
                    .put("active_take", previous.getJSONObject("utterance").getJSONObject("adopted_take"))
            }

        val distant = state(listOf(previous, far), 0)
        assertFalse(WindowReader.chapterIncluded(distant, "c-2"))
        assertTrue(distant.getJSONObject("playback").getBoolean("finish_current_utterance"))
        val blocked = WindowReader.followingPage("book", distant, previous, 63)
        assertEquals(0, blocked.entries.length())
        assertFalse("A far accepted row is a continuity barrier", blocked.reachedEnd)
        assertEquals(0, WindowReader.playlist("book", distant, null, null).length())
        assertEquals(0, WindowReader.playlist("book", distant, farId, previousId).length())
        assertEquals(listOf(farId), ids(WindowReader.playlist("book", distant, farId, null)))

        val heading = row(0, chapter = "c-3").apply {
            getJSONObject("utterance").put("included", false)
        }
        val first = row(1, chapter = "c-3")
        val prefix = state(listOf(previous, heading, first, far), 2)
        assertFalse(prefix.getJSONArray("window_chapters").getJSONObject(0)
            .getJSONObject("coverage").getBoolean("complete"))
        assertEquals(
            listOf("logical-c-3-1"),
            ids(WindowReader.followingPage("book", prefix, previous, 63).entries),
        )
        assertEquals(
            listOf("logical-c-3-1"),
            ids(WindowReader.playlist("book", prefix, "logical-c-3-1", previousId)),
        )
        assertEquals(listOf("logical-c-3-1"), ids(WindowReader.playlist("book", prefix, null, null)))
    }

    private fun view(
        rows: List<JSONObject>,
        savedId: String? = null,
        savedOrdinal: Long? = null,
        chapters: List<JSONObject> = listOf(chapter("c-1")),
    ): JSONObject =
        WindowReader.state(
            head(savedId, savedOrdinal),
            page("utterances", rows),
            page("chapters", chapters),
            page("characters"),
            page("corrections"),
            page("candidate_bindings"),
            page("reading_blocks"),
            rows.firstOrNull()?.getLong("ordinal") ?: 0,
        )

    private fun head(savedId: String? = null, savedOrdinal: Long? = null): JSONObject =
        JSONObject()
            .put("schema_version", 3)
            .put("view_type", "conductor.book_head")
            .put("book_id", "book")
            .put("revision", 7)
            .put("event_cursor", 7)
            .put("compacted_through", 0)
            .put("script_mode", "windowed")
            .put("source_snapshot", artifact("source_snapshot", 1))
            .put("reading_book", artifact("reading_book", 2))
            .put("cast_snapshot_ref", artifact("cast_snapshot", 3))
            .put("cast_revision", 1)
            .put("language", "en")
            .put(
                "profile",
                JSONObject()
                    .put("profile_id", "synthetic")
                    .put("adapter_id", "synthetic")
                    .put("adapter_version", "1.0.0")
                    .put("model_assets", JSONArray())
                    .put("settings", JSONObject()),
            )
            .put(
                "playback",
                JSONObject()
                    .put("intent", "paused")
                    .put("logical_utterance_id", savedId ?: JSONObject.NULL)
                    .put("sample_frame", 0)
                    .put("active_take", JSONObject.NULL),
            )
            .put(
                "conditions",
                JSONObject()
                    .put("network_allowed", false)
                    .put("background_allowed", true)
                    .put("thermal_state", "normal")
                    .put("power_connected", true),
            )
            .put("chapter_selection_mode", "all")
            .put("contiguous_ready_utterances", 0)
            .put(
                "counts",
                JSONObject().apply {
                    listOf(
                            "chapters",
                            "utterances",
                            "readiness",
                            "characters",
                            "corrections",
                            "events",
                            "work",
                            "fragments",
                            "accepted_artifacts",
                            "identity_proposals",
                            "reading_blocks",
                            "analysis_requests",
                            "analysis_ready",
                            "candidate_bindings",
                        )
                        .forEach { put(it, 80_366) }
                },
            )
            .put(
                "playback_locator",
                savedOrdinal?.let {
                    JSONObject()
                        .put("chapter_id", "c-1")
                        .put("ordinal", it)
                        .put("utterance_offset", it)
                } ?: JSONObject.NULL,
            )

    private fun page(collection: String, rows: List<JSONObject> = emptyList()): JSONObject =
        JSONObject()
            .put("schema_version", 1)
            .put("view_type", "conductor.book_page")
            .put("book_id", "book")
            .put("revision", 7)
            .put("collection", collection)
            .put("chapter_id", JSONObject.NULL)
            .put("items", JSONArray(rows))
            .put("next_cursor", JSONObject.NULL)
            .put("has_more", false)
            .put("reset_required", false)
            .put("reset_reason", JSONObject.NULL)

    private fun chapter(id: String, complete: Boolean = true): JSONObject =
        JSONObject()
            .put("chapter_id", id)
            .put("title", "Chapter $id")
            .put("block_count", 1)
            .put("selected", true)
            .put(
                "coverage",
                JSONObject()
                    .put("plan_key", "a".repeat(64))
                    .put("accepted_through", 64)
                    .put("total_utterances", if (complete) 64 else JSONObject.NULL)
                    .put("complete", complete),
            )
            .put("ready", complete)

    private fun row(ordinal: Long, chapter: String = "c-1", scriptTag: Int = 100): JSONObject {
        val wanted = "a".repeat(64)
        val take =
            JSONObject()
                .put("take", artifact("take", 4))
                .put("audio", artifact("audio_bytes", 5, "audio/wav"))
                .put("timing", JSONObject.NULL)
                .put("wanted_key", wanted)
                .put("sample_frames", 24000)
                .put("sample_rate", 24000)
                .put("channels", 1)
                .put("semantic_text_sha256", "b".repeat(64))
        val utterance =
            JSONObject()
                .put("logical_utterance_id", "logical-$chapter-$ordinal")
                .put("script_utterance_id", "script-$chapter-$ordinal")
                .put("chapter_id", chapter)
                .put("block_id", "b-$ordinal")
                .put("range", range())
                .put("original_text", "Text")
                .put("text", "Text")
                .put("logical_character_id", "narrator")
                .put("voice_id", "voice")
                .put(
                    "voice_binding",
                    JSONObject()
                        .put("engine_id", "synthetic")
                        .put("preset_id", "voice")
                        .put("language", "en")
                        .put("model_assets", JSONArray()),
                )
                .put("included", true)
                .put("variant_id", "variant-$ordinal")
                .put("wanted_key", wanted)
                .put("semantic_key", "b".repeat(64))
                .put("render_request", JSONObject.NULL)
                .put("placement_epoch", 0)
                .put("adopted_take", take)
                .put("prior_takes", JSONArray())
                .put("alternatives", JSONArray())
                .put("heard_ranges", JSONObject())
                .put("heard_complete", false)
        return JSONObject()
            .put("utterance", utterance)
            .put("script", artifact("script", scriptTag))
            .put("ordinal", ordinal)
    }

    private fun correction(index: Int): JSONObject =
        JSONObject()
            .put(
                "correction",
                JSONObject()
                    .put("correction_id", "correction-$index")
                    .put("logical_target_id", logicalId(index.toLong()))
                    .put("kind", "text")
                    .put("value", "Text")
                    .put("made_at", "2026-01-01T00:00:00Z")
                    .put(
                        "anchor",
                        JSONObject()
                            .put("source_snapshot", artifact("source_snapshot", 1))
                            .put("range", range())
                            .put("quote", "Text")
                            .put("prefix", "")
                            .put("suffix", ""),
                    ),
            )
            .put(
                "placement",
                JSONObject()
                    .put("status", "attached")
                    .put("block_id", "b-$index")
                    .put("range", range()),
            )
            .put("placement_history", JSONArray())
            .put("active", true)

    private fun artifact(schema: String, tag: Int, mediaType: String = "application/json") =
        JSONObject()
            .put("schema_id", "whisperbook.$schema")
            .put("schema_version", 1)
            .put("sha256", tag.toString(16).padStart(64, '0'))
            .put("byte_length", 16)
            .put("media_type", mediaType)

    private fun range() = JSONObject().put("start", 0).put("end", 4)

    private fun logicalId(ordinal: Long) = "logical-c-1-$ordinal"

    private fun ids(queue: JSONArray) =
        ReaderLibrary.objects(queue).map { it.getString("logical_id") }
}
