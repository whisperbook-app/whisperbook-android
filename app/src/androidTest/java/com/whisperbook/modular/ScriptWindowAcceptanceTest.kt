package com.whisperbook.modular

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Real Document/Cast/planning/authority integration, with no speech engine or synthesis. */
@RunWith(AndroidJUnit4::class)
class ScriptWindowAcceptanceTest {
    @Test(timeout = 180_000)
    fun outOfOrderWindowsKeepGapsExactScriptPlacementsAndBoundedCorrectionHistory() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val host = NativeComposition(context)
        val preserved =
            listOf(
                    File(host.home, "models/selection.json"),
                    host.bookFile,
                    File(host.home, "pending-import.json"),
                )
                .associateWith { file -> file.takeIf { it.exists() }?.readBytes() }
        try {
            val packs = ModelPacks(context)
            packs.select("voice", false)
            packs.select("voice-fr", false)
            packs.select("cast", false)
            assertTrue(
                "The installed Conductor must advertise bounded Script windows",
                host.supportsFeature(WindowReader.FEATURE),
            )
            // One paragraph per sentence: the Conductor says one speaker's sentences in a paragraph as
            // one passage, and this test needs one utterance per sentence.
            val text =
                (0 until 180).joinToString("\n\n") { index ->
                    "The lantern beside marker $index shines across the quiet garden."
                }
            val book =
                host.importText(
                    "Authored Script-window regression ${UUID.randomUUID()}",
                    text,
                    "en",
                )
            val id = book.getString("id")
            val plans = book.getJSONArray("chapter_plans")
            assertEquals("The authored text is one original chapter", 1, plans.length())
            val chapter = plans.getJSONObject(0)
            val chapterId = chapter.getString("chapter_id")
            assertEquals(1, book.getJSONObject("reading_ref").getInt("schema_version"))
            verifyWholeBookPollingBeforeAnyScript(host, id, book.getJSONObject("reading_ref"))
            val library =
                host.putJson(
                    NativeComposition.envelope("voice_library")
                        .put(
                            "voices",
                            JSONArray()
                                .put(
                                    JSONObject()
                                        .put("voice_id", "authored-window-voice")
                                        .put("engine_id", "android-system-tts")
                                        .put("preset_id", "authored-window-voice")
                                        .put("language", "en")
                                        .put(
                                            "license",
                                            "Synthetic binding for planning only; no voice assets or synthesis",
                                        )
                                        .put("model_assets", JSONArray())
                                ),
                        )
                )
            val suggestionInputs =
                JSONObject()
                    .put("cast_candidates", book.getJSONObject("candidates"))
                    .put("voice_library", library)
            val suggestionProfile = host.profile("voice", JSONObject())
            val suggest = host.preparedInvocation("voice", "voice.suggest", suggestionInputs,
                host.operationGrants(suggestionInputs), JSONObject(), suggestionProfile)
            val registration = JSONObject().put("artifacts", JSONArray().put(book.getJSONObject("candidates")))
                .put("input_artifacts", JSONArray(host.closure(book.getJSONObject("candidates")))).toString()
            // The actual pair must use its precomputed immutable inputs, not these mutable callers.
            suggestionInputs.put("cast_candidates", JSONObject(book.getJSONObject("candidates").toString()).put("sha256", "f".repeat(64)))
            suggestionProfile.put("adapter_version", "invalid-after-freeze")
            val (suggested, registered) = runBlocking {
                PreparationBarrier.joinScoped({ assertEquals(id, host.currentBookId()) }, suggest) {
                    host.commandBounded(id, "accept_artifacts", JSONObject(registration))
                }
            }
            assertTrue(registered.getBoolean("accepted"))
            val assignment = suggested.single()
            assertEquals(NativeComposition.canonical(book.getJSONObject("candidates")),
                NativeComposition.canonical(host.artifact(assignment).getJSONObject("cast_candidates")))
            val resumed = NativeComposition(context)
            val resumedInputs = JSONObject().put("cast_candidates", book.getJSONObject("candidates")).put("voice_library", library)
            val resumedSuggest = resumed.preparedInvocation("voice", "voice.suggest", resumedInputs,
                resumed.operationGrants(resumedInputs), JSONObject(), resumed.profile("voice", JSONObject()))
            val resumedRegistration = JSONObject().put("artifacts", JSONArray().put(book.getJSONObject("candidates")))
                .put("input_artifacts", JSONArray(resumed.closure(book.getJSONObject("candidates")))).toString()
            val resumedAssignment = runBlocking {
                PreparationBarrier.joinScoped({ assertEquals(id, resumed.currentBookId()) }, resumedSuggest) {
                    resumed.commandBounded(id, "accept_artifacts", JSONObject(resumedRegistration))
                }.first.single()
            }
            assertEquals("A new host replays both explicit steps without changing the frozen assignment",
                NativeComposition.canonical(assignment), NativeComposition.canonical(resumedAssignment))
            val inputs =
                JSONObject()
                    .put("reading_book", book.getJSONObject("reading_ref"))
                    .put("segmentation", chapter.getJSONObject("segmentation"))
                    .put("attribution", chapter.getJSONObject("attribution"))
                    .put("voice_assignment", assignment)
            assertEquals(4, inputs.length())
            val inputRefs =
                listOf("reading_book", "segmentation", "attribution", "voice_assignment").map {
                    inputs.getJSONObject(it)
                }
            val inputGrants = host.operationGrants(inputs)
            fun plan(start: Long, maximum: Int, preferDirect: Boolean = true): JSONObject {
                val direct = preferDirect && host.supportsConductorOperationFeature("conductor.plan_window", "grants.dereferenced.v1", host.profile("conductor", JSONObject()))
                val refs =
                    host.invoke(
                        "conductor",
                        "conductor.plan_window",
                        JSONObject(inputs.toString())
                            .put("start_ordinal", start)
                            .put("max_utterances", maximum)
                            .put("max_script_bytes", WindowReader.MAX_BYTES),
                        if (direct) inputRefs else inputGrants,
                        requiredFeatures = PlanSemantics.requiredFeatures("conductor.plan_window"),
                    )
                assertEquals(
                    listOf("whisperbook.script_fragment", "whisperbook.script"),
                    refs.map { it.getString("schema_id") },
                )
                val fragment = host.artifact(refs[0])
                assertEquals(
                    NativeComposition.canonical(refs[1]),
                    NativeComposition.canonical(fragment.getJSONObject("script")),
                )
                assertTrue(refs[1].getLong("byte_length") <= WindowReader.MAX_BYTES)
                val script = host.artifact(refs[1])
                assertTrue(script.getJSONArray("utterances").length() <= 64)
                listOf("reading_book", "segmentation", "attribution", "voice_assignment").forEach {
                    field ->
                    assertEquals(
                        NativeComposition.canonical(inputs.getJSONObject(field)),
                        NativeComposition.canonical(script.getJSONObject(field)),
                    )
                }
                return refs[0]
            }

            val probe = host.artifact(plan(0, 1, preferDirect = false))
            val registrationHead = host.windowHead(id)
            val registrationChapter = host.windowPage(registrationHead, "chapters", chapterId, maxItems = 1).getJSONArray("items").getJSONObject(0)
            val registrationRoots = WindowInputRegistration.requiredRoots(registrationHead, registrationChapter, probe, inputs)
            assertEquals(listOf("whisperbook.segmentation", "whisperbook.attribution", "whisperbook.voice_assignment"), registrationRoots.map { it.getString("schema_id") })
            boundedCommand(host, id, "accept_artifacts", JSONObject().put("artifacts", JSONArray(registrationRoots)).put("input_artifacts", JSONArray(inputGrants)))
            val total = probe.getLong("total_utterances")
            assertTrue(
                "Real Cast segmentation must produce at least 150 original utterances",
                total >= 150,
            )
            val tail = plan(total - 1, 64)
            val tailManifest = host.artifact(tail)
            assertEquals("final", tailManifest.getString("status"))
            assertEquals(total, tailManifest.getLong("end_ordinal"))
            val tailReceipt = adopt(host, id, tail)
            assertEquals(0L, tailReceipt.getJSONObject("result").getLong("accepted_through"))
            assertFalse(tailReceipt.getJSONObject("result").getBoolean("coverage_complete"))
            val tailHead = host.windowHead(id)
            assertEquals("windowed", tailHead.getString("script_mode"))
            assertTrue(
                "A final tail cannot seed a default playback cursor",
                tailHead.getJSONObject("playback").isNull("logical_utterance_id"),
            )
            assertTrue(tailHead.isNull("playback_locator"))
            assertEquals(chapterId, tailHead.getJSONObject("planning_locator").getString("chapter_id"))
            assertEquals(0L, tailHead.getJSONObject("planning_locator").getLong("ordinal"))
            assertTrue("An authoritative waiting gap must precede rear or distant voice work",
                WindowGapOrder.planBeforeWork(host.windowPage(tailHead, "work", maxItems = 1).getJSONArray("items").length() > 0,
                    requestedPrefixMissing = false, waitingGap = !tailHead.isNull("planning_locator")))
            val tailChapter =
                host.windowPage(tailHead, "chapters").getJSONArray("items").getJSONObject(0)
            assertFalse(tailChapter.getJSONObject("coverage").getBoolean("complete"))
            assertEquals(0L, tailChapter.getJSONObject("coverage").getLong("accepted_through"))
            assertTrue("Later windows reuse only the native-proven active basis, with no re-registration",
                WindowInputRegistration.requiredRoots(tailHead, tailChapter, tailManifest, inputs).isEmpty())
            val tailView = host.observeForUi(id).getJSONObject("snapshot")
            assertTrue(WindowReader.isWindowView(tailView))
            assertEquals("windowed", tailView.getJSONObject("window_head").getString("script_mode"))
            assertFalse("A private whole-mode presentation cannot be reused after fragment adoption",
                UiReaderPolling.Key.of(registrationHead).copy(revision = tailView.getLong("revision")).matches(tailView))
            assertTrue(UiReaderPolling.Key.of(tailHead).matches(tailView))
            assertEquals(0, ReaderLibrary.playlist(id, tailView).length())
            val distantPage = host.windowPage(tailHead, "utterances", chapter = chapterId)
            val distant = distantPage.getJSONArray("items").getJSONObject(0)
            assertEquals(total - 1, distant.getLong("ordinal"))
            assertEquals(
                NativeComposition.canonical(tailManifest.getJSONObject("script")),
                NativeComposition.canonical(distant.getJSONObject("script")),
            )
            for (action in listOf("observe", "work")) {
                val unsupported =
                    raw(
                        host,
                        JSONObject().put("action", action).put("book_id", id).put("cursor", 0),
                    )
                assertFalse(unsupported.getBoolean("ok"))
                assertEquals(
                    "unsupported",
                    unsupported.getJSONObject("error").getString("code"),
                )
            }

            val prefix = plan(0, 64)
            val prefixManifest = host.artifact(prefix)
            val prefixCount = prefixManifest.getLong("end_ordinal")
            assertEquals(
                "The short authored rows fit one complete 64-item prefix",
                64L,
                prefixCount,
            )
            assertTrue(
                "The prefix must leave a real unplanned gap before the final tail",
                prefixCount < total - 1,
            )
            val prefixReceipt = adopt(host, id, prefix)
            assertEquals(
                prefixCount,
                prefixReceipt.getJSONObject("result").getLong("accepted_through"),
            )
            assertFalse(prefixReceipt.getJSONObject("result").getBoolean("coverage_complete"))

            host.prioritizeChapter(id, chapterId)
            val requested = host.current()!!
            val startRow = host.windowPage(host.windowHead(id), "utterances").getJSONArray("items").getJSONObject(0).getJSONObject("utterance")
            assertTrue(host.consumeChapterRequest(id, chapterId, requested.getString("requested_chapter_token"), startRow.getString("logical_utterance_id")))
            val requestedHead = host.windowHead(id)
            val immediate = host.windowPage(requestedHead, "work", maxItems = 1).getJSONArray("items")
            assertEquals(startRow.getString("logical_utterance_id"), immediate.getJSONObject(0).getString("logical_utterance_id"))
            assertFalse("Start here must prepare its first covered passage before planning the following window",
                WindowGapOrder.planBeforeWork(immediate.length() > 0, requestedPrefixMissing = false, waitingGap = !requestedHead.isNull("planning_locator")))
            assertFalse(host.current()!!.has("requested_chapter_id"))

            val restarted = NativeComposition(context)
            val head = restarted.windowHead(id)
            assertEquals("windowed", head.getString("script_mode"))
            assertEquals(0L, head.getJSONObject("playback_locator").getLong("ordinal"))
            assertEquals(0L, head.getJSONObject("playback_locator").getLong("utterance_offset"))
            assertTrue(head.isNull("planning_locator"))
            val firstPage = restarted.windowPage(head, "utterances")
            assertTrue(firstPage.getJSONArray("items").length() in 1..64)
            assertTrue(
                "There are more than 64 adopted placements",
                firstPage.getBoolean("has_more"),
            )
            val first = firstPage.getJSONArray("items").getJSONObject(0).getJSONObject("utterance")
            val firstId = first.getString("logical_utterance_id")
            assertEquals(firstId, head.getJSONObject("playback").getString("logical_utterance_id"))
            var seen = 0L
            var offset = 0L
            do {
                val wire =
                    raw(
                        restarted,
                        JSONObject()
                            .put("action", "page")
                            .put("book_id", id)
                            .put("revision", head.getLong("revision"))
                            .put("collection", "utterances")
                            .put("max_items", 64)
                            .put("max_bytes", WindowReader.MAX_BYTES)
                            .apply {
                                if (offset > 0)
                                    put(
                                        "cursor",
                                        JSONObject()
                                            .put("book_id", id)
                                            .put("revision", head.getLong("revision"))
                                            .put("collection", "utterances")
                                            .put("chapter_id", JSONObject.NULL)
                                            .put("offset", offset),
                                    )
                            },
                    )
                assertTrue(wire.toString(), wire.getBoolean("ok"))
                val page = wire.getJSONObject("result")
                assertFalse(page.getBoolean("reset_required"))
                val items = ReaderLibrary.objects(page.getJSONArray("items"))
                assertTrue(items.size <= 64)
                for (row in items) {
                    val ordinal = row.getLong("ordinal")
                    val expectedScript =
                        if (ordinal < prefixCount) prefixManifest.getJSONObject("script")
                        else {
                            assertEquals(total - 1, ordinal)
                            tailManifest.getJSONObject("script")
                        }
                    assertEquals(
                        NativeComposition.canonical(expectedScript),
                        NativeComposition.canonical(row.getJSONObject("script")),
                    )
                    seen++
                }
                val more = page.getBoolean("has_more")
                if (more) {
                    val next = page.getJSONObject("next_cursor").getLong("offset")
                    assertTrue(next > offset)
                    offset = next
                }
            } while (more)
            assertEquals(prefixCount + 1, seen)

            val polling = UiReaderPolling(restarted)
            val actions = mutableListOf<String>()
            restarted.onConductorAction = actions::add
            val before = try {
                val initial = polling.read(id, JSONObject())
                assertEquals(listOf("head", "page:utterances", "page:chapters"), actions)
                actions.clear()
                assertSame("Unchanged authority reuses only the existing presentation", initial, polling.read(id, initial))
                assertEquals(listOf("head"), actions)
                actions.clear()
                restarted.observeForUi(id, knownHead = initial.getJSONObject("window_head"))
                assertEquals("Service publication reuses its actual head without a second native load",
                    listOf("page:utterances", "page:chapters"), actions)
                actions.clear()
                val cursor = JSONObject().put("book_id", id).put("revision", head.getLong("revision"))
                    .put("collection", "utterances").put("chapter_id", JSONObject.NULL).put("offset", 1)
                val moved = polling.read(id, initial, windowCursor = cursor)
                assertNotSame(initial, moved)
                assertEquals(listOf("head", "page:utterances", "page:chapters"), actions)
                actions.clear()
                polling.read(id, moved)
            } finally { restarted.onConductorAction = null }
            verifyPreparationPollingCadence(restarted, id, before)
            val correctionId = UUID.randomUUID().toString()
            val correction =
                JSONObject()
                    .put("correction_id", correctionId)
                    .put("logical_target_id", firstId)
                    .put("kind", "text")
                    .put("value", "The authored correction preserves its exact source placement.")
                    .put("anchor", ReaderLibrary.anchor(restarted, book, before, first))
                    .put("made_at", "2026-01-01T00:00:00Z")
            boundedCommand(restarted, id, "correct", JSONObject().put("correction", correction))
            actions.clear()
            restarted.onConductorAction = actions::add
            val correctedView = try { polling.read(id, before) }
                finally { restarted.onConductorAction = null }
            assertEquals("A changed native revision must refresh both bounded pages",
                listOf("head", "page:utterances", "page:chapters"), actions)
            val corrected =
                ReaderLibrary.objects(correctedView.getJSONArray("utterances")).single {
                    it.getString("logical_utterance_id") == firstId
                }
            assertEquals(correction.getString("value"), corrected.getString("text"))
            val reset = restarted.windowPage(head, "utterances", offset = 1)
            assertTrue(reset.getBoolean("reset_required"))
            assertEquals("revision_changed", reset.getString("reset_reason"))
            assertEquals(0, reset.getJSONArray("items").length())
            val active =
                restarted
                    .windowPage(restarted.windowHead(id), "corrections")
                    .getJSONArray("items")
                    .getJSONObject(0)
            assertEquals(
                correctionId,
                active.getJSONObject("correction").getString("correction_id"),
            )
            assertTrue(active.getBoolean("active"))
            boundedCommand(
                restarted,
                id,
                "undo_correction",
                JSONObject().put("correction_id", correctionId),
            )
            val undone = restarted.observeForUi(id).getJSONObject("snapshot")
            val restored =
                ReaderLibrary.objects(undone.getJSONArray("utterances")).single {
                    it.getString("logical_utterance_id") == firstId
                }
            assertEquals(first.getString("text"), restored.getString("text"))
            assertEquals(
                firstId,
                undone.getJSONObject("playback").getString("logical_utterance_id"),
            )
            val history =
                restarted
                    .windowPage(restarted.windowHead(id), "corrections")
                    .getJSONArray("items")
                    .getJSONObject(0)
            assertFalse(history.getBoolean("active"))
        } finally {
            preserved.forEach { (file, bytes) ->
                if (bytes == null)
                    assertTrue(
                        "Failed to restore absent ${file.name}",
                        !file.exists() || file.delete(),
                    )
                else NativeComposition.atomic(file, bytes)
            }
        }
    }

    @Test(timeout = 180_000)
    fun preScriptWholeModeKeepsLargeCastAndReadingOnBoundedPrivatePages() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val host = NativeComposition(context)
        val preserved = listOf(File(host.home, "models/selection.json"), host.bookFile, File(host.home, "pending-import.json"))
            .associateWith { it.takeIf(File::exists)?.readBytes() }
        try {
            val packs = ModelPacks(context)
            packs.select("voice", false); packs.select("voice-fr", false); packs.select("cast", false)
            val book = host.importText("Authored pre-Script bounded reader ${UUID.randomUUID()}",
                (0 until 700).joinToString("\n\n") { "Alice said, “The lantern at marker $it shines across the quiet garden.”" }, "en")
            val id = book.getString("id")
            val reading = book.getJSONObject("reading_ref")
            run {
                val worker = host.observeForUi(id).getJSONObject("snapshot")
                assertFalse("Legacy worker observation keeps its full format before any Script", WindowReader.isWindowView(worker))
                assertEquals(0, worker.getJSONArray("readiness").length())
                assertTrue(worker.getJSONObject("reading").getJSONArray("blocks").length() > 64)
            }
            val before = host.observeForUi(id, boundedBeforeScript = true).getJSONObject("snapshot")
            assertTrue(WindowReader.isWindowView(before))
            assertEquals("whole", before.getJSONObject("window_head").getString("script_mode"))
            assertEquals(0, before.getJSONArray("utterances").length())
            assertTrue(before.getJSONObject("window_head").getJSONObject("counts").getLong("reading_blocks") > 64)
            val candidate = WindowPlanningInputs.firstCandidate(host.objectFile(book.getJSONObject("candidates")).bufferedReader()) {
                it.getJSONArray("labels").let { labels -> (0 until labels.length()).any { n -> labels.getString(n) == "Alice" } }
            } ?: error("The authored Alice evidence must produce a real Cast candidate")
            val candidateId = candidate.getString("candidate_id")
            val logicalId = "character-pre-script-alice"
            host.commandBounded(id, "accept_artifacts", JSONObject().put("artifacts", JSONArray().put(book.getJSONObject("candidates")))
                .put("input_artifacts", JSONArray(host.closure(book.getJSONObject("candidates")))))
            host.commandBounded(id, "accept_cast", JSONObject().put("proposal", book.getJSONObject("candidates"))
                .put("base_revision", host.windowHead(id).getLong("revision")).put("characters", JSONArray().put(JSONObject()
                    .put("candidate_id", candidateId).put("logical_character_id", logicalId).put("aliases", candidate.getJSONArray("labels")))))

            val actions = mutableListOf<String>()
            host.onConductorAction = actions::add
            try {
                val polling = UiReaderPolling(host)
                val progress = JSONObject().put("book_id", id).put("state", "preparing").put("ready", 0).put("total", 0)
                val castView = polling.read(id, before, auxiliaryCollection = "characters", preparation = progress, readingRef = reading)
                assertEquals(listOf("head", "page:utterances", "page:chapters"), actions)
                assertEquals("whole", castView.getJSONObject("window_head").getString("script_mode"))
                assertTrue(UiReaderPolling.Key.of(castView.getJSONObject("window_head"), auxiliaryCollection = "characters").matches(castView))
                assertFalse(castView.has("cast_snapshot"))
                assertEquals(0, castView.getJSONObject("script_refs").length())
                val summary = castView.getJSONObject("characters").getJSONObject(logicalId)
                assertFalse(summary.has("anchors"))
                assertTrue("The private summary counts evidence without retaining its tree", summary.getLong("anchor_count") > 64)
                val fullCharacter = raw(host, JSONObject().put("action", "page").put("book_id", id)
                    .put("revision", castView.getLong("revision")).put("collection", "characters").put("max_items", 64).put("max_bytes", 4096))
                assertFalse(fullCharacter.getBoolean("ok"))
                assertEquals("resource_exhausted", fullCharacter.getJSONObject("error").getString("code"))

                actions.clear()
                val text = polling.read(id, castView, windowCollection = "reading_blocks", preparation = progress, readingRef = reading)
                assertEquals(64, text.getJSONArray("window_reading_rows").length())
                assertEquals(64, ReaderLibrary.readingPassages(book, text).length())
                val firstBlock = text.getJSONArray("window_reading_rows").getJSONObject(0).getJSONObject("block").getString("block_id")
                val next = polling.read(id, text, windowCursor = text.getJSONObject("window_text_next_cursor"),
                    windowCollection = "reading_blocks", preparation = progress, readingRef = reading)
                assertEquals(64, next.getJSONArray("window_reading_rows").length())
                assertEquals(64, next.getJSONObject("reading").getJSONArray("blocks").length())
                assertNotEquals(firstBlock, next.getJSONArray("window_reading_rows").getJSONObject(0).getJSONObject("block").getString("block_id"))
                assertTrue(ReaderLibrary.objects(ReaderLibrary.readingPassages(book, next)).all { it.getBoolean("analysis_pending") && !it.has("logical_utterance_id") })
                val history = polling.read(id, next, auxiliaryCollection = "corrections", preparation = progress, readingRef = reading)
                assertEquals(0, history.getJSONArray("corrections").length())
                assertFalse("UI interaction must never invoke the unbounded public observation", actions.any { it == "observe" })
                assertEquals(NativeComposition.canonical(reading), NativeComposition.canonical(history.getJSONObject("reading_book")))
                host.objectFile(reading) // The complete original CAS artifact remains intact.
                val revision = host.windowHead(id).getLong("cast_revision")
                assertEquals(logicalId, host.acceptCharacterProposal(id, candidateId))
                assertEquals("Existing bindings remain authoritative in the bounded whole-mode view", revision, host.windowHead(id).getLong("cast_revision"))
                val chapter = book.getJSONArray("chapter_plans").getJSONObject(0).getString("chapter_id")
                host.setWindowChapterIncluded(id, chapter, false)
                val excluded = host.observeForUi(id, boundedBeforeScript = true).getJSONObject("snapshot")
                assertEquals("explicit", excluded.getJSONObject("window_head").getString("chapter_selection_mode"))
                assertEquals(0, excluded.getJSONArray("chapter_selection").length())
                host.setWindowChapterIncluded(id, chapter, true)
                assertEquals(0, host.windowHead(id).getJSONObject("counts").getLong("utterances"))
            } finally { host.onConductorAction = null }
        } finally {
            preserved.forEach { (file, bytes) -> if (bytes == null) file.delete() else NativeComposition.atomic(file, bytes) }
        }
    }

    @Test(timeout = 180_000)
    fun preScriptStartHereCanTargetAChapterBeyondTheVisibleChapterPage() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val host = NativeComposition(context)
        val preserved = listOf(File(host.home, "models/selection.json"), host.bookFile, File(host.home, "pending-import.json"))
            .associateWith { it.takeIf(File::exists)?.readBytes() }
        try {
            val packs = ModelPacks(context)
            packs.select("voice", false); packs.select("voice-fr", false); packs.select("cast", false)
            val book = host.importText("Authored distant pre-Script chapter ${UUID.randomUUID()}",
                (1..80).joinToString("\n\n") { "Chapter $it\n\nThe lantern at marker $it shines across the quiet garden." }, "en")
            val id = book.getString("id")
            val chapters = book.getJSONObject("reading").getJSONArray("chapters")
            assertEquals(80, chapters.length())
            val target = chapters.getJSONObject(79).getString("chapter_id")
            val first = host.observeForUi(id, boundedBeforeScript = true).getJSONObject("snapshot")
            assertEquals(64, first.getJSONArray("window_chapters").length())
            val second = host.observeForUi(id, chapterCursor = first.getJSONObject("window_chapters_next_cursor"), boundedBeforeScript = true).getJSONObject("snapshot")
            assertEquals(16, second.getJSONArray("window_chapters").length())
            assertTrue(ReaderLibrary.objects(second.getJSONArray("window_chapters")).any { it.getString("chapter_id") == target })
            host.setWindowChapterIncluded(id, target, false)
            host.prioritizeChapter(id, target)
            assertEquals(target, host.current()!!.getString("requested_chapter_id"))
            val head = host.windowHead(id)
            assertEquals("whole", head.getString("script_mode"))
            assertEquals(0L, head.getJSONObject("counts").getLong("utterances"))
            assertTrue(host.windowItems(head, "chapters").all { it.getBoolean("selected") })
            assertEquals(80, host.windowItems(head, "chapters").count())
            assertTrue(head.getJSONObject("playback").isNull("logical_utterance_id"))
        } finally {
            preserved.forEach { (file, bytes) -> if (bytes == null) file.delete() else NativeComposition.atomic(file, bytes) }
        }
    }

    /** A pre-Script UI uses bounded pages but retains the real native whole mode. */
    private fun verifyWholeBookPollingBeforeAnyScript(host: NativeComposition, id: String, reading: JSONObject) {
        var now = 0L
        val polling = UiReaderPolling(host) { now }
        val progress = JSONObject().put("book_id", id).put("state", "preparing").put("ready", 0).put("total", 0)
        val actions = mutableListOf<String>()
        host.onConductorAction = actions::add
        try {
            val initial = polling.read(id, JSONObject(), preparation = progress, readingRef = reading)
            assertTrue(WindowReader.isWindowView(initial))
            assertFalse(initial.has("script_mode"))
            assertEquals("whole", initial.getJSONObject("window_head").getString("script_mode"))
            assertEquals(id, initial.getJSONObject("window_head").getString("book_id"))
            assertEquals(NativeComposition.canonical(reading), NativeComposition.canonical(initial.getJSONObject("reading_book")))
            assertEquals(listOf("head", "page:utterances", "page:chapters"), actions)
            actions.clear()
            now = 4_999
            progress.put("operation", "voice.suggest").put("updated_at", 1000)
            assertSame(initial, polling.read(id, initial, preparation = progress, readingRef = reading))
            assertTrue("Whole-mode presentation must throttle before the first Script exists", actions.isEmpty())
            now = 5_000
            assertSame(initial, polling.read(id, initial, preparation = progress, readingRef = reading))
            assertEquals("Quiet whole-mode polling must read only a fresh head at the deadline", listOf("head"), actions)
        } finally { host.onConductorAction = null }
    }

    /** Actual native action counts, with a controlled monotonic clock rather than test sleeps. */
    private fun verifyPreparationPollingCadence(host: NativeComposition, id: String, initial: JSONObject) {
        var now = 0L
        val polling = UiReaderPolling(host) { now }
        val progress = JSONObject().put("book_id", id).put("state", "preparing").put("ready", 0).put("total", 64)
        val actions = mutableListOf<String>()
        host.onConductorAction = actions::add
        try {
            val first = polling.read(id, initial, preparation = progress)
            assertEquals(listOf("head", "page:utterances", "page:chapters"), actions)
            actions.clear()
            now = 4_999
            progress.put("operation", "voice.prepare").put("phase", "new phase").put("updated_at", 1234)
            assertSame(first, polling.read(id, first, preparation = progress))
            assertTrue("Phase/status timestamps must not defeat the quiet-preparation guard", actions.isEmpty())
            now = 5_000
            assertSame(first, polling.read(id, first, preparation = progress))
            assertEquals("The bounded cadence must still query fresh authority", listOf("head"), actions)
            actions.clear()
            progress.put("ready", 1)
            polling.read(id, first, preparation = progress)
            assertEquals("A newly ready take forces fresh authority without waiting five seconds", listOf("head"), actions)
            actions.clear()
            progress.put("state", "ready")
            polling.read(id, first, preparation = progress)
            assertEquals(listOf("head"), actions)
            actions.clear()
            progress.put("state", "preparing")
            polling.read(id, first, preparation = progress, sounding = true)
            polling.read(id, first, preparation = progress, sounding = true)
            assertEquals("Sounding playback must never enter the quiet-preparation cadence", listOf("head", "head"), actions)
            actions.clear()
            val next = initial.getJSONObject("window_next_cursor")
            val moved = polling.read(id, first, windowCursor = next, preparation = progress)
            assertEquals("Page selection forces fresh authority and its exact pages", listOf("head", "page:utterances", "page:chapters"), actions)
            actions.clear()
            polling.read(id, moved, preparation = progress)
            assertEquals(listOf("head", "page:utterances", "page:chapters"), actions)
            actions.clear()
            // A real public command invalidates the presentation schedule even at the same clock.
            host.commandBounded(id, "set_playback", JSONObject().put("intent", "paused"))
            actions.clear()
            polling.read(id, first, preparation = progress)
            assertEquals(listOf("head", "page:utterances", "page:chapters"), actions)
        } finally { host.onConductorAction = null }
    }

    private fun adopt(host: NativeComposition, id: String, fragment: JSONObject): JSONObject =
        boundedCommand(
            host,
            id,
            "adopt_script_fragment",
            JSONObject()
                .put("fragment", fragment)
                .put("input_artifacts", JSONArray(host.closure(fragment))),
        )

    /**
     * Verify the bounded ACK's durable receipt reference rather than treating it as the receipt.
     */
    private fun boundedCommand(
        host: NativeComposition,
        id: String,
        type: String,
        payload: JSONObject,
    ): JSONObject {
        val ack = host.commandBounded(id, type, payload)
        assertEquals("conductor.receipt_ref", ack.getString("view_type"))
        assertTrue(ack.getBoolean("accepted"))
        val artifact = host.artifact(ack.getJSONObject("receipt_ref"))
        assertEquals("whisperbook.command_receipt", artifact.getString("schema_id"))
        val receipt = artifact.getJSONObject("receipt")
        assertEquals(ack.getString("command_id"), receipt.getString("command_id"))
        assertEquals(ack.getLong("revision"), receipt.getLong("revision"))
        assertTrue(receipt.getBoolean("accepted"))
        return receipt
    }

    private fun raw(host: NativeComposition, request: JSONObject): JSONObject {
        request.put("schema_version", 1).put("store_path", host.store.path)
        val response =
            NativeBridge.conductorRoundTrip {
                NativeBridge.call("conductor", host.database, request.toString())
            }
        if (request.getString("action") in listOf("head", "page", "command_bounded")) {
            WindowReader.requireWireBound(response)
            assertTrue(response.toByteArray(Charsets.UTF_8).size <= WindowReader.MAX_BYTES)
        }
        return JSONObject(response)
    }
}
