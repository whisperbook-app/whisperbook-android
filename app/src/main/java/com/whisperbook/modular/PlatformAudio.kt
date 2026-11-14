package com.whisperbook.modular

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.CancellationException

/** Android system-voice output adapter. No audio is published until normalization finishes. */
internal object PlatformAudio {
    const val NORMALIZATION_VERSION = "pcm16-sinc-hann64-v1"
    const val DEFAULT_SAMPLE_RATE = 24000

    fun normalizeWav(
        source: ByteArray,
        outputRate: Int,
        cancelled: () -> Boolean = { false },
    ): ByteArray {
        val info = WavInfo.parse(source)
        require(info.channels == 1 && info.bits == 16) {
            "The installed speech engine produced unsupported audio."
        }
        require(outputRate in 8000..48000)
        val input = ByteBuffer.wrap(source).order(ByteOrder.LITTLE_ENDIAN)
        var offset = 12
        var pcmOffset = -1
        var pcmBytes = 0
        while (offset + 8 <= source.size) {
            val length = input.getInt(offset + 4)
            require(length >= 0 && offset.toLong() + 8 + length <= source.size)
            if (String(source, offset, 4, Charsets.US_ASCII) == "data") {
                require(pcmOffset < 0 && length % 2 == 0) {
                    "The speech WAV has ambiguous PCM data."
                }
                pcmOffset = offset + 8
                pcmBytes = length
            }
            offset += 8 + length + length % 2
        }
        require(pcmOffset >= 0 && pcmBytes > 0)
        val samples = ShortArray(pcmBytes / 2) { input.getShort(pcmOffset + it * 2) }
        if (info.sampleRate == outputRate) return wav(samples, outputRate)
        val frames =
            ((samples.size.toLong() * outputRate + info.sampleRate / 2) / info.sampleRate).toInt()
        require(frames in 1..(48000 * 120)) { "This passage is too long to normalize safely." }
        val result = ShortArray(frames)
        val ratio = info.sampleRate.toDouble() / outputRate
        // A finite, symmetric low-pass reconstruction kernel removes frequencies above the
        // destination Nyquist limit before downsampling. Output positions compensate its delay.
        val cutoff = min(1.0, outputRate.toDouble() / info.sampleRate) * 0.94
        val radius = 32
        for (frame in result.indices) {
            if (frame % 1024 == 0 && cancelled())
                throw CancellationException("Audio preparation cancelled")
            val position = (frame + 0.5) * ratio - 0.5
            val center = floor(position).toInt()
            var value = 0.0
            var total = 0.0
            for (index in center - radius + 1..center + radius) {
                val distance = index - position
                if (abs(distance) >= radius) continue
                val x = cutoff * distance
                val sinc = if (abs(x) < 1e-12) 1.0 else sin(PI * x) / (PI * x)
                val window = 0.5 + 0.5 * cos(PI * distance / radius)
                val weight = cutoff * sinc * window
                value += samples[index.coerceIn(0, samples.lastIndex)] * weight
                total += weight
            }
            result[frame] = (value / total).roundToInt().coerceIn(-32768, 32767).toShort()
        }
        return wav(result, outputRate)
    }

    fun wav(samples: ShortArray, sampleRate: Int): ByteArray {
        require(sampleRate in 8000..48000 && samples.isNotEmpty())
        val output = ByteBuffer.allocate(44 + samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        output.put("RIFF".toByteArray(Charsets.US_ASCII)).putInt(output.capacity() - 8)
        output.put("WAVEfmt ".toByteArray(Charsets.US_ASCII)).putInt(16)
        output
            .putShort(1)
            .putShort(1)
            .putInt(sampleRate)
            .putInt(sampleRate * 2)
            .putShort(2)
            .putShort(16)
        output.put("data".toByteArray(Charsets.US_ASCII)).putInt(samples.size * 2)
        samples.forEach { output.putShort(it) }
        return output.array()
    }
}
