package com.whisperbook.modular

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Emulator-only acceptance gates using the installed Cast and Voice processors, not test audio. */
@RunWith(AndroidJUnit4::class)
class ProgressiveAcceptanceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val instrumentation
        get() = InstrumentationRegistry.getInstrumentation()

    private fun objects(array: JSONArray?) = ReaderLibrary.objects(array)

    private fun snapshot(host: NativeComposition, id: String) =
        host.observe(id).getJSONObject("snapshot")

    private fun passages(view: JSONObject) =
        objects(view.optJSONArray("utterances")).filter { it.optBoolean("included", true) }

    private fun adopted(view: JSONObject) =
        passages(view).filter { it.optJSONObject("adopted_take") != null }

    private fun takeHashes(view: JSONObject) =
        adopted(view).associate {
            it.getString("logical_utterance_id") to
                it.getJSONObject("adopted_take").getJSONObject("take").getString("sha256")
        }

    private fun status(host: NativeComposition) =
        runCatching { JSONObject(File(host.home, "preparation.json").readText()) }
            .getOrDefault(JSONObject())

    /** Condition polling keeps native failures visible; no minute-long blind sleeps. */
    private suspend fun await(
        message: String,
        host: NativeComposition,
        timeout: Long = 180_000,
        poll: Long = 100,
        condition: () -> Boolean,
    ) {
        val deadline = android.os.SystemClock.elapsedRealtime() + timeout
        while (android.os.SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            delay(poll)
        }
        fail("$message; preparation=${status(host)}; current=${host.current()}")
    }

    private fun main(block: () -> Unit) = instrumentation.runOnMainSync(block)

    private suspend fun reader(host: NativeComposition) {
        main {
            val monitor =
                androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
            androidx.test.runner.lifecycle.Stage.values()
                .flatMap { monitor.getActivitiesInStage(it) }
                .distinct()
                .filterIsInstance<MainActivity>()
                .forEach { it.finish() }
        }
        await("Old reader must close before opening this fixture", host, 15_000) {
            var gone = false
            main {
                gone =
                    androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                        .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED)
                        .none { it is MainActivity }
            }
            gone
        }
        main {
            context.startActivity(
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
        await("Fixture reader must resume", host, 15_000) {
            var resumed = false
            main {
                resumed =
                    androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                        .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED)
                        .any { it is MainActivity }
            }
            resumed
        }
        // The app opens on "Your stories": step into the story this fixture made current.
        await("The fixture's story must open from Your stories", host, 15_000) {
            click("Continue the story") || click("Begin the story")
        }
    }

    private fun nodes(): List<AccessibilityNodeInfo> {
        val result = mutableListOf<AccessibilityNodeInfo>()
        fun visit(node: AccessibilityNodeInfo?) {
            if (node == null) return
            result += node
            for (index in 0 until node.childCount) visit(node.getChild(index))
        }
        visit(instrumentation.uiAutomation.rootInActiveWindow)
        return result
    }

    private fun visible(text: String) =
        nodes().any {
            it.text?.toString()?.contains(text) == true ||
                it.contentDescription?.toString()?.contains(text) == true
        }

    private fun click(label: String, occurrence: Int = 0): Boolean {
        var node =
            nodes()
                .filter {
                    it.text?.toString() == label || it.contentDescription?.toString() == label
                }
                .getOrNull(occurrence) ?: return false
        while (!node.isClickable) node = node.parent ?: return false
        return node.isEnabled && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    /** A Contents row is described as "number, title, state"; tapping it starts listening there. */
    private fun chapterRows() =
        nodes().filter { it.contentDescription?.toString()?.matches(Regex("\\d+, .+")) == true }

    private fun clickChapter(number: Int): Boolean {
        var node =
            chapterRows().firstOrNull {
                it.contentDescription.toString().startsWith("$number, ")
            } ?: return false
        while (!node.isClickable) node = node.parent ?: return false
        return node.isEnabled && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    }

    private suspend fun clickWhenVisible(
        label: String,
        host: NativeComposition,
        occurrence: Int = 0,
    ) {
        await("Visible control '$label' must be operable", host, 15_000) {
            click(label, occurrence)
        }
    }

    private fun prepare(id: String) {
        ContextCompat.startForegroundService(
            context,
            Intent(context, PreparationService::class.java).putExtra("book_id", id),
        )
    }

    private fun workerPid(worker: String): Int? =
        context
            .getSystemService(android.app.ActivityManager::class.java)
            .runningAppProcesses
            .orEmpty()
            .firstOrNull { it.processName == "${context.packageName}:$worker" }
            ?.pid

    private fun activeChapterRequest(host: NativeComposition, id: String): JSONObject? =
        runCatching {
                val active = JSONObject(File(host.home, "active-import.json").readText())
                JSONObject(
                        File(host.home, "imports/${active.getString("id")}/request.json").readText()
                    )
                    .takeIf { it.optString("mode") == "chapter" && it.optString("book_id") == id }
            }
            .getOrNull()

    private fun controller(): MediaController {
        lateinit var future: com.google.common.util.concurrent.ListenableFuture<MediaController>
        main {
            future =
                MediaController.Builder(
                        context,
                        SessionToken(context, ComponentName(context, PlaybackService::class.java)),
                    )
                    .buildAsync()
        }
        return future.get(15, TimeUnit.SECONDS)
    }

    private suspend fun ready(host: NativeComposition, id: String) {
        await("All three real chapter handoffs must finish", host, 480_000) {
            val state = status(host)
            assertNotEquals("Native preparation failed: $state", "error", state.optString("state"))
            val book = host.current()!!
            book.getJSONArray("pending_chapters").length() == 0 &&
                state.optString("book_id") == id &&
                state.optString("state") == "ready"
        }
        val view = snapshot(host, id)
        assertEquals(3, view.getJSONObject("script_refs").length())
        assertTrue(passages(view).isNotEmpty())
        assertEquals(
            "Every included passage must have a real adopted take",
            passages(view).size,
            adopted(view).size,
        )
    }

    private fun assertTakesRetained(before: Map<String, String>, after: JSONObject) {
        val hashes = takeHashes(after)
        for ((id, hash) in before) assertEquals(
            "Accepted take $id must not regenerate",
            hash,
            hashes[id],
        )
    }

    /**
     * Restores defaults/current book; authored fixtures and their evidence remain in the library.
     */
    private suspend fun fixture(
        label: String,
        test: suspend (NativeComposition, JSONObject) -> Unit,
    ) {
        assertTrue(
            "Never run these expensive acceptance gates on a phone",
            Build.HARDWARE in setOf("ranchu", "goldfish") || Build.MODEL.startsWith("sdk_gphone"),
        )
        // Start here and retry use the reader's preparation action, which requests this permission.
        // Set up its prerequisite so the system permission dialog cannot mask the controls under test.
        if (Build.VERSION.SDK_INT >= 33) {
            instrumentation.uiAutomation.grantRuntimePermission(
                context.packageName,
                Manifest.permission.POST_NOTIFICATIONS,
            )
            assertEquals(
                "Notification permission must be settled before exercising reader controls",
                PackageManager.PERMISSION_GRANTED,
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS),
            )
        }
        val host = NativeComposition(context)
        val packs = ModelPacks(context)
        assertTrue("Install the pinned English Supertonic pack first", packs.installed("voice"))
        assertTrue("Install the pinned local neural Cast pack first", packs.installed("cast"))
        val selection = File(host.home, "models/selection.json")
        val savedSelection = selection.takeIf { it.exists() }?.readBytes()
        val previousId = host.current()?.getString("id")
        var fixtureId: String? = null
        try {
            context.stopService(Intent(context, PlaybackService::class.java))
            reader(host)
            packs.select("voice", true)
            packs.select("cast", true)
            val book =
                host.importOnWorker(
                    "Progressive acceptance $label ${UUID.randomUUID()}",
                    ("Chapter 1\n\n\"Wait by the gate,\" Alice said. The garden was quiet.\n\n" +
                            "Chapter 2\n\n\"Listen to the sea,\" Bob said.\n\n" +
                            "Chapter 3\n\n\"Come into the light,\" Alice said.")
                        .toByteArray(),
                    "text/plain",
                    "en",
                )
            fixtureId = book.getString("id")
            assertTrue(book.getBoolean("progressive_analysis"))
            assertEquals(
                "All chapters segment before first Voice",
                3,
                book.getJSONArray("chapter_segments").length(),
            )
            assertEquals(
                "Only the first neural attribution is initially accepted",
                1,
                book.getJSONArray("chapter_plans").length(),
            )
            assertEquals(2, book.getJSONArray("pending_chapters").length())
            assertNotEquals("default", book.getJSONObject("cast_profile").getString("profile_id"))
            File(host.home, "preparation.json").delete()
            reader(host)
            test(host, book)
        } finally {
            withContext(NonCancellable) {
                try {
                    if (fixtureId != null && host.current()?.optString("id") == fixtureId) {
                        ChapterPipeline.cancelImport(host)
                        context.stopService(Intent(context, PreparationService::class.java))
                        context.stopService(Intent(context, PlaybackService::class.java))
                        ChapterPipeline.awaitExit(context, "import")
                        ChapterPipeline.awaitExit(context, "preparation")
                        previousId?.let { host.openBook(it) }
                    }
                } finally {
                    if (savedSelection == null) selection.delete()
                    else NativeComposition.atomic(selection, savedSelection)
                }
            }
        }
    }

    @Test
    fun progressiveChaptersStreamThroughMedia3WithoutRegeneratingAcceptedTakes() = runBlocking {
        withTimeout(600_000) {
            fixture("sequential") { host, book ->
                val id = book.getString("id")
                val voicePin =
                    NativeComposition.canonical(snapshot(host, id).getJSONObject("profile"))
                val castPin = NativeComposition.canonical(book.getJSONObject("cast_profile"))
                prepare(id)
                await("First adopted speech must precede later Cast completion", host) {
                    adopted(snapshot(host, id)).isNotEmpty()
                }
                val firstView = snapshot(host, id)
                val firstTakes = takeHashes(firstView)
                assertTrue(
                    "First actual WAV must be available while later chapters are pending",
                    host.current()!!.getJSONArray("pending_chapters").length() > 0,
                )
                for (passage in adopted(firstView)) {
                    val take = passage.getJSONObject("adopted_take")
                    val wav =
                        WavInfo.parse(host.objectFile(take.getJSONObject("audio")).readBytes())
                    assertTrue(wav.frames > 0)
                    assertEquals(44100, wav.sampleRate)
                    val render =
                        host.artifact(
                            host
                                .artifact(take.getJSONObject("take"))
                                .getJSONObject("render_request")
                        )
                    assertEquals("supertonic3", render.getString("engine_id"))
                }
                assertTrue(
                    "The first adopted WAV must already be playable",
                    ReaderLibrary.playlist(id, firstView).length() > 0,
                )
                val first = adopted(firstView).first()
                val firstId = first.getString("logical_utterance_id")
                val savedFrame =
                    minOf(4410L, first.getJSONObject("adopted_take").getLong("sample_frames") / 4) /
                        441 * 441
                host.command(
                    id,
                    "set_listening_position",
                    JSONObject()
                        .put("logical_utterance_id", firstId)
                        .put("sample_frame", savedFrame),
                )
                val player = controller()
                val transitions = mutableListOf<String>()
                try {
                    main {
                        player.addListener(
                            object : Player.Listener {
                                override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
                                    item?.mediaId?.let {
                                        if (transitions.lastOrNull() != it) transitions += it
                                    }
                                }
                            }
                        )
                    }
                    clickWhenVisible("Play", host)
                    await("First WAV must play through the actual MediaSession", host, 15_000) {
                        var playing = false
                        main {
                            playing =
                                player.isPlaying && player.currentMediaItem?.mediaId == firstId
                            if (playing)
                                assertTrue(player.currentPosition >= savedFrame * 1000 / 44100)
                        }
                        playing
                    }
                    ready(host, id)
                    val completed = snapshot(host, id)
                    val expected = passages(completed).map { it.getString("logical_utterance_id") }
                    await(
                        "Media3 must append every newly ready chapter and finish in reading order",
                        host,
                        90_000,
                    ) {
                        var ended = false
                        main {
                            ended =
                                player.playbackState == Player.STATE_ENDED &&
                                    player.currentMediaItem?.mediaId == expected.last()
                        }
                        ended
                    }
                    var heard = emptyList<String>()
                    main { heard = transitions.toList() }
                    assertEquals(
                        "An unavailable middle chapter must never be skipped",
                        expected,
                        heard,
                    )
                    assertTakesRetained(firstTakes, snapshot(host, id))
                    assertEquals(
                        voicePin,
                        NativeComposition.canonical(snapshot(host, id).getJSONObject("profile")),
                    )
                    assertEquals(
                        castPin,
                        NativeComposition.canonical(host.current()!!.getJSONObject("cast_profile")),
                    )
                    main { player.pause() }
                    await("Final exact-take completion must reach Conductor", host, 10_000) {
                        val view = snapshot(host, id)
                        passages(view).last().optBoolean("heard_complete") &&
                            view.getJSONObject("playback").optString("intent") == "paused"
                    }
                    // Conductor may legitimately clear its cursor at the end of the entire book.
                    val cursor =
                        NativeComposition.canonical(snapshot(host, id).getJSONObject("playback"))
                    host.openBook(id)
                    assertTakesRetained(firstTakes, snapshot(host, id))
                    assertEquals(
                        "Reopening must retain the final listening/completion state",
                        cursor,
                        NativeComposition.canonical(snapshot(host, id).getJSONObject("playback")),
                    )
                    println(
                        "PROGRESSIVE_SEQUENTIAL first_wav_before_later_cast=true media3_order=${heard.size} accepted_takes_preserved=true pins_preserved=true cursor_preserved=true"
                    )
                } finally {
                    main {
                        player.pause()
                        player.release()
                    }
                }
            }
        }
    }

    @Test
    fun startHereDuringFirstVoicePrioritizesThirdChapterWithoutLateRewind() = runBlocking {
        withTimeout(600_000) {
            fixture("start-here") { host, book ->
                val id = book.getString("id")
                val chapters =
                    objects(book.getJSONObject("reading").getJSONArray("chapters")).map {
                        it.getString("chapter_id")
                    }
                clickWhenVisible("Contents", host)
                await("Contents must list all three chapters to start from", host, 15_000) {
                    chapterRows().size == 3
                }
                prepare(id)
                await(
                    "Request priority while first Voice is actually producing speech",
                    host,
                    poll = 20,
                ) {
                    adopted(snapshot(host, id)).isNotEmpty() &&
                        workerPid("preparation") != null &&
                        host.current()!!.getJSONArray("chapter_plans").length() == 1
                }
                val firstTakes = takeHashes(snapshot(host, id))
                assertTrue("Starting from the third chapter in Contents must work", clickChapter(3))
                await("Start here must persist a pending chapter request", host, 15_000, 20) {
                    host.current()!!.optString("requested_chapter_id") == chapters[2]
                }
                await(
                    "Priority must survive outgoing Voice metadata and prepare chapter three next",
                    host,
                    240_000,
                ) {
                    val current = host.current()!!
                    val planned =
                        objects(current.getJSONArray("chapter_plans")).map {
                            it.getString("chapter_id")
                        }
                    if (chapters[2] !in planned) {
                        assertEquals(
                            "An older worker must not erase explicit priority",
                            chapters[2],
                            current.optString("requested_chapter_id"),
                        )
                        assertFalse(
                            "Default chapter two cannot take priority over Start here",
                            chapters[1] in planned,
                        )
                    }
                    adopted(snapshot(host, id)).any { it.getString("chapter_id") == chapters[2] }
                }
                val prioritized = snapshot(host, id)
                assertTrue(
                    "Chapter two must still be pending when prioritized audio is adopted",
                    (0 until host.current()!!.getJSONArray("pending_chapters").length()).any {
                        host.current()!!.getJSONArray("pending_chapters").getString(it) ==
                            chapters[1]
                    },
                )
                val firstId =
                    passages(prioritized)
                        .first { it.getString("chapter_id") == chapters[0] }
                        .getString("logical_utterance_id")
                val chapterById =
                    passages(prioritized).associate {
                        it.getString("logical_utterance_id") to it.getString("chapter_id")
                    }
                val defaultQueue = objects(ReaderLibrary.playlist(id, prioritized, firstId))
                assertTrue(
                    "A default queue from chapter one must stop at the unprepared chapter two",
                    defaultQueue.all { chapterById[it.getString("logical_id")] == chapters[0] },
                )
                val third =
                    adopted(prioritized)
                        .first { it.getString("chapter_id") == chapters[2] }
                        .getString("logical_utterance_id")
                assertEquals(
                    "Explicit Start here must move the saved cursor to chapter three",
                    third,
                    prioritized.getJSONObject("playback").getString("logical_utterance_id"),
                )
                val player = controller()
                try {
                    clickWhenVisible("Play", host)
                    await(
                        "Explicit chapter three must be playable despite the earlier gap",
                        host,
                        15_000,
                    ) {
                        var playing = false
                        main {
                            playing = player.isPlaying && player.currentMediaItem?.mediaId == third
                        }
                        playing
                    }
                    main { player.pause() }
                    await(
                        "Explicit listening intent must settle before later chapters arrive",
                        host,
                        10_000,
                    ) {
                        val playback = snapshot(host, id).getJSONObject("playback")
                        playback.optString("intent") == "paused" &&
                            playback.optString("logical_utterance_id") == third
                    }
                    ready(host, id)
                    assertTakesRetained(firstTakes, snapshot(host, id))
                    assertEquals(
                        "Later chapter two must not rewind explicit listening intent",
                        third,
                        snapshot(host, id)
                            .getJSONObject("playback")
                            .getString("logical_utterance_id"),
                    )
                    main { assertEquals(third, player.currentMediaItem?.mediaId) }
                    host.openBook(id)
                    assertEquals(
                        third,
                        snapshot(host, id)
                            .getJSONObject("playback")
                            .getString("logical_utterance_id"),
                    )
                    println(
                        "PROGRESSIVE_PRIORITY visible_start_here=chapter3 outgoing_voice_priority_preserved=true default_gap_preserved=true explicit_media3_seek=true late_chapter_no_rewind=true"
                    )
                } finally {
                    main {
                        player.pause()
                        player.release()
                    }
                }
            }
        }
    }

    @Test
    fun killedProgressiveCastShowsRetryAndPreservesAdoptedSpeechAndCursor() = runBlocking {
        withTimeout(600_000) {
            fixture("worker-retry") { host, book ->
                val id = book.getString("id")
                prepare(id)
                await("Later real Cast worker must start after first adopted speech", host) {
                    adopted(snapshot(host, id)).isNotEmpty() &&
                        workerPid("import") != null &&
                        activeChapterRequest(host, id) != null &&
                        status(host).optString("phase") == "cast"
                }
                val before = snapshot(host, id)
                val hashes = takeHashes(before)
                val first = adopted(before).first()
                val firstId = first.getString("logical_utterance_id")
                val savedFrame =
                    minOf(4410L, first.getJSONObject("adopted_take").getLong("sample_frames") / 4) /
                        441 * 441
                host.command(
                    id,
                    "set_listening_position",
                    JSONObject()
                        .put("logical_utterance_id", firstId)
                        .put("sample_frame", savedFrame),
                )
                val killedPid =
                    workerPid("import") ?: error("Expected the real isolated Cast process")
                android.os.Process.killProcess(killedPid)
                ChapterPipeline.awaitExit(context, "import", killedPid)
                await("Reader must visibly explain the interrupted Cast worker", host, 20_000) {
                    visible("Preparation was interrupted") && visible("Try again")
                }
                assertTakesRetained(hashes, snapshot(host, id))
                assertEquals(
                    firstId,
                    snapshot(host, id).getJSONObject("playback").getString("logical_utterance_id"),
                )
                val player = controller()
                try {
                    clickWhenVisible("Play", host)
                    await(
                        "Accepted audio must remain playable while Cast is stopped",
                        host,
                        15_000,
                    ) {
                        var playing = false
                        main {
                            playing =
                                player.isPlaying && player.currentMediaItem?.mediaId == firstId
                        }
                        playing
                    }
                    await(
                        "Playing intent must reach Conductor before requesting pause",
                        host,
                        10_000,
                    ) {
                        val playback = snapshot(host, id).getJSONObject("playback")
                        playback.optString("intent") == "playing" &&
                            playback.optString("logical_utterance_id") == firstId &&
                            playback.optLong("sample_frame") >= savedFrame
                    }
                    val beforePause = snapshot(host, id).getJSONObject("playback")
                    assertEquals(firstId, beforePause.getString("logical_utterance_id"))
                    val minimumPausedFrame = maxOf(savedFrame, beforePause.getLong("sample_frame"))
                    main { player.pause() }
                    var previousPausedFrame: Long? = null
                    var stablePausedPolls = 0
                    var resume = JSONObject()
                    await("Authoritative paused cursor must settle before retry", host, 10_000) {
                        var controllerPaused = false
                        main {
                            controllerPaused = !player.isPlaying && !player.playWhenReady
                            assertEquals(
                                "Pausing must retain the sounding passage",
                                firstId,
                                player.currentMediaItem?.mediaId,
                            )
                        }
                        val playback = snapshot(host, id).getJSONObject("playback")
                        if (!controllerPaused || playback.optString("intent") != "paused") {
                            stablePausedPolls = 0
                            false
                        } else {
                            assertEquals(
                                "Pause must persist the same listening passage",
                                firstId,
                                playback.getString("logical_utterance_id"),
                            )
                            val frame = playback.getLong("sample_frame")
                            assertTrue(
                                "Pause must retain all already stored listening progress",
                                frame >= minimumPausedFrame,
                            )
                            previousPausedFrame?.let {
                                assertTrue(
                                    "The settling paused cursor must never rewind",
                                    frame >= it,
                                )
                            }
                            stablePausedPolls =
                                if (previousPausedFrame == frame) stablePausedPolls + 1 else 1
                            previousPausedFrame = frame
                            // pause() crosses IPC; Conductor owns the exact frame after it settles.
                            resume = JSONObject(playback.toString())
                            stablePausedPolls >= 2
                        }
                    }
                    val resumeId = resume.getString("logical_utterance_id")
                    val resumeFrame = resume.getLong("sample_frame")
                    assertTrue(resumeFrame >= savedFrame)
                    clickWhenVisible("Try again", host)
                    ready(host, id)
                    val after = snapshot(host, id)
                    assertTakesRetained(hashes, after)
                    assertEquals(
                        "Retry must keep the existing listening passage",
                        resumeId,
                        after.getJSONObject("playback").getString("logical_utterance_id"),
                    )
                    assertEquals(
                        "Retry must not reset the paused sample frame",
                        resumeFrame,
                        after.getJSONObject("playback").getLong("sample_frame"),
                    )
                    host.openBook(id)
                    assertTakesRetained(hashes, snapshot(host, id))
                    println(
                        "PROGRESSIVE_RECOVERY killed_cast_pid=$killedPid visible_error=true visible_retry=true accepted_audio_playable=true takes_and_resume_preserved=true"
                    )
                } finally {
                    main {
                        player.pause()
                        player.release()
                    }
                }
            }
        }
    }
}
