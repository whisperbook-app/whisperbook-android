package com.whisperbook.modular

/** Checkpoints only traversed playback intervals; a seek starts a new baseline. */
internal class PlaybackCheckpointTracker(private val heard: (String, Long, Long) -> Unit) {
    private var id: String? = null
    private var frame = 0L
    private var playing = false

    fun progress(mediaId: String, atFrame: Long, isPlaying: Boolean) {
        if (id == mediaId && playing && atFrame > frame) heard(mediaId, frame, atFrame)
        id = mediaId
        frame = atFrame
        playing = isPlaying
    }

    fun finish(mediaId: String, atFrame: Long) {
        if (id == mediaId && atFrame > frame) heard(mediaId, frame, atFrame)
        id = mediaId
        frame = atFrame
        playing = false
    }

    fun discontinuity(
        oldId: String,
        oldFrame: Long,
        newId: String,
        newFrame: Long,
        isPlaying: Boolean,
    ) {
        if (id == oldId && playing && oldFrame > frame) heard(oldId, frame, oldFrame)
        id = newId
        frame = newFrame
        playing = isPlaying
    }
}
