package com.whisperbook.modular

import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The player plays a line's planned pause after its take (1.8.19): one media item per line whose
 * length is the take plus the pause, played in real time.
 */
@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(UnstableApi::class)
class PassagePauseSourcesAcceptanceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val dir = File(context.cacheDir, "passage-pause-test").apply { deleteRecursively(); mkdirs() }

    /** A 300 ms tone at 44.1 kHz mono, so the take itself is not silent. */
    private fun take(name: String): File {
        val pcm = Wav.silence(44_100, 1, 300)
        val b = ByteBuffer.wrap(pcm).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until (pcm.size - 44) / 2)
            b.putShort(44 + 2 * i, (8000 * sin(2 * Math.PI * 440 * i / 44_100.0)).toInt().toShort())
        return File(dir, name).apply { writeBytes(pcm) }
    }

    private fun item(id: String, pauseMs: Long) =
        MediaItem.Builder().setMediaId(id).setUri(Uri.fromFile(take("$id.wav")))
            .setMediaMetadata(
                MediaMetadata.Builder().setExtras(
                    Bundle().apply {
                        putInt("sample_rate", 44_100)
                        putLong("sample_frames", 13_230)
                        putInt("channels", 1)
                        putLong(PassagePauseSources.PAUSE_AFTER_MS, pauseMs)
                    }
                ).build()
            ).build()

    private fun <T> main(block: () -> T): T {
        var result: T? = null
        instrumentation.runOnMainSync { result = block() }
        @Suppress("UNCHECKED_CAST") return result as T
    }

    private fun waitFor(timeoutMs: Long, condition: () -> Boolean) {
        val until = SystemClock.elapsedRealtime() + timeoutMs
        while (!main(condition)) {
            check(SystemClock.elapsedRealtime() < until) { "timed out" }
            SystemClock.sleep(10)
        }
    }

    @Test
    fun aLineLastsItsTakeAndItsPauseAndKeepsItsOwnId() {
        val player = main {
            ExoPlayer.Builder(context)
                .setMediaSourceFactory(PassagePauseSources(DefaultMediaSourceFactory(context), dir))
                .build().apply {
                    volume = 0f
                    setMediaItems(listOf(item("line-1", 250), item("line-2", 0)))
                    prepare()
                }
        }
        try {
            waitFor(10_000) { player.playbackState == Player.STATE_READY }
            assertEquals("line-1", main { player.currentMediaItem!!.mediaId })
            assertEquals(550.0, main { player.duration }.toDouble(), 5.0)
            val started = main { player.play(); SystemClock.elapsedRealtime() }
            waitFor(10_000) { player.currentMediaItemIndex == 1 }
            val firstLine = SystemClock.elapsedRealtime() - started
            assertEquals("line-2", main { player.currentMediaItem!!.mediaId })
            assertEquals(300.0, main { player.duration }.toDouble(), 5.0)
            assertTrue("line 1 played for $firstLine ms", firstLine >= 520)
            waitFor(10_000) { player.playbackState == Player.STATE_ENDED }
            assertTrue(File(dir, "silence-44100-1-250.wav").isFile)
        } finally {
            main { player.release() }
        }
    }
}
