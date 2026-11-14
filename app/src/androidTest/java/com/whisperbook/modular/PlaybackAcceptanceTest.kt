package com.whisperbook.modular

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import androidx.core.content.ContextCompat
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
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real adopted Supertonic WAVs through the app's MediaSession, with no synthetic heard commands.
 */
@RunWith(AndroidJUnit4::class)
class PlaybackAcceptanceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val host = NativeComposition(context)
    private var controller: MediaController? = null
    private val selection
        get() = File(host.home, "models/selection.json")

    private var savedSelection: ByteArray? = null

    private fun <T> main(action: () -> T): T {
        var result: Result<T>? = null
        instrumentation.runOnMainSync { result = runCatching(action) }
        return result!!.getOrThrow()
    }

    private fun await(message: String, timeoutMs: Long = 10_000, predicate: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (predicate()) return
            Thread.sleep(40)
        }
        assertTrue(message, predicate())
    }

    @Before
    fun selectRealEnglishVoiceAndClearPreviousQueue() {
        savedSelection = selection.takeIf { it.exists() }?.readBytes()
        instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        )
        val packs = ModelPacks(context)
        assertTrue(
            "Install the verified English neural pack before this acceptance gate",
            packs.installed("voice"),
        )
        packs.select("voice", true)
        packs.select("cast", false)
        val future = main {
            MediaController.Builder(
                    context,
                    SessionToken(context, ComponentName(context, PlaybackService::class.java)),
                )
                .buildAsync()
        }
        controller = future.get(10, TimeUnit.SECONDS)
        main {
            controller!!.pause()
            controller!!.clearMediaItems()
        }
    }

    @After
    fun releasePlayerAndRestoreModelSelection() {
        main {
            controller?.pause()
            controller?.clearMediaItems()
            controller?.release()
        }
        context.stopService(Intent(context, PreparationService::class.java))
        savedSelection?.let { NativeComposition.atomic(selection, it) } ?: selection.delete()
    }

    private fun snapshot(book: JSONObject) =
        host.observe(book.getString("id")).getJSONObject("snapshot")

    private fun passages(snapshot: JSONObject) =
        ReaderLibrary.objects(snapshot.getJSONArray("utterances")).filter {
            it.optBoolean("included", true)
        }

    private fun passage(book: JSONObject, id: String) =
        passages(snapshot(book)).single { it.getString("logical_utterance_id") == id }

    private fun ranges(passage: JSONObject, take: JSONObject): List<Pair<Long, Long>> {
        val array =
            passage.getJSONObject("heard_ranges").optJSONArray(take.getString("sha256"))
                ?: return emptyList()
        return (0 until array.length()).map {
            array.getJSONArray(it).let { range -> range.getLong(0) to range.getLong(1) }
        }
    }

    private fun startPreparation(book: JSONObject) {
        File(host.home, "preparation.json").delete()
        ContextCompat.startForegroundService(
            context,
            Intent(context, PreparationService::class.java)
                .putExtra("book_id", book.getString("id")),
        )
    }

    private fun awaitPreparation(book: JSONObject) {
        var status = JSONObject()
        await("Real neural preparation must finish: $status", 180_000) {
            status =
                runCatching { JSONObject(File(host.home, "preparation.json").readText()) }
                    .getOrDefault(JSONObject())
            if (status.optString("book_id") != book.getString("id")) false
            else {
                assertNotEquals(status.toString(), "error", status.optString("state"))
                status.optString("state") == "ready"
            }
        }
    }

    private fun prepared(text: String): JSONObject {
        val book = host.importText("Playback acceptance ${UUID.randomUUID()}", text, "en")
        startPreparation(book)
        awaitPreparation(book)
        assertEquals(
            "supertonic3-v1",
            snapshot(book).getJSONObject("profile").getString("profile_id"),
        )
        for (passage in passages(snapshot(book))) {
            val adopted = passage.getJSONObject("adopted_take")
            val info = WavInfo.parse(host.objectFile(adopted.getJSONObject("audio")).readBytes())
            assertEquals(adopted.getLong("sample_frames"), info.frames)
            assertEquals(adopted.getInt("sample_rate"), info.sampleRate)
        }
        return book
    }

    private fun entries(book: JSONObject, requestedId: String? = null) =
        ReaderLibrary.objects(
            ReaderLibrary.playlist(book.getString("id"), snapshot(book), requestedId)
        )

    private fun durationMs(entry: JSONObject) =
        (entry.getLong("sample_frames") * 1000 + entry.getInt("sample_rate") - 1) /
            entry.getInt("sample_rate")

    /** Match MainActivity.play metadata, including the queue's explicit first-frame baseline. */
    private fun queue(
        book: JSONObject,
        entries: List<JSONObject>,
        startMs: Long = 0,
        play: Boolean = true,
    ) {
        val token = UUID.randomUUID().toString()
        val items =
            entries.mapIndexed { index, entry ->
                MediaItem.Builder()
                    .setMediaId(entry.getString("logical_id"))
                    .setUri(Uri.fromFile(host.objectFile(entry.getJSONObject("audio"))))
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle(book.getString("name"))
                            .setArtist("Whisperbook")
                            .setExtras(
                                Bundle().apply {
                                    putString("book_id", book.getString("id"))
                                    putString("queue_token", token)
                                    putLong(
                                        "requested_start_frame",
                                        if (index == 0) startMs * entry.getInt("sample_rate") / 1000
                                        else 0,
                                    )
                                    putInt("sample_rate", entry.getInt("sample_rate"))
                                    putLong("sample_frames", entry.getLong("sample_frames"))
                                    putString("take", entry.getJSONObject("take").toString())
                                }
                            )
                            .build()
                    )
                    .build()
            }
        main {
            controller!!.pause()
            controller!!.setMediaItems(items, 0, startMs)
            controller!!.prepare()
            if (play) controller!!.play()
        }
    }

    @Test
    fun unseekedWavCreditsTheExactFullTake() {
        val book = prepared("The morning light crossed the table beside the open garden window.")
        val entry = entries(book).single()
        queue(book, listOf(entry))
        await("Unseeked WAV must reach its real end", durationMs(entry) + 10_000) {
            main { controller!!.playbackState == Player.STATE_ENDED }
        }
        await("All exact frames must be persisted as heard") {
            val current = passage(book, entry.getString("logical_id"))
            current.optBoolean("heard_complete") &&
                ranges(current, entry.getJSONObject("take")) ==
                    listOf(0L to entry.getLong("sample_frames"))
        }
        println(
            "PLAYBACK_EXACT_FULL_COVERAGE frames=${entry.getLong("sample_frames")} ranges=[0,total] real_wav=true"
        )
    }

    @Test
    fun pausedSeekToEndDoesNotCreditTheUnheardPrefix() {
        val book = prepared("The quiet garden waited beyond the window in the morning light.")
        val entry = entries(book).single()
        queue(book, listOf(entry), play = false)
        await("Paused WAV must be ready") {
            main { controller!!.playbackState == Player.STATE_READY }
        }
        main { controller!!.seekTo(durationMs(entry)) }
        await("Paused seek position must reach the WAV end (within Media3 millisecond precision)") {
            snapshot(book).getJSONObject("playback").optLong("sample_frame") >=
                (durationMs(entry) - 2).coerceAtLeast(0) * entry.getInt("sample_rate") / 1000
        }
        Thread.sleep(1200) // Include a playback ticker after the paused discontinuity.
        assertFalse(main { controller!!.playWhenReady })
        val current = passage(book, entry.getString("logical_id"))
        assertFalse(
            "A paused seek cannot establish full listening",
            current.getBoolean("heard_complete"),
        )
        assertTrue(
            "No unheard prefix or tail may be credited",
            ranges(current, entry.getJSONObject("take")).isEmpty(),
        )
        println("PLAYBACK_PAUSED_SEEK_END heard_ranges=[] prefix_unheard=true")
    }

    @Test
    fun forwardSeekAndRecreatedQueueRetainTheUnheardGap() {
        val book =
            prepared(
                "The morning light crossed the wooden table beside the open window while the quiet garden waited beyond the old stone wall."
            )
        val entry = entries(book).single()
        val totalMs = durationMs(entry)
        assertTrue("Fixture needs time on both sides of an explicit seek", totalMs > 3000)
        queue(book, listOf(entry))
        await("WAV must render a real prefix") {
            main { controller!!.isPlaying && controller!!.currentPosition >= 500 }
        }
        val jumpMs = totalMs * 2 / 3
        var leftMs = 0L
        main {
            leftMs = controller!!.currentPosition
            assertTrue("Seek must skip a measurable interval", jumpMs - leftMs > 700)
            controller!!.seekTo(jumpMs)
        }
        await("Forward-seek tail must finish", totalMs + 10_000) {
            main { controller!!.playbackState == Player.STATE_ENDED }
        }
        val rate = entry.getInt("sample_rate")
        val gapProbe = (leftMs + (jumpMs - leftMs) / 2) * rate / 1000
        await("Real prefix and tail ranges must flush") {
            val heard =
                ranges(passage(book, entry.getString("logical_id")), entry.getJSONObject("take"))
            heard.size >= 2 &&
                heard.first().first == 0L &&
                heard.last().second == entry.getLong("sample_frames")
        }
        val before =
            ranges(passage(book, entry.getString("logical_id")), entry.getJSONObject("take"))
        assertFalse(
            "Forward seeking must leave the skipped midpoint unheard",
            before.any { gapProbe >= it.first && gapProbe < it.second },
        )
        assertFalse(passage(book, entry.getString("logical_id")).getBoolean("heard_complete"))
        // A fresh queue token is the same baseline mechanism used when the reader reconnects.
        queue(book, listOf(entry), startMs = jumpMs)
        await("Recreated queue must finish its requested tail", totalMs + 10_000) {
            main { controller!!.playbackState == Player.STATE_ENDED }
        }
        main { controller!!.pause() }
        Thread.sleep(1200)
        val current = passage(book, entry.getString("logical_id"))
        val after = ranges(current, entry.getJSONObject("take"))
        assertEquals("Resuming a heard tail must preserve the exact gap", before, after)
        assertFalse(current.getBoolean("heard_complete"))
        println(
            "PLAYBACK_FORWARD_SEEK gap_probe=$gapProbe ranges=$after queue_restart_prefix_unheard=true"
        )
    }

    @Test
    fun characterVoiceChangeNearBoundaryKeepsOldTakeThenResumesNewNextTake() {
        val book =
            prepared(
                "Alice said, \"The morning light crossed the wooden table beside the open window while the quiet garden waited beyond the old stone wall. I will wait here beside the garden gate until the afternoon.\"\n\nThe sea was calm."
            )
        val initial = snapshot(book)
        val all = passages(initial)
        val characters = initial.getJSONObject("characters")
        val alice =
            characters.keys().asSequence().single { id ->
                val aliases = characters.getJSONObject(id).optJSONArray("aliases") ?: JSONArray()
                (0 until aliases.length()).any { aliases.getString(it) == "Alice" }
            }
        val firstIndex = all.indexOfFirst { it.getString("logical_character_id") == alice }
        assertTrue("Explicit Alice reporting must produce a named passage", firstIndex >= 0)
        val first = all[firstIndex]
        val next = all[firstIndex + 1]
        assertEquals(
            "Two adjacent quoted sentences must share evidenced Alice",
            alice,
            next.getString("logical_character_id"),
        )
        val currentId = first.getString("logical_utterance_id")
        val nextId = next.getString("logical_utterance_id")
        val originalCurrent = first.getJSONObject("adopted_take").getJSONObject("take")
        val originalNext = next.getJSONObject("adopted_take").getJSONObject("take")
        val unaffected =
            all.filter { it.getString("logical_character_id") != alice }
                .associate {
                    it.getString("logical_utterance_id") to
                        it.getJSONObject("adopted_take").getJSONObject("take").getString("sha256")
                }
        assertTrue("Fixture must retain unrelated Narrator recordings", unaffected.isNotEmpty())
        val playlist = entries(book, currentId)
        val entry = playlist.first()
        val duration = durationMs(entry)
        assertTrue("First Alice WAV needs a measurable near-end window", duration > 4500)
        queue(book, playlist)
        await("Alice must actually be playing near the boundary", duration + 10_000) {
            main {
                controller!!.isPlaying &&
                    controller!!.currentMediaItem?.mediaId == currentId &&
                    controller!!.currentPosition >= duration - 3000
            }
        }
        await("Conductor must pin the actually sounding take") {
            val playback = snapshot(book).getJSONObject("playback")
            playback.optJSONObject("active_take")?.optJSONObject("take")?.optString("sha256") ==
                originalCurrent.getString("sha256")
        }
        val voices = ReaderLibrary.objects(host.current()!!.getJSONArray("voices"))
        val replacement =
            voices.first { it.getString("name") != first.getString("voice_id") }.getString("name")
        val changedAt = SystemClock.elapsedRealtime()
        var changedPosition = 0L
        main { changedPosition = controller!!.currentPosition }
        host.command(
            book.getString("id"),
            "set_voice",
            JSONObject().put("logical_character_id", alice).put("voice_id", replacement),
        )
        val changed = snapshot(book)
        assertNull(
            "Current adoption is invalidated while its sounding take remains pinned",
            passages(changed)
                .single { it.getString("logical_utterance_id") == currentId }
                .optJSONObject("adopted_take"),
        )
        assertEquals(
            originalCurrent.getString("sha256"),
            changed
                .getJSONObject("playback")
                .getJSONObject("active_take")
                .getJSONObject("take")
                .getString("sha256"),
        )
        val preBoundaryWork =
            ReaderLibrary.objects(host.work(book.getString("id")).getJSONArray("work"))
        assertEquals(
            "Next unheard Alice must be prepared first",
            nextId,
            preBoundaryWork.first().getString("logical_utterance_id"),
        )
        assertFalse(
            "Sounding current regeneration must be deferred",
            preBoundaryWork.any { it.getString("logical_utterance_id") == currentId },
        )
        var lastPosition = changedPosition
        // Hold preparation longer than the remaining real audio: no worker starts until ENDED.
        await(
            "Old current WAV must continue unchanged through its own boundary",
            duration + 10_000,
        ) {
            main {
                assertNull("Voice change must not cause a player error", controller!!.playerError)
                assertEquals(currentId, controller!!.currentMediaItem?.mediaId)
                assertEquals(
                    originalCurrent.getString("sha256"),
                    JSONObject(
                            controller!!
                                .currentMediaItem!!
                                .mediaMetadata
                                .extras!!
                                .getString("take")!!
                        )
                        .getString("sha256"),
                )
                assertTrue(
                    "The original media clock must not restart",
                    controller!!.currentPosition >= lastPosition,
                )
                lastPosition = controller!!.currentPosition
                controller!!.playbackState == Player.STATE_ENDED
            }
        }
        assertTrue(
            "Preparation was withheld beyond the sounding remainder",
            SystemClock.elapsedRealtime() - changedAt >= duration - changedPosition - 150,
        )
        await("Old exact take must be completely heard at its real boundary") {
            val finished = passage(book, currentId)
            finished.getBoolean("heard_complete") &&
                ranges(finished, originalCurrent) == listOf(0L to entry.getLong("sample_frames"))
        }
        val postBoundaryWork =
            ReaderLibrary.objects(host.work(book.getString("id")).getJSONArray("work"))
        val nextWork = postBoundaryWork.single { it.getString("logical_utterance_id") == nextId }
        val oldWork = postBoundaryWork.single { it.getString("logical_utterance_id") == currentId }
        assertTrue(
            "Newly heard current regeneration must have lower priority",
            nextWork.getLong("priority") < oldWork.getLong("priority"),
        )
        assertTrue(main { controller!!.playWhenReady })
        assertEquals(
            "Queue must stop at the missing next take",
            1,
            main { controller!!.mediaItemCount },
        )
        startPreparation(book)
        var heardNewNext = false
        var sawNewNextPlaying = false
        await("Newly prepared next Alice take must append and resume", 180_000) {
            main {
                if (controller!!.currentMediaItem?.mediaId == nextId && controller!!.isPlaying) {
                    val take =
                        JSONObject(
                            controller!!
                                .currentMediaItem!!
                                .mediaMetadata
                                .extras!!
                                .getString("take")!!
                        )
                    assertNotEquals(
                        "Next passage must never use its invalidated voice",
                        originalNext.getString("sha256"),
                        take.getString("sha256"),
                    )
                    sawNewNextPlaying = true
                }
            }
            val adopted = passage(book, nextId).optJSONObject("adopted_take")
            if (adopted != null) {
                val heard = ranges(passage(book, nextId), adopted.getJSONObject("take"))
                heardNewNext = heard.any { it.second > it.first }
            }
            sawNewNextPlaying && heardNewNext
        }
        main { controller!!.pause() }
        await("Pause must survive preparation completing", 180_000) {
            assertFalse(
                "Preparation must not override an explicit pause",
                main { controller!!.playWhenReady },
            )
            val status =
                runCatching { JSONObject(File(host.home, "preparation.json").readText()) }
                    .getOrDefault(JSONObject())
            assertNotEquals(status.toString(), "error", status.optString("state"))
            status.optString("state") == "ready"
        }
        val after = snapshot(book)
        for (u in passages(after)) unaffected[u.getString("logical_utterance_id")]?.let {
            assertEquals(
                "Unrelated Narrator audio must retain its exact take",
                it,
                u.getJSONObject("adopted_take").getJSONObject("take").getString("sha256"),
            )
        }
        assertEquals(
            "Old listening evidence must stay attached to the old timeline",
            listOf(0L to entry.getLong("sample_frames")),
            ranges(passage(book, currentId), originalCurrent),
        )
        assertTrue(
            "The next new take must have rendered actual audio",
            sawNewNextPlaying && heardNewNext,
        )
        println(
            "PLAYBACK_VOICE_BOUNDARY old_take_preserved=true exact_old_heard=true next_new_take_resumed=true paused_after_resume=true unrelated_takes_preserved=${unaffected.size}"
        )
    }
}
