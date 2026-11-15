package com.whisperbook.modular

/** Credits rendered media-clock progress; explicit seeks establish a fresh baseline. */
internal class PlaybackCheckpointTracker(private val heard: (String, Long, Long) -> Unit) {
    private data class Position(var frame: Long, var playing: Boolean)

    private val positions = mutableMapOf<String, Position>()

    /** Call only after transition/tail checkpoints have been captured for removed queue items. */
    fun retain(mediaIds: Set<String>) {
        positions.keys.retainAll(mediaIds)
    }

    fun start(mediaId: String, atFrame: Long, isPlaying: Boolean) {
        positions[mediaId] = Position(atFrame, isPlaying)
    }

    fun progress(mediaId: String, atFrame: Long, isPlaying: Boolean) {
        val previous = positions[mediaId]
        if (previous != null && (previous.playing || isPlaying) && atFrame > previous.frame)
            heard(mediaId, previous.frame, atFrame)
        positions[mediaId] = Position(atFrame, isPlaying)
    }

    fun finish(mediaId: String, atFrame: Long) {
        val previous = positions[mediaId]
        if (previous != null && previous.playing && atFrame > previous.frame)
            heard(mediaId, previous.frame, atFrame)
        positions[mediaId] = Position(atFrame, false)
    }

    /** An unseeked automatic transition proves both the old tail and an already rendered prefix. */
    fun automaticTransition(
        oldId: String,
        oldEnd: Long,
        newId: String,
        newFrame: Long,
        isPlaying: Boolean,
    ) {
        val previous = positions[oldId]
        if (isPlaying && previous != null && oldEnd > previous.frame)
            heard(oldId, previous.frame, oldEnd)
        positions[oldId] = Position(oldEnd, false)
        if (isPlaying && newFrame > 0) heard(newId, 0, newFrame)
        positions[newId] = Position(newFrame, isPlaying)
    }

    fun discontinuity(
        oldId: String,
        oldFrame: Long,
        newId: String,
        newFrame: Long,
        isPlaying: Boolean,
    ) {
        val previous = positions[oldId]
        if (previous != null && previous.playing && oldFrame > previous.frame)
            heard(oldId, previous.frame, oldFrame)
        positions[newId] = Position(newFrame, isPlaying)
    }
}
