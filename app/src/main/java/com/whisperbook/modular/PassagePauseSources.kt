package com.whisperbook.modular

import android.net.Uri
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.ConcatenatingMediaSource2
import androidx.media3.exoplayer.source.MediaSource
import java.io.File
import org.json.JSONObject

/**
 * Plays each line's take followed by the silence its Script plans after it (`pause_after_ms`), as
 * one media item: the line's id, position and checkpoints stay the take's own. The silence has
 * the take's rate and channels, so the audio output is not reconfigured between them.
 */
@OptIn(UnstableApi::class)
internal class PassagePauseSources(
    private val base: MediaSource.Factory,
    private val silenceDir: File,
) : MediaSource.Factory by base {
    override fun createMediaSource(mediaItem: MediaItem): MediaSource {
        val take = base.createMediaSource(mediaItem)
        val extras = mediaItem.mediaMetadata.extras ?: return take
        val pause = extras.getLong(PAUSE_AFTER_MS, 0L)
        val rate = extras.getInt("sample_rate", 0)
        val channels = extras.getInt("channels", 1)
        if (pause <= 0 || rate <= 0 || channels <= 0) return take
        val silence =
            runCatching { PassagePauses.silenceFile(silenceDir, rate, channels, pause) }.getOrNull()
                ?: return take
        val frames = extras.getLong("sample_frames", 0L)
        return ConcatenatingMediaSource2.Builder()
            .setMediaItem(mediaItem)
            .add(take, if (frames > 0) frames * 1000 / rate else C.TIME_UNSET)
            .add(base.createMediaSource(MediaItem.fromUri(Uri.fromFile(silence))), pause)
            .build()
    }

    companion object {
        const val PAUSE_AFTER_MS = "pause_after_ms"

        /** The queue entry's channels and planned pause, for the media item's extras. */
        fun putPause(extras: Bundle, entry: JSONObject, open: (JSONObject) -> File) {
            extras.putInt("channels", entry.optInt("channels", 1))
            extras.putLong(
                PAUSE_AFTER_MS,
                PassagePauses.process.afterMs(
                    entry.optJSONObject("script"),
                    entry.getString("utterance_id"),
                    open,
                ),
            )
        }
    }
}
