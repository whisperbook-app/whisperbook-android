package com.whisperbook.modular

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** The length of a PCM WAV recording, read from its header. */
internal object Wav {
    /**
     * Seconds of audio in [bytes], from its `fmt ` and `data` chunks; null when it is not a PCM
     * WAV. A `data` size of 0 or more than what follows (a header written before streamed audio)
     * counts the bytes that follow.
     */
    fun seconds(bytes: ByteArray): Double? {
        if (bytes.size < 12) return null
        val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun tag(at: Int) = String(bytes, at, 4, Charsets.US_ASCII)
        if (tag(0) != "RIFF" || tag(8) != "WAVE") return null
        var at = 12
        var bytesPerSecond = 0L
        while (at + 8 <= bytes.size) {
            val id = tag(at)
            val size = b.getInt(at + 4).toLong() and 0xffffffffL
            val body = at + 8
            when (id) {
                "fmt " -> {
                    if (body + 16 > bytes.size) return null
                    val channels = b.getShort(body + 2).toInt()
                    val rate = b.getInt(body + 4).toLong()
                    val bits = b.getShort(body + 14).toInt()
                    bytesPerSecond = rate * channels * bits / 8
                }
                "data" -> {
                    if (bytesPerSecond <= 0) return null
                    val after = (bytes.size - body).toLong()
                    val data = if (size == 0L || size > after) after else size
                    return data.toDouble() / bytesPerSecond
                }
            }
            if (size > bytes.size) return null
            at = body + size.toInt() + (size.toInt() and 1)
        }
        return null
    }

    /** [milliseconds] of silence as a 16-bit PCM WAV with [channels] at [sampleRate]. */
    fun silence(sampleRate: Int, channels: Int, milliseconds: Long): ByteArray {
        require(sampleRate > 0 && channels > 0 && milliseconds >= 0)
        val data = (sampleRate.toLong() * milliseconds / 1000 * channels * 2).toInt()
        return ByteBuffer.allocate(44 + data).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII)).putInt(36 + data)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII)).putInt(16)
            putShort(1).putShort(channels.toShort()).putInt(sampleRate)
            putInt(sampleRate * channels * 2).putShort((channels * 2).toShort()).putShort(16)
            put("data".toByteArray(Charsets.US_ASCII)).putInt(data)
        }.array()
    }
}
