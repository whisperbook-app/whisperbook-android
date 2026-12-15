package com.whisperbook.modular

import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.media3.common.*
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.*
import org.json.JSONObject

/**
 * Playback consumes only verified adopted audio (`audio/ogg` Opus or `audio/wav` PCM16)
 * independently of the preparation process (ADR 0025 & ADR 0027).
 *
 * Wave 5 upgrades:
 * - `MediaLibraryService` exposing library/chapters to Android Auto, Wear OS, and Bluetooth
 * - Event-driven `syncQueue()` (zero 1 Hz Conductor SQLite polling while paused)
 * - 10-item rolling back-history (Skip Back works reliably across utterances)
 * - `ExoPlayer.skipSilenceEnabled` custom command toggle
 * - Smooth 50 ms sleep-timer volume fade ramp
 * - `setSessionActivity` pointing to `MainActivity`
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PlaybackService : MediaLibraryService() {
    private var session: MediaLibrarySession? = null
    private lateinit var composition: NativeComposition
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val handler = Handler(Looper.getMainLooper())
    private val media = mutableMapOf<String, MediaItem>()
    private val startedQueues = mutableSetOf<String>()
    private var desiredPlaying = false
    private var reportedPlaying: Boolean? = null
    private var positionedId: String? = null
    private var queueRefresh: Job? = null
    private var lastQueueSyncMs: Long = 0L

    private val checkpoints = PlaybackCheckpointTracker { id, start, end ->
        val item = media[id]
        val take = item?.mediaMetadata?.extras?.getString("take")
        if (take != null)
            enqueue(item.mediaMetadata.extras?.getString("book_id")) { host, book ->
                host.command(
                    book,
                    "record_playback",
                    JSONObject()
                        .put("logical_utterance_id", id)
                        .put("take", JSONObject(take))
                        .put("start_frame", start)
                        .put("end_frame", end),
                )
            }
    }

    override fun onCreate() {
        super.onCreate()
        composition = NativeComposition(this)
        val player =
            ExoPlayer.Builder(this)
                .setMediaSourceFactory(
                    PassagePauseSources(
                        androidx.media3.exoplayer.source.DefaultMediaSourceFactory(this),
                        java.io.File(cacheDir, "passage-pauses"),
                    )
                )
                .build()
        player.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
                .build(),
            true,
        )
        player.setHandleAudioBecomingNoisy(true)
        player.skipSilenceEnabled = readSkipSilencePref()

        val launchIntent =
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

        val callback =
            object : MediaLibrarySession.Callback {
                override fun onConnect(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                ): MediaSession.ConnectionResult {
                    val base = super.onConnect(session, controller)
                    val commands =
                        base.availableSessionCommands
                            .buildUpon()
                            .add(SessionCommand(CMD_SET_SKIP_SILENCE, Bundle.EMPTY))
                            .add(SessionCommand(CMD_SYNC_QUEUE, Bundle.EMPTY))
                            .build()
                    return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                        .setAvailableSessionCommands(commands)
                        .setAvailablePlayerCommands(base.availablePlayerCommands)
                        .build()
                }

                override fun onCustomCommand(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    customCommand: SessionCommand,
                    args: Bundle,
                ): ListenableFuture<SessionResult> {
                    when (customCommand.customAction) {
                        CMD_SET_SKIP_SILENCE -> {
                            val enabled = args.getBoolean(ARG_ENABLED, false)
                            (session.player as? ExoPlayer)?.skipSilenceEnabled = enabled
                            saveSkipSilencePref(enabled)
                            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                        }
                        CMD_SYNC_QUEUE -> {
                            syncQueue(force = true)
                            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                        }
                    }
                    return super.onCustomCommand(session, controller, customCommand, args)
                }

                override fun onGetLibraryRoot(
                    session: MediaLibrarySession,
                    browser: MediaSession.ControllerInfo,
                    params: LibraryParams?,
                ): ListenableFuture<LibraryResult<MediaItem>> {
                    val root =
                        MediaItem.Builder()
                            .setMediaId(ROOT_ID)
                            .setMediaMetadata(
                                MediaMetadata.Builder()
                                    .setTitle("Whisperbook Library")
                                    .setIsBrowsable(true)
                                    .setIsPlayable(false)
                                    .build()
                            )
                            .build()
                    return Futures.immediateFuture(LibraryResult.ofItem(root, params))
                }

                override fun onGetChildren(
                    session: MediaLibrarySession,
                    browser: MediaSession.ControllerInfo,
                    parentId: String,
                    page: Int,
                    pageSize: Int,
                    params: LibraryParams?,
                ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
                    if (parentId != ROOT_ID) {
                        return Futures.immediateFuture(
                            LibraryResult.ofItemList(ImmutableList.of(), params)
                        )
                    }
                    val items =
                        runCatching {
                                composition.bookSummaries().map { summary ->
                                    val id = summary.getString("id")
                                    val title =
                                        summary.optString("title").ifBlank {
                                            summary.optString("name", "Story")
                                        }
                                    MediaItem.Builder()
                                        .setMediaId("book:$id")
                                        .setMediaMetadata(
                                            MediaMetadata.Builder()
                                                .setTitle(title)
                                                .setArtist("Whisperbook")
                                                .setIsBrowsable(false)
                                                .setIsPlayable(true)
                                                .build()
                                        )
                                        .build()
                                }
                            }
                            .getOrDefault(emptyList())
                    return Futures.immediateFuture(
                        LibraryResult.ofItemList(ImmutableList.copyOf(items), params)
                    )
                }

                override fun onPlayerCommandRequest(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    playerCommand: Int,
                ): Int {
                    if (
                        PlaybackIntentPolicy.supersedesChapterRequest(
                            playerCommand,
                            controller.packageName == this@PlaybackService.packageName,
                        )
                    ) {
                        val bookId =
                            session.player.currentMediaItem
                                ?.mediaMetadata
                                ?.extras
                                ?.getString("book_id")
                                ?: composition.currentBookId()
                        if (
                            bookId != null &&
                                runCatching { composition.cancelChapterRequest(bookId) }.isFailure
                        )
                            return SessionResult.RESULT_ERROR_UNKNOWN
                    }
                    return SessionResult.RESULT_SUCCESS
                }
            }

        session =
            MediaLibrarySession.Builder(this, player, callback)
                .setSessionActivity(launchIntent)
                .build()

        player.addListener(
            object : Player.Listener {
                override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
                    item?.let {
                        media[it.mediaId] = it
                        position(it, player.currentPosition)
                        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) {
                            val extras = it.mediaMetadata.extras
                            val token = extras?.getString("queue_token")
                            if (token != null && startedQueues.add(token)) {
                                val start =
                                    extras.getLong(
                                        "requested_start_frame",
                                        frames(it, player.currentPosition),
                                    )
                                checkpoints.start(it.mediaId, start, player.playWhenReady)
                            } else if (token == null)
                                checkpoints.start(
                                    it.mediaId,
                                    frames(it, player.currentPosition),
                                    player.playWhenReady,
                                )
                        }
                    }
                    checkpoint()
                    syncQueue(force = true)
                }

                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    desiredPlaying = playWhenReady
                    checkpoint()
                    if (playWhenReady) {
                        scheduleTickers()
                        syncQueue(force = true)
                    }
                }

                override fun onPositionDiscontinuity(
                    oldPosition: Player.PositionInfo,
                    newPosition: Player.PositionInfo,
                    reason: Int,
                ) {
                    val old = oldPosition.mediaItem
                    val next = newPosition.mediaItem
                    if (old != null && next != null) {
                        media[old.mediaId] = old
                        media[next.mediaId] = next
                        val oldFrame =
                            if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION)
                                totalFrames(old)
                            else frames(old, oldPosition.positionMs)
                        when (reason) {
                            Player.DISCONTINUITY_REASON_AUTO_TRANSITION ->
                                checkpoints.automaticTransition(
                                    old.mediaId,
                                    oldFrame,
                                    next.mediaId,
                                    frames(next, newPosition.positionMs),
                                    player.playWhenReady,
                                )
                            Player.DISCONTINUITY_REASON_SEEK,
                            Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT,
                            Player.DISCONTINUITY_REASON_SKIP,
                            Player.DISCONTINUITY_REASON_REMOVE ->
                                checkpoints.discontinuity(
                                    old.mediaId,
                                    oldFrame,
                                    next.mediaId,
                                    frames(next, newPosition.positionMs),
                                    player.playWhenReady,
                                )
                            else -> Unit
                        }
                    }
                    next?.let { position(it, newPosition.positionMs) }
                    checkpoint()
                    syncQueue(force = false)
                }

                override fun onIsPlayingChanged(playing: Boolean) {
                    checkpoint()
                    if (playing) scheduleTickers()
                }

                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_ENDED) {
                        player.currentMediaItem?.let { item ->
                            media[item.mediaId] = item
                            checkpoints.finish(item.mediaId, totalFrames(item))
                        }
                        if (desiredPlaying) syncQueue(force = true)
                    }
                    checkpoint()
                }

                override fun onPlayerError(error: PlaybackException) {
                    checkpoint()
                }
            }
        )
        scheduleTickers()
    }

    private fun scheduleTickers() {
        handler.removeCallbacks(checkpointTicker)
        handler.removeCallbacks(sleepFadeTicker)
        handler.post(checkpointTicker)
        handler.post(sleepFadeTicker)
    }

    private val checkpointTicker =
        object : Runnable {
            override fun run() {
                val player = session?.player ?: return
                val active = player.isPlaying || desiredPlaying
                if (active) {
                    checkpoint()
                    // Event-driven queue sync: only check periodically when near the end of the buffer
                    // or while waiting on preparation, never polling SQLite at 1 Hz when paused!
                    val remainingAhead = player.mediaItemCount - 1 - player.currentMediaItemIndex
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (remainingAhead < 8 || now - lastQueueSyncMs >= 5_000L) {
                        syncQueue(force = false)
                    }
                    handler.postDelayed(this, 1000L)
                } else {
                    // Low-power idle cadence when paused (zero Conductor SQLite queries).
                    handler.postDelayed(this, 5_000L)
                }
            }
        }

    /** Smooth 50 ms sleep-timer fade ramp during the final fade window (ADR 0027). */
    private val sleepFadeTicker =
        object : Runnable {
            override fun run() {
                val player = session?.player ?: return
                if (SleepTimer.due()) {
                    SleepTimer.stop()
                    if (player.playWhenReady) player.pause()
                    player.volume = 1f
                    handler.postDelayed(this, 1000L)
                    return
                }
                val target = if (player.isPlaying) SleepTimer.volume() else 1f
                if (player.volume != target) player.volume = target
                val fading = player.isPlaying && target < 0.999f
                handler.postDelayed(this, if (fading) 50L else 500L)
            }
        }

    private fun frames(item: MediaItem, milliseconds: Long): Long {
        val rate = item.mediaMetadata.extras?.getInt("sample_rate", 48_000) ?: 48_000
        return (milliseconds.coerceAtLeast(0) * rate / 1000).coerceAtMost(totalFrames(item))
    }

    private fun totalFrames(item: MediaItem) =
        item.mediaMetadata.extras?.getLong("sample_frames", Long.MAX_VALUE) ?: Long.MAX_VALUE

    private fun enqueue(
        bookId: String? =
            session?.player?.currentMediaItem?.mediaMetadata?.extras?.getString("book_id"),
        action: (NativeComposition, String) -> Unit,
    ) {
        val captured = bookId ?: composition.currentBookId() ?: return
        scope.launch { runCatching { action(composition, captured) } }
    }

    private fun checkpoint() {
        val player = session?.player ?: return
        val item = player.currentMediaItem ?: return
        media[item.mediaId] = item
        val frame = frames(item, player.currentPosition)
        val playing = player.playWhenReady
        checkpoints.progress(item.mediaId, frame, playing)
        if (reportedPlaying != desiredPlaying) {
            reportedPlaying = desiredPlaying
            val intent = desiredPlaying
            enqueue { host, book ->
                host.command(
                    book,
                    "set_playback",
                    JSONObject().put("intent", if (intent) "playing" else "paused"),
                )
            }
        }
    }

    private fun position(item: MediaItem, milliseconds: Long) {
        positionedId = item.mediaId
        val frame = frames(item, milliseconds)
        val intent = desiredPlaying
        enqueue(item.mediaMetadata.extras?.getString("book_id")) { host, book ->
            host.command(
                book,
                "set_listening_position",
                JSONObject().put("logical_utterance_id", item.mediaId).put("sample_frame", frame),
            )
            host.command(
                book,
                "set_playback",
                JSONObject().put("intent", if (intent) "playing" else "paused"),
            )
        }
    }

    private fun syncQueue(force: Boolean) {
        if (queueRefresh?.isActive == true) return
        val player = session?.player ?: return
        val current = player.currentMediaItem ?: return
        val now = android.os.SystemClock.elapsedRealtime()
        if (!force && now - lastQueueSyncMs < 1_000L) return
        lastQueueSyncMs = now
        val currentIndex = player.currentMediaItemIndex
        val currentId = current.mediaId
        queueRefresh = scope.launch {
            var capturedBook: String? = null
            runCatching {
                val bookId =
                    current.mediaMetadata.extras?.getString("book_id")
                        ?: composition.currentBookId()
                        ?: return@runCatching
                capturedBook = bookId
                var snapshot =
                    composition.observeForPlayback(bookId, currentId).getJSONObject("snapshot")
                val windowed = WindowReader.isWindowView(snapshot)
                val entries =
                    if (windowed) {
                        val head = snapshot.getJSONObject("window_head")
                        val original =
                            ReaderLibrary.objects(snapshot.getJSONArray("window_rows")).first {
                                it.getJSONObject("utterance").getString("logical_utterance_id") ==
                                    currentId
                            }
                        var proof = original
                        val queue = org.json.JSONArray()
                        while (queue.length() < 63) {
                            val page =
                                WindowReader.followingPage(
                                    bookId,
                                    snapshot,
                                    proof,
                                    63 - queue.length(),
                                )
                            ReaderLibrary.objects(page.entries).forEach { queue.put(it) }
                            val cursor = snapshot.optJSONObject("window_next_cursor")
                            if (!page.reachedEnd || cursor == null) break
                            proof = page.continuity ?: original
                            snapshot =
                                WindowReader(composition)
                                    .read(
                                        head,
                                        cursor = cursor,
                                        continuityRows =
                                            listOf(original, proof).distinctBy {
                                                it.getJSONObject("utterance")
                                                    .getString("logical_utterance_id")
                                            },
                                    )
                            if (snapshot.getLong("revision") != head.getLong("revision"))
                                throw WindowReader.RevisionChanged()
                        }
                        ReaderLibrary.objects(queue)
                    } else {
                        val ordered = ReaderLibrary.objects(snapshot.getJSONArray("utterances"))
                        val index =
                            ordered.indexOfFirst {
                                it.getString("logical_utterance_id") == currentId
                            }
                        if (index < 0) return@runCatching
                        val nextId = ordered.getOrNull(index + 1)?.getString("logical_utterance_id")
                        ReaderLibrary.objects(
                            if (nextId == null) org.json.JSONArray()
                            else ReaderLibrary.playlist(bookId, snapshot, nextId, currentId)
                        )
                    }
                val next = mutableListOf<MediaItem>()
                for (entry in entries) {
                    val audioRef = entry.getJSONObject("audio")
                    val item =
                        MediaItem.Builder()
                            .setMediaId(entry.getString("logical_id"))
                            .setUri(android.net.Uri.fromFile(composition.objectFile(audioRef)))
                            .setMimeType(PassagePauseSources.mimeTypeFor(audioRef))
                            .setMediaMetadata(
                                MediaMetadata.Builder()
                                    .setTitle(current.mediaMetadata.title)
                                    .setSubtitle(
                                        entry.optString("chapter_title").takeIf { it.isNotEmpty() }
                                            ?: current.mediaMetadata.subtitle
                                    )
                                    .setArtist(current.mediaMetadata.artist ?: "Whisperbook")
                                    .setExtras(
                                        android.os.Bundle().apply {
                                            putString("book_id", bookId)
                                            putInt("sample_rate", entry.getInt("sample_rate"))
                                            putLong("sample_frames", entry.getLong("sample_frames"))
                                            putString(
                                                "take",
                                                entry.getJSONObject("take").toString(),
                                            )
                                            PassagePauseSources.putPause(
                                                this,
                                                entry,
                                                composition::objectFile,
                                            )
                                        }
                                    )
                                    .build()
                            )
                            .build()
                    next.add(item)
                }
                handler.post {
                    if (
                        player.currentMediaItem?.mediaId != currentId ||
                            player.currentMediaItemIndex != currentIndex ||
                            player.currentMediaItem?.mediaMetadata?.extras?.getString("book_id") !=
                                bookId ||
                            player.currentMediaItem?.mediaMetadata?.extras?.getString("take") !=
                                current.mediaMetadata.extras?.getString("take")
                    )
                        return@post
                    val existing =
                        (currentIndex + 1 until player.mediaItemCount).map {
                            player.getMediaItemAt(it).mediaId to
                                player.getMediaItemAt(it).mediaMetadata.extras?.getString("take")
                        }
                    val proposed =
                        next.map { it.mediaId to it.mediaMetadata.extras?.getString("take") }
                    if (existing != proposed) {
                        player.removeMediaItems(currentIndex + 1, player.mediaItemCount)
                        player.addMediaItems(next)
                    }
                    if (windowed) {
                        checkpoint()
                        // Preserve rolling 10-item back-history so Skip Back works cleanly!
                        val trimCount = (currentIndex - MAX_BACK_HISTORY).coerceAtLeast(0)
                        if (trimCount > 0) player.removeMediaItems(0, trimCount)
                        val retained =
                            (0 until player.mediaItemCount)
                                .map { player.getMediaItemAt(it).mediaId }
                                .toSet()
                        media.keys.retainAll(retained)
                        checkpoints.retain(retained)
                        startedQueues.retainAll(
                            (0 until player.mediaItemCount)
                                .mapNotNull {
                                    player
                                        .getMediaItemAt(it)
                                        .mediaMetadata
                                        .extras
                                        ?.getString("queue_token")
                                }
                                .toSet()
                        )
                    }
                    if (
                        player.playbackState == Player.STATE_ENDED &&
                            desiredPlaying &&
                            next.isNotEmpty()
                    ) {
                        player.seekTo(player.currentMediaItemIndex + 1, 0)
                        player.prepare()
                        player.play()
                    }
                }
            }.onFailure { failure ->
                if (failure is WindowReader.AnchorMissing)
                    handler.post {
                        if (
                            player.currentMediaItem?.mediaId == currentId &&
                                player.currentMediaItemIndex == currentIndex &&
                                player.currentMediaItem?.mediaMetadata?.extras?.getString(
                                    "book_id"
                                ) == capturedBook &&
                                player.currentMediaItem?.mediaMetadata?.extras?.getString(
                                    "take"
                                ) == current.mediaMetadata.extras?.getString("take")
                        )
                            player.removeMediaItems(currentIndex + 1, player.mediaItemCount)
                    }
            }
        }
    }

    private fun readSkipSilencePref(): Boolean =
        getSharedPreferences(PREFS_PLAYBACK, MODE_PRIVATE).getBoolean(KEY_SKIP_SILENCE, false)

    private fun saveSkipSilencePref(enabled: Boolean) {
        getSharedPreferences(PREFS_PLAYBACK, MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_SKIP_SILENCE, enabled)
            .apply()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? =
        session

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!desiredPlaying) stopSelf()
    }

    override fun onDestroy() {
        handler.removeCallbacks(checkpointTicker)
        handler.removeCallbacks(sleepFadeTicker)
        checkpoint()
        session?.let {
            it.player.release()
            it.release()
        }
        session = null
        scope.launch { scope.cancel() }
        super.onDestroy()
    }

    companion object {
        const val ROOT_ID = "whisperbook:root"
        const val CMD_SET_SKIP_SILENCE = "com.whisperbook.modular.SET_SKIP_SILENCE"
        const val CMD_SYNC_QUEUE = "com.whisperbook.modular.SYNC_QUEUE"
        const val ARG_ENABLED = "enabled"
        const val MAX_BACK_HISTORY = 10
        private const val PREFS_PLAYBACK = "whisperbook_playback"
        private const val KEY_SKIP_SILENCE = "skip_silence"
    }
}
