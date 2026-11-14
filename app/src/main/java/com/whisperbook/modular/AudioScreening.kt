package com.whisperbook.modular

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/** Conservative signal screening only; never an intelligibility or speaker-quality score. */
internal object AudioScreening {
    data class Measurement(
        val durationSeconds: Double,
        val silenceFraction: Double,
        val clippingFraction: Double,
        val flags: List<String>,
    )

    fun inspect(bytes: ByteArray, text: String): Measurement {
        val info = WavInfo.parse(bytes)
        require(info.bits == 16) { "Audio screening requires PCM16 WAV." }
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var offset = 12
        var samples = 0L
        var silent = 0L
        var clipped = 0L
        while (offset + 8 <= bytes.size) {
            val length = buffer.getInt(offset + 4)
            if (String(bytes, offset, 4, Charsets.US_ASCII) == "data") {
                var sampleAt = offset + 8
                while (sampleAt + 1 < offset + 8 + length) {
                    val value = abs(buffer.getShort(sampleAt).toInt())
                    if (value <= 32) silent++
                    if (value >= 32760) clipped++
                    samples++
                    sampleAt += 2
                }
            }
            offset += 8 + length + (length % 2)
        }
        val duration = info.frames.toDouble() / info.sampleRate
        val silence = if (samples == 0L) 1.0 else silent.toDouble() / samples
        val clipping = if (samples == 0L) 0.0 else clipped.toDouble() / samples
        val characters = text.codePoints().filter { Character.isLetterOrDigit(it) }.count()
        val flags = buildList {
            if (duration < 0.05) add("short_audio")
            if (silence > 0.98) add("mostly_silent_audio")
            if (clipping > 0.01) add("near_full_scale_audio")
            if (characters >= 20 && characters / duration !in 1.0..100.0)
                add("implausible_duration")
        }
        return Measurement(duration, silence, clipping, flags)
    }

    fun requireAcceptable(bytes: ByteArray, text: String) {
        val result = inspect(bytes, text)
        check(result.flags.isEmpty()) {
            "audio_quality: ${result.flags.joinToString()}. Signal screening requires another recording."
        }
    }
}
