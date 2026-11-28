package com.whisperbook.modular

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WavTest {
    /**
     * A PCM WAV header for [frames] frames, with an optional chunk before `data`, as engines write.
     */
    private fun wav(
        rate: Int,
        channels: Int,
        bits: Int,
        frames: Int,
        extra: Boolean = false,
    ): ByteArray {
        val data = frames * channels * bits / 8
        val list = if (extra) 8 + 4 else 0
        val b = ByteBuffer.allocate(44 + list + data).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36 + list + data).put("WAVE".toByteArray())
        b.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(channels.toShort())
        b.putInt(rate).putInt(rate * channels * bits / 8).putShort((channels * bits / 8).toShort())
        b.putShort(bits.toShort())
        if (extra) b.put("LIST".toByteArray()).putInt(4).put("INFO".toByteArray())
        b.put("data".toByteArray()).putInt(data)
        return b.array()
    }

    @Test
    fun seconds_from_the_data_chunk() {
        assertEquals(2.0, Wav.seconds(wav(22_050, 1, 16, 44_100))!!, 1e-9)
        assertEquals(0.5, Wav.seconds(wav(24_000, 2, 16, 12_000, extra = true))!!, 1e-9)
    }

    @Test
    fun not_a_wav_is_null() {
        assertNull(Wav.seconds(ByteArray(10)))
        assertNull(Wav.seconds("RIFF0000WAVEjunk".toByteArray()))
    }

    @Test
    fun a_streamed_header_counts_the_bytes_that_follow() {
        // Some engines write the header before the audio and leave the data size at 0 or -1.
        val w = wav(16_000, 1, 16, 16_000)
        ByteBuffer.wrap(w).order(ByteOrder.LITTLE_ENDIAN).putInt(40, -1)
        assertEquals(1.0, Wav.seconds(w)!!, 1e-9)
    }
}
