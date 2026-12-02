package com.whisperbook.modular

import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.media3.common.*
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionResult
import kotlinx.coroutines.*
import org.json.JSONObject

/** Playback consumes only verified adopted audio independently of the preparation process. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private lateinit var composition: NativeComposition
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val handler = Handler(Looper.getMainLooper())
    private val media = mutableMapOf<String, MediaItem>()
    private val startedQueues = mutableSetOf<String>()
    private var desiredPlaying = false
    private var reportedPlaying: Boolean? = null
    private var positionedId: String? = null
    private var queueRefresh: Job? = null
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
        session =
            MediaSession.Builder(this, player)
                .setCallback(
                    object : MediaSession.Callback {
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
                                        runCatching { composition.cancelChapterRequest(bookId) }
                                            .isFailure
                                )
                                    return SessionResult.RESULT_ERROR_UNKNOWN
                            }
                            return SessionResult.RESULT_SUCCESS
                        }
                    }
                )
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
                }

                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    desiredPlaying = playWhenReady
                    if (BuildConfig.DEBUG)
                        android.util.Log.d(
                            "WhisperbookPlayback",
                            "intent=$playWhenReady reason=$reason suppression=${player.playbackSuppressionReason} state=${player.playbackState}",
                        )
                    checkpoint()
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
                            // INTERNAL is a media-clock/timeline rebase, not listener seek intent.
                            // The subsequent checkpoint retains the traversed baseline.
                            else -> Unit
                        }
                    }
                    next?.let { position(it, newPosition.positionMs) }
                    checkpoint()
                }

                override fun onIsPlayingChanged(playing: Boolean) {
                    checkpoint()
                }

                override fun onPlaybackStateChanged(state: Int) {
                    if (state == Player.STATE_ENDED)
                        player.currentMediaItem?.let { item ->
                            media[item.mediaId] = item
                            checkpoints.finish(item.mediaId, totalFrames(item))
                        }
                    checkpoint()
                }

                override fun onPlayerError(error: PlaybackException) {
                    checkpoint()
                }
            }
        )
        handler.post(ticker)
    }

    private val ticker =
        object : Runnable {
            override fun run() {
                checkpoint()
                syncQueue()
                applySleep()
                handler.postDelayed(this, 1000)
            }
        }

    /**
     * The sleep timer the reading page set: the voice fades over its last seconds, then the player
     * pauses where it is and the volume is whole again for the next listening.
     */
    private fun applySleep() {
        val player = session?.player ?: return
        if (SleepTimer.due()) {
            SleepTimer.stop()
            if (player.playWhenReady) player.pause()
            player.volume = 1f
            return
        }
        // Only a playing voice fades; a paused one keeps its volume for when it plays again.
        val target = if (player.isPlaying) SleepTimer.volume() else 1f
        if (player.volume != target) player.volume = target
    }

    private fun frames(item: MediaItem, milliseconds: Long): Long {
        val rate = item.mediaMetadata.extras?.getInt("sample_rate", 22050) ?: 22050
        return (milliseconds.coerceAtLeast(0) * rate / 1000).coerceAtMost(totalFrames(item))
    }

    private fun totalFrames(item: MediaItem) =
        item.mediaMetadata.extras?.getLong("sample_frames", Long.MAX_VALUE) ?: Long.MAX_VALUE

    private fun enqueue(
        bookId: String? =
            session?.player?.currentMediaItem?.mediaMetadata?.extras?.getString("book_id"),
        action: (NativeComposition, String) -> Unit,
    ) {
        // Capture authority before dispatch: the library pointer may change while IO is queued.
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

    private fun syncQueue() {
        if (queueRefresh?.isActive == true) return
        val player = session?.player ?: return
        val current = player.currentMediaItem ?: return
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
                var snapshot = composition.observeForPlayback(bookId, currentId).getJSONObject("snapshot")
                val windowed = WindowReader.isWindowView(snapshot)
                val entries = if (windowed) {
                    val head = snapshot.getJSONObject("window_head")
                    val original = ReaderLibrary.objects(snapshot.getJSONArray("window_rows")).first {
                        it.getJSONObject("utterance").getString("logical_utterance_id") == currentId }
                    var proof = original
                    val queue = org.json.JSONArray()
                    while (queue.length() < 63) {
                        val page = WindowReader.followingPage(bookId, snapshot, proof, 63 - queue.length())
                        ReaderLibrary.objects(page.entries).forEach { queue.put(it) }
                        val cursor = snapshot.optJSONObject("window_next_cursor")
                        if (!page.reachedEnd || cursor == null) break
                        proof = page.continuity ?: original
                        snapshot = WindowReader(composition).read(head, cursor = cursor,
                            continuityRows = listOf(original, proof).distinctBy { it.getJSONObject("utterance").getString("logical_utterance_id") })
                        if (snapshot.getLong("revision") != head.getLong("revision")) throw WindowReader.RevisionChanged()
                    }
                    ReaderLibrary.objects(queue)
                } else {
                    val ordered = ReaderLibrary.objects(snapshot.getJSONArray("utterances"))
                    val index = ordered.indexOfFirst { it.getString("logical_utterance_id") == currentId }
                    if (index < 0) return@runCatching
                    val nextId = ordered.getOrNull(index + 1)?.getString("logical_utterance_id")
                    ReaderLibrary.objects(if (nextId == null) org.json.JSONArray() else ReaderLibrary.playlist(bookId, snapshot, nextId, currentId))
                }
                val next = mutableListOf<MediaItem>()
                for (entry in entries) {
                    val item =
                        MediaItem.Builder()
                            .setMediaId(entry.getString("logical_id"))
                            .setUri(
                                android.net.Uri.fromFile(
                                    composition.objectFile(entry.getJSONObject("audio"))
                                )
                            )
                            .setMediaMetadata(
                                MediaMetadata.Builder()
                                    .setTitle(current.mediaMetadata.title)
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
                                            PassagePauseSources.putPause(this, entry, composition::objectFile)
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
                            player.currentMediaItem?.mediaMetadata?.extras?.getString("book_id") != bookId ||
                            player.currentMediaItem?.mediaMetadata?.extras?.getString("take") != current.mediaMetadata.extras?.getString("take")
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
                        if (currentIndex > 0) player.removeMediaItems(0, currentIndex)
                        val retained = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }.toSet()
                        media.keys.retainAll(retained)
                        checkpoints.retain(retained)
                        startedQueues.retainAll((0 until player.mediaItemCount).mapNotNull {
                            player.getMediaItemAt(it).mediaMetadata.extras?.getString("queue_token")
                        }.toSet())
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
                if (failure is WindowReader.AnchorMissing) handler.post {
                    if (player.currentMediaItem?.mediaId == currentId && player.currentMediaItemIndex == currentIndex &&
                        player.currentMediaItem?.mediaMetadata?.extras?.getString("book_id") == capturedBook &&
                        player.currentMediaItem?.mediaMetadata?.extras?.getString("take") == current.mediaMetadata.extras?.getString("take"))
                        player.removeMediaItems(currentIndex + 1, player.mediaItemCount)
                }
                // Revision resets discard the whole proposed queue; the next coalesced tick
                // starts again from the exact native anchor rather than mixing page revisions.
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!desiredPlaying) stopSelf()
    }

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        checkpoint()
        session?.let {
            it.player.release()
            it.release()
        }
        session = null
        scope.launch { scope.cancel() }
        super.onDestroy()
    }
}
