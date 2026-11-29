package com.whisperbook.modular

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real bounded authority and MediaSession playback of short authored WAV fixtures. Tones test
 * transport/frame accounting only; they make no narration or neural-quality claim. Heard ranges are
 * written exclusively by PlaybackService while Media3 plays the adopted WAVs.
 */
@RunWith(AndroidJUnit4::class)
class WindowPlaybackAcceptanceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val host = NativeComposition(context)
    private var controller: MediaController? = null
    private var preserved = emptyMap<File, ByteArray?>()
    private val actuallyPlaying = ConcurrentHashMap.newKeySet<String>()

    private fun <T> main(action: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(action) }
        return result!!.getOrThrow()
    }

    private fun await(message: String, timeoutMs: Long = 20_000, predicate: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < end) {
            if (predicate()) return
            Thread.sleep(40)
        }
        assertTrue(message, predicate())
    }

    @Before
    fun savePreferencesAndConnectToTheActualPlaybackService() {
        preserved =
            listOf(
                    File(host.home, "models/selection.json"),
                    host.bookFile,
                    File(host.home, "pending-import.json"),
                )
                .associateWith { it.takeIf(File::exists)?.readBytes() }
        val packs = ModelPacks(context)
        packs.select("voice", false)
        packs.select("voice-fr", false)
        packs.select("cast", false)
        instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        )
        val pending = main {
            MediaController.Builder(
                    context,
                    SessionToken(context, ComponentName(context, PlaybackService::class.java)),
                )
                .buildAsync()
        }
        controller = pending.get(15, TimeUnit.SECONDS)
        main {
            controller!!.pause()
            controller!!.clearMediaItems()
            controller!!.addListener(
                object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        if (isPlaying)
                            controller?.currentMediaItem?.mediaId?.let { actuallyPlaying.add(it) }
                    }

                    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                        if (controller?.isPlaying == true)
                            mediaItem?.mediaId?.let { actuallyPlaying.add(it) }
                    }
                }
            )
        }
    }

    @After
    fun releasePlaybackAndRestoreExactPrivatePointers() {
        main {
            controller?.pause()
            controller?.clearMediaItems()
            controller?.release()
        }
        controller = null
        context.stopService(Intent(context, PreparationService::class.java))
        context.stopService(Intent(context, PlaybackService::class.java))
        preserved.forEach { (file, bytes) ->
            if (bytes == null) check(!file.exists() || file.delete())
            else NativeComposition.atomic(file, bytes)
        }
    }

    @Test(timeout = 180_000)
    fun endedOrdinal63AutomaticallyResumesWhenWindow64AndItsTakeArrive() {
        val fixture = fixture(sentences(130))
        val chapter = fixture.chapterIds.single()
        fixture.adopt(chapter, 0, 64)
        val zero = fixture.tone(chapter, 0)
        val two = fixture.tone(chapter, 2)
        val excluded = fixture.row(chapter, 1).getJSONObject("utterance")
        val correctionView = host.observeForPlayback(fixture.id, zero.id).getJSONObject("snapshot")
        host.commandBounded(
            fixture.id,
            "correct",
            JSONObject()
                .put(
                    "correction",
                    JSONObject()
                        .put("correction_id", UUID.randomUUID().toString())
                        .put("logical_target_id", excluded.getString("logical_utterance_id"))
                        .put("kind", "inclusion")
                        .put("value", "skip")
                        .put("made_at", "2026-01-01T00:00:00Z")
                        .put(
                            "anchor",
                            ReaderLibrary.anchor(host, fixture.book, correctionView, excluded),
                        ),
                ),
        )
        val coveredExclusion =
            host.observeForPlayback(fixture.id, zero.id).getJSONObject("snapshot")
        assertFalse(fixture.row(chapter, 1).getJSONObject("utterance").getBoolean("included"))
        assertEquals(
            "A retained covered excluded passage must preserve ordinal continuity from zero to two",
            listOf(two.id),
            ReaderLibrary.objects(
                    ReaderLibrary.playlist(
                        fixture.id,
                        coveredExclusion,
                        two.id,
                        continuityFromId = zero.id,
                    )
                )
                .map { it.getString("logical_id") },
        )
        val last = fixture.tone(chapter, 63)
        queueOnly(fixture.book, last.entry)
        awaitRealEnd(fixture, last)
        await("The genuine ended cursor must retain the next planning ordinal 64") {
            fixture.head().optJSONObject("planning_locator")?.optLong("ordinal", -1) == 64L
        }
        assertTrue(main { controller!!.playWhenReady })

        fixture.adopt(chapter, 64, 64)
        val next = fixture.tone(chapter, 64)
        awaitAutomaticFullTake(fixture, next)
        assertExactFullTake(fixture, last)
        assertExactFullTake(fixture, next)
        assertUnheard(fixture.rows(chapter).filter { it.getLong("ordinal") < 63 })
    }

    @Test(timeout = 180_000)
    fun endedFarOrdinal319ContinuesAt320WithoutReplayingTheUnheardPrefix() {
        val fixture = fixture(sentences(384))
        val chapter = fixture.chapterIds.single()
        fixture.adopt(chapter, 0, 64)
        fixture.adopt(chapter, 256, 64)
        val far = fixture.tone(chapter, 319)
        queueOnly(fixture.book, far.entry)
        awaitRealEnd(fixture, far)
        await("A far ended placement must request its local next gap rather than the prefix") {
            fixture.head().optJSONObject("planning_locator")?.optLong("ordinal", -1) == 320L
        }
        fixture.adopt(chapter, 320, 64)
        val next = fixture.tone(chapter, 320)
        awaitAutomaticFullTake(fixture, next)
        assertExactFullTake(fixture, far)
        assertExactFullTake(fixture, next)
        val rows = fixture.rows(chapter)
        assertUnheard(
            rows.filter { it.getLong("ordinal") < 64 || it.getLong("ordinal") in 256..318 }
        )
        val coverage = fixture.chapter(chapter).getJSONObject("coverage")
        assertEquals(
            "The untouched middle gap cannot become covered by playback",
            64L,
            coverage.getLong("accepted_through"),
        )
        assertFalse(coverage.getBoolean("complete"))
    }

    @Test(timeout = 180_000)
    fun selectedChapterOneSkipsAnUnselectedPartialChapterTwoAndPlaysChapterThree() {
        val fixture =
            fixture(
                "Chapter 1\n\n${sentences(3)}\n\nChapter 2\n\n${sentences(130)}\n\nChapter 3\n\n${sentences(3)}"
            )
        assertEquals(3, fixture.chapterIds.size)
        val (one, two, three) = fixture.chapterIds
        val firstManifest = fixture.adopt(one, 0, 64)
        val middleManifest = fixture.adopt(two, 0, 64)
        assertEquals(
            "The unselected middle chapter must retain at least a full page",
            64L,
            middleManifest.getLong("end_ordinal"),
        )
        fixture.adopt(three, 0, 64)
        assertEquals("final", firstManifest.getString("status"))
        val lastOne = fixture.tone(one, firstManifest.getLong("end_ordinal") - 1)
        val firstTwoOrdinal =
            fixture
                .rows(two)
                .first { it.getJSONObject("utterance").getBoolean("included") }
                .getLong("ordinal")
        val firstThreeOrdinal =
            fixture
                .rows(three)
                .first { it.getJSONObject("utterance").getBoolean("included") }
                .getLong("ordinal")
        val skippedTwo = fixture.tone(two, firstTwoOrdinal)
        val firstThree = fixture.tone(three, firstThreeOrdinal)
        fixture.select(listOf(one, three))
        val partial = fixture.chapter(two)
        assertFalse(partial.getBoolean("selected"))
        assertFalse(partial.getJSONObject("coverage").getBoolean("complete"))
        assertFalse(
            "The public utterance page must retain explicit exclusion",
            fixture.row(two, firstTwoOrdinal).getJSONObject("utterance").getBoolean("included"),
        )
        val view = host.observeForPlayback(fixture.id, lastOne.id).getJSONObject("snapshot")
        assertEquals(setOf(one, three), strings(view.getJSONArray("chapter_selection")).toSet())
        val initialRows = ReaderLibrary.objects(view.getJSONArray("window_rows"))
        assertEquals(64, initialRows.size)
        assertEquals(
            lastOne.id,
            initialRows.first().getJSONObject("utterance").getString("logical_utterance_id"),
        )
        assertTrue(
            initialRows.drop(1).all {
                it.getJSONObject("utterance").getString("chapter_id") == two &&
                    !it.getJSONObject("utterance").getBoolean("included")
            }
        )
        assertTrue(
            "The deselected middle chapter must fill the first anchored page",
            view.getBoolean("window_has_more"),
        )
        assertFalse(view.isNull("window_next_cursor"))
        assertFalse(
            initialRows.any {
                it.getJSONObject("utterance").getString("logical_utterance_id") == firstThree.id
            }
        )
        val plannedQueue = ReaderLibrary.playlist(fixture.id, view, lastOne.id)
        assertEquals(
            "Chapter three is only reachable by PlaybackService walking the next native cursor",
            listOf(lastOne.id),
            ReaderLibrary.objects(plannedQueue).map { it.getString("logical_id") },
        )

        queueOnly(fixture.book, lastOne.entry)
        awaitAutomaticFullTake(fixture, firstThree)
        assertExactFullTake(fixture, lastOne)
        assertExactFullTake(fixture, firstThree)
        val retainedMiddle = fixture.rows(two)
        assertEquals(64, retainedMiddle.size)
        assertUnheard(retainedMiddle)
        assertFalse(actuallyPlaying.contains(skippedTwo.id))
        assertUnheard(
            fixture.rows(one).filter {
                it.getLong("ordinal") < firstManifest.getLong("end_ordinal") - 1
            }
        )
        main { controller!!.pause() }
        fixture.select(listOf(one, two, three))
        val selectedPartial = fixture.chapter(two)
        assertTrue(selectedPartial.getBoolean("selected"))
        assertFalse(selectedPartial.getJSONObject("coverage").getBoolean("complete"))
        val selectedView = host.observeForPlayback(fixture.id, lastOne.id).getJSONObject("snapshot")
        val blockedQueue =
            ReaderLibrary.objects(ReaderLibrary.playlist(fixture.id, selectedView, lastOne.id))
        assertEquals(
            "The selected partial chapter may play its accepted first row, then must block chapter three",
            listOf(lastOne.id, skippedTwo.id),
            blockedQueue.map { it.getString("logical_id") },
        )
        val finalOrdinal = middleManifest.getLong("total_utterances") - 1
        assertTrue(
            "The original middle chapter must retain an uncovered interior",
            finalOrdinal > 64,
        )
        val finalTail = fixture.adopt(two, finalOrdinal, 1)
        assertEquals("final", finalTail.getString("status"))
        val lastTwo = fixture.tone(two, finalOrdinal)
        assertFalse(fixture.chapter(two).getJSONObject("coverage").getBoolean("complete"))
        val tailView = host.observeForPlayback(fixture.id, lastTwo.id).getJSONObject("snapshot")
        val visible =
            ReaderLibrary.objects(tailView.getJSONArray("window_rows")).map {
                it.getJSONObject("utterance").getString("logical_utterance_id")
            }
        assertTrue(
            "The native anchored page must contain the accepted final tail",
            visible.contains(lastTwo.id),
        )
        assertTrue(
            "The ready following chapter must actually be present in the same page",
            visible.contains(firstThree.id),
        )
        assertEquals(
            "An accepted final tail cannot prove complete selected chapter coverage",
            listOf(lastTwo.id),
            ReaderLibrary.objects(ReaderLibrary.playlist(fixture.id, tailView, lastTwo.id)).map {
                it.getString("logical_id")
            },
        )
        assertUnheard(listOf(fixture.row(two, finalOrdinal)))
    }

    @Test(timeout = 180_000)
    fun deselectingTheSoundingChapterFinishesItsTakeAndWaitsForTheNextChapterPrefix() {
        val fixture =
            fixture(
                "Chapter 1\n\n${sentences(3)}\n\nChapter 2\n\n${sentences(3)}\n\nChapter 3\n\n${sentences(180)}"
            )
        assertEquals(3, fixture.chapterIds.size)
        val (_, two, three) = fixture.chapterIds
        val middle = fixture.adopt(two, 0, 64)
        assertEquals("final", middle.getString("status"))
        // This case observes native active-take state while Media3 is still sounding, then
        // dispatches a selection command. The end-only fixtures need no such overlap window.
        val current = fixture.tone(two, middle.getLong("end_ordinal") - 1, durationMs = 5_000)
        val farManifest = fixture.adopt(three, 100, 64)
        assertEquals(100L, farManifest.getLong("start_ordinal"))
        assertEquals(164L, farManifest.getLong("end_ordinal"))
        val far = fixture.tone(three, 100)
        fixture.select(listOf(two, three))
        queueOnly(fixture.book, current.entry)
        var soundingFlags = "unobserved"
        try {
            await("The exact current take must really be sounding before chapter deselection") {
                val playback = fixture.head().getJSONObject("playback")
                val player = main {
                    controller!!.isPlaying to (controller!!.currentMediaItem?.mediaId == current.id)
                }
                val flags = listOf(player.first, player.second,
                    playback.optString("logical_utterance_id") == current.id,
                    playback.optString("intent") == "playing", playback.optJSONObject("active_take") != null)
                soundingFlags = flags.joinToString(",") { if (it) "1" else "0" }
                flags.all { it }
            }
        } catch (failure: AssertionError) {
            throw AssertionError("Sounding precondition failed: flags[isPlaying,playerId,nativeId,nativePlaying,activeTake]=$soundingFlags; frames=${current.frames}", failure)
        }
        fixture.select(listOf(three))
        assertTrue(
            "Deselecting a genuinely sounding chapter must freeze finish-current playback",
            fixture.head().getJSONObject("playback").getBoolean("finish_current_utterance"),
        )
        awaitRealEnd(fixture, current)
        assertExactFullTake(fixture, current)
        assertFalse(fixture.chapter(two).getBoolean("selected"))
        assertFalse(fixture.chapter(three).getJSONObject("coverage").getBoolean("complete"))
        await(
            "The next selected chapter must request its missing prefix, not its accepted far window"
        ) {
            fixture.head().optJSONObject("planning_locator")?.let {
                it.getString("chapter_id") == three && it.getLong("ordinal") == 0L
            } == true
        }
        // Exercise more than two actual syncQueue ticks while only the far window is ready.
        val through = SystemClock.elapsedRealtime() + 2_200
        while (SystemClock.elapsedRealtime() < through) {
            assertFalse(
                "A deselected predecessor cannot authorize a far-window jump",
                actuallyPlaying.contains(far.id),
            )
            assertFalse(
                "The far placement must not even be appended to the real Media3 queue",
                main {
                    (0 until controller!!.mediaItemCount).any {
                        controller!!.getMediaItemAt(it).mediaId == far.id
                    }
                },
            )
            Thread.sleep(40)
        }
        assertUnheard(listOf(fixture.soundedRow(far)))
        fixture.adopt(three, 0, 64)
        val firstIncluded =
            fixture
                .rows(three)
                .first {
                    it.getLong("ordinal") < 64 &&
                        it.getJSONObject("utterance").getBoolean("included")
                }
                .getLong("ordinal")
        val prefix = fixture.tone(three, firstIncluded)
        awaitAutomaticFullTake(fixture, prefix)
        assertExactFullTake(fixture, current)
        assertExactFullTake(fixture, prefix)
        assertFalse(actuallyPlaying.contains(far.id))
        assertUnheard(listOf(fixture.soundedRow(far)))
        assertUnheard(fixture.rows(two).filter { it.getLong("ordinal") < current.ordinal })
    }

    private data class Sounded(
        val chapter: String,
        val ordinal: Long,
        val id: String,
        val take: JSONObject,
        val frames: Long,
        val entry: JSONObject,
    )

    private inner class Fixture(
        val book: JSONObject,
        val profile: JSONObject,
        val assignment: JSONObject,
    ) {
        val id = book.getString("id")
        val plans = ReaderLibrary.objects(book.getJSONArray("chapter_plans"))
        val chapterIds = plans.map { it.getString("chapter_id") }
        private val registered = mutableSetOf<String>()

        fun head() = host.windowHead(id)

        fun select(ids: List<String>) {
            host.commandBounded(
                id,
                "set_chapter_selection",
                JSONObject().put("chapter_ids", JSONArray(ids)),
            )
        }

        fun chapter(chapter: String): JSONObject = stable {
            host.windowItems(head(), "chapters", chapter).single()
        }

        fun rows(chapter: String): List<JSONObject> = stable {
            host.windowItems(head(), "utterances", chapter).toList()
        }

        fun row(chapter: String, ordinal: Long): JSONObject = stable {
            host.windowItems(head(), "utterances", chapter).first {
                it.getLong("ordinal") == ordinal
            }
        }

        /** Poll only the played placement; heard proof does not scan the book's other pages. */
        fun soundedRow(sounded: Sounded): JSONObject = stable {
            val page =
                host.windowPage(head(), "utterances", maxItems = 1, anchorLogicalId = sounded.id)
            if (page.getBoolean("reset_required")) throw WindowReader.RevisionChanged()
            page.getJSONArray("items").getJSONObject(0).also {
                assertEquals(
                    sounded.id,
                    it.getJSONObject("utterance").getString("logical_utterance_id"),
                )
            }
        }

        private fun <T> stable(read: () -> T): T {
            repeat(10) {
                try {
                    return read()
                } catch (_: WindowReader.RevisionChanged) {
                    Thread.sleep(20)
                }
            }
            return read()
        }

        fun adopt(chapterId: String, start: Long, maximum: Int): JSONObject {
            val plan = plans.single { it.getString("chapter_id") == chapterId }
            val inputs =
                JSONObject()
                    .put("reading_book", book.getJSONObject("reading_ref"))
                    .put("segmentation", plan.getJSONObject("segmentation"))
                    .put("attribution", plan.getJSONObject("attribution"))
                    .put("voice_assignment", assignment)
            val grants = host.operationGrants(inputs)
            if (registered.add(chapterId)) {
                val roots =
                    listOf("reading_book", "segmentation", "attribution", "voice_assignment").map {
                        inputs.getJSONObject(it)
                    }
                host.commandBounded(
                    id,
                    "accept_artifacts",
                    JSONObject()
                        .put("artifacts", JSONArray(roots))
                        .put("input_artifacts", JSONArray(grants)),
                )
            }
            val output =
                host.invoke(
                    "conductor",
                    "conductor.plan_window",
                    JSONObject(inputs.toString())
                        .put("start_ordinal", start)
                        .put("max_utterances", maximum)
                        .put("max_script_bytes", WindowReader.MAX_BYTES),
                    grants,
                    requiredFeatures = PlanSemantics.requiredFeatures("conductor.plan_window"),
                )
            val fragment =
                output.single { it.getString("schema_id") == "whisperbook.script_fragment" }
            host.commandBounded(
                id,
                "adopt_script_fragment",
                JSONObject()
                    .put("fragment", fragment)
                    .put("input_artifacts", JSONArray(host.closure(fragment))),
            )
            return host.artifact(fragment)
        }

        fun tone(chapter: String, ordinal: Long, durationMs: Int = 800): Sounded {
            val row = row(chapter, ordinal)
            val u = row.getJSONObject("utterance")
            assertTrue(
                "Authored WAV takes target included body passages, never excluded headings",
                u.getBoolean("included"),
            )
            val payload =
                JSONObject()
                    .put("script", row.getJSONObject("script"))
                    .put("utterance_id", u.getString("script_utterance_id"))
            val prepared =
                host.invoke(
                    "voice",
                    "voice.prepare",
                    payload,
                    host.operationGrants(payload),
                    pinnedProfile = profile,
                )
            val renderRef =
                prepared.single { it.getString("schema_id") == "whisperbook.render_request" }
            val render = host.artifact(renderRef)
            val frames = durationMs * 24
            val frequency = 330 + (ordinal % 200).toInt()
            val pcm =
                ShortArray(frames) { frame ->
                    val fade = minOf(1.0, frame / 240.0, (frames - frame - 1) / 240.0)
                    (sin(2 * PI * frequency * frame / 24_000) * 4000 * fade).toInt().toShort()
                }
            val wav = PlatformAudio.wav(pcm, 24_000)
            assertEquals(frames.toLong(), WavInfo.parse(wav).frames)
            val audio = host.put(wav, "whisperbook.audio_bytes", "audio/wav")
            val takeRef =
                host.putJson(
                    NativeComposition.envelope("take")
                        .put("render_request", renderRef)
                        .put("audio", audio)
                        .put("take_id", "authored-window-tone-${UUID.randomUUID()}")
                        .put("sample_rate", 24_000)
                        .put("channels", 1)
                        .put("sample_frames", frames)
                        .put("encoding", "wav")
                        .put("variant_id", render.getString("variant_id"))
                )
            val registration = JSONObject().put("artifacts", JSONArray().put(renderRef))
                .put("input_artifacts", JSONArray(host.closure(renderRef))).toString()
            val timingPayload = JSONObject().put("take", takeRef).put("render_request", renderRef)
            val makeTiming = host.preparedInvocation("voice", "voice.timing", timingPayload,
                host.operationGrants(timingPayload), JSONObject(), profile)
            val (_, timingOutputs) = runBlocking {
                PreparationBarrier.joinScoped({ assertEquals(id, host.currentBookId()) }, {
                    host.commandBounded(id, "accept_artifacts", JSONObject(registration))
                }, makeTiming)
            }
            val timing = timingOutputs.single { it.getString("schema_id") == "whisperbook.timing" }
            val current = row(chapter, ordinal).getJSONObject("utterance")
            host.commandBounded(
                id,
                "adopt_take",
                JSONObject()
                    .put("logical_utterance_id", current.getString("logical_utterance_id"))
                    .put("take", takeRef)
                    .put("derivation_key", current.getString("wanted_key"))
                    .put(
                        "quality",
                        JSONObject()
                            .put("accepted", true)
                            .put("diagnostic", false)
                            .put(
                                "reason",
                                "Authorized authored WAV fixture for real Media3 frame-accounting tests only; narration quality is not assessed",
                            ),
                    )
                    .put("timing", timing)
                    .put("input_artifacts", JSONArray(host.closure(listOf(takeRef, timing)))),
            )
            val adopted = row(chapter, ordinal).getJSONObject("utterance")
            val take = adopted.getJSONObject("adopted_take")
            assertEquals(NativeComposition.canonical(timing), NativeComposition.canonical(take.getJSONObject("timing")))
            assertEquals(
                NativeComposition.canonical(takeRef),
                NativeComposition.canonical(take.getJSONObject("take")),
            )
            val entry =
                JSONObject()
                    .put("book_id", id)
                    .put("utterance_id", adopted.getString("script_utterance_id"))
                    .put("logical_id", adopted.getString("logical_utterance_id"))
                    .put("text", adopted.getString("text"))
                    .put("audio", take.getJSONObject("audio"))
                    .put("take", take.getJSONObject("take"))
                    .put("sample_rate", take.getInt("sample_rate"))
                    .put("sample_frames", take.getLong("sample_frames"))
            return Sounded(
                chapter,
                ordinal,
                adopted.getString("logical_utterance_id"),
                takeRef,
                frames.toLong(),
                entry,
            )
        }
    }

    private fun fixture(text: String): Fixture {
        assertTrue(host.supportsFeature(WindowReader.FEATURE))
        val book = host.importText("Authored bounded playback ${UUID.randomUUID()}", text, "en")
        val settings =
            JSONObject()
                .put("sample_rate", 24_000)
                .put("rate_wpm", 175)
                .put("voice_binding_version", "authored-window-media3-v1")
                .put(
                    "platform_voice_fingerprint",
                    "authored-test-WAV-fixture-not-an-installed-engine",
                )
                .put("system_engine_version", "authored-fixture-v1")
        val profile = host.profile("voice", settings)
        host.commandBounded(
            book.getString("id"),
            "set_profile",
            JSONObject().put("profile", profile),
        )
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
                                        "Authored playback-only WAV fixtures; no voice assets or narration-quality claim",
                                    )
                                    .put("model_assets", JSONArray())
                            ),
                    )
            )
        val payload =
            JSONObject()
                .put("cast_candidates", book.getJSONObject("candidates"))
                .put("voice_library", library)
        val assignment =
            host
                .invoke(
                    "voice",
                    "voice.suggest",
                    payload,
                    host.operationGrants(payload),
                    pinnedProfile = profile,
                )
                .single()
        return Fixture(book, profile, assignment)
    }

    /**
     * The initial queue contains one already-adopted item; later items come only from syncQueue.
     */
    private fun queueOnly(book: JSONObject, entry: JSONObject) {
        val item =
            MediaItem.Builder()
                .setMediaId(entry.getString("logical_id"))
                .setUri(Uri.fromFile(host.objectFile(entry.getJSONObject("audio"))))
                .setMediaMetadata(
                    MediaMetadata.Builder()
                        .setTitle(book.getString("name"))
                        .setArtist("Authored playback acceptance")
                        .setExtras(
                            Bundle().apply {
                                putString("book_id", book.getString("id"))
                                putString("queue_token", UUID.randomUUID().toString())
                                putLong("requested_start_frame", 0)
                                putInt("sample_rate", entry.getInt("sample_rate"))
                                putLong("sample_frames", entry.getLong("sample_frames"))
                                putString("take", entry.getJSONObject("take").toString())
                            }
                        )
                        .build()
                )
                .build()
        main {
            controller!!.pause()
            controller!!.setMediaItems(listOf(item), 0, 0)
            controller!!.prepare()
            controller!!.play()
        }
    }

    private fun awaitRealEnd(fixture: Fixture, sounded: Sounded) {
        await("The original one-item queue must reach its actual Media3 end") {
            main { controller!!.playbackState == Player.STATE_ENDED } &&
                heardExactly(fixture, sounded)
        }
        assertTrue(
            "The initial adopted WAV must actually play",
            actuallyPlaying.contains(sounded.id),
        )
    }

    private fun awaitAutomaticFullTake(fixture: Fixture, sounded: Sounded) {
        await(
            "PlaybackService must automatically sound the newly ready adjacent adopted WAV",
            30_000,
        ) {
            actuallyPlaying.contains(sounded.id) && heardExactly(fixture, sounded)
        }
    }

    private fun heardExactly(fixture: Fixture, sounded: Sounded): Boolean {
        val u = fixture.soundedRow(sounded).getJSONObject("utterance")
        val ranges =
            u.getJSONObject("heard_ranges").optJSONArray(sounded.take.getString("sha256"))
                ?: return false
        return u.getBoolean("heard_complete") &&
            ranges.length() == 1 &&
            ranges.getJSONArray(0).getLong(0) == 0L &&
            ranges.getJSONArray(0).getLong(1) == sounded.frames
    }

    private fun assertExactFullTake(fixture: Fixture, sounded: Sounded) {
        assertTrue(
            "Only the actually played take may have exact [0,total] heard coverage",
            heardExactly(fixture, sounded),
        )
    }

    private fun assertUnheard(rows: List<JSONObject>) {
        assertTrue("The fixture must retain actual unplayed placements", rows.isNotEmpty())
        rows.forEach { row ->
            val u = row.getJSONObject("utterance")
            assertFalse(u.getString("logical_utterance_id"), u.getBoolean("heard_complete"))
            assertEquals(
                u.getString("logical_utterance_id"),
                0,
                u.getJSONObject("heard_ranges").length(),
            )
        }
    }

    /** One paragraph per sentence, so that each stays one utterance (not one speaker's passage). */
    private fun sentences(count: Int) =
        (0 until count).joinToString("\n\n") {
            "The lantern beside marker $it shines across the quiet garden."
        }

    private fun strings(values: JSONArray) = (0 until values.length()).map { values.getString(it) }
}
