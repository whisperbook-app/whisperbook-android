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
        /** True when the speaking speed was unknown, so the duration screen was not applied. */
        val durationScreenSkipped: Boolean = false,
    )

    // Calibrated on the voice-engine benchmark; mirrors the voice processor's duration_screen.
    // A take is too long above chars / 7 + 1 s and too short above 28 chars/s, at normal speed.
    private const val SLOW_CHARS_PER_SECOND = 7.0
    private const val FAST_CHARS_PER_SECOND = 28.0
    private const val ALLOWANCE_SECONDS = 1.0

    /** Returns "too long", "too short" or null. [speedFactor] is 1.0 at normal speaking speed. */
    fun durationVerdict(chars: Int, seconds: Double, speedFactor: Double): String? {
        if (chars <= 0) return null
        val normal = seconds * speedFactor
        val count = chars.toDouble()
        return when {
            normal > count / SLOW_CHARS_PER_SECOND + ALLOWANCE_SECONDS -> "too long"
            count / normal > FAST_CHARS_PER_SECOND -> "too short"
            else -> null
        }
    }

    /** Effective speed multiplier: neural `speed`, else `rate_wpm / 175`; null when unknown. */
    fun speedFactor(speed: Double?, rateWpm: Double?): Double? =
        (speed ?: rateWpm?.let { it / NORMAL_RATE_WPM })?.takeIf { it.isFinite() && it > 0.0 }

    /** Same, read from a render request's `settings` object. */
    fun speedFactor(settings: org.json.JSONObject?): Double? =
        speedFactor(
            settings?.optDouble("speed", Double.NaN)?.takeUnless { it.isNaN() },
            settings?.optDouble("rate_wpm", Double.NaN)?.takeUnless { it.isNaN() },
        )

    private const val NORMAL_RATE_WPM = 175.0

    /**
     * Which duration rule applies. The tight rule was calibrated on neural engines only. System
     * speech keeps the earlier loose rule: a retry there produces the same audio, so a false flag
     * would stop the chapter for good.
     */
    enum class DurationRule {
        NEURAL,
        SYSTEM_SPEECH,
    }

    private fun looseVerdict(text: String, seconds: Double): String? {
        val characters = text.codePoints().filter { Character.isLetterOrDigit(it) }.count()
        return if (characters >= 20 && characters / seconds !in 1.0..100.0) "implausible" else null
    }

    fun inspect(
        bytes: ByteArray,
        text: String,
        speedFactor: Double?,
        rule: DurationRule = DurationRule.NEURAL,
    ): Measurement {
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
        val characters = text.codePointCount(0, text.length)
        val neural = rule == DurationRule.NEURAL
        val skipped = neural && speedFactor == null && characters > 0
        val verdict =
            if (neural) speedFactor?.let { durationVerdict(characters, duration, it) }
            else looseVerdict(text, duration)
        val flags = buildList {
            if (duration < 0.05) add("short_audio")
            if (silence > 0.98) add("mostly_silent_audio")
            if (clipping > 0.01) add("near_full_scale_audio")
            if (verdict != null) add("implausible_duration")
        }
        return Measurement(duration, silence, clipping, flags, skipped)
    }

    fun requireAcceptable(
        bytes: ByteArray,
        text: String,
        speedFactor: Double?,
        rule: DurationRule = DurationRule.NEURAL,
    ) {
        val result = inspect(bytes, text, speedFactor, rule)
        check(result.flags.isEmpty()) {
            "audio_quality: ${result.flags.joinToString()}. Signal screening requires another recording."
        }
    }
}
