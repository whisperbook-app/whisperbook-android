package com.whisperbook.modular

import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/** Conservative signal screening for both PCM16 WAV and Ogg/Opus takes (Contracts v2.0). */
internal object AudioScreening {
    data class Measurement(
        val durationSeconds: Double,
        val silenceFraction: Double,
        val clippingFraction: Double,
        val flags: List<String>,
        /** True when the speaking speed was unknown, so the duration screen was not applied. */
        val durationScreenSkipped: Boolean = false,
    )

    private const val SLOW_CHARS_PER_SECOND = 7.0
    private const val FAST_CHARS_PER_SECOND = 28.0
    private const val ALLOWANCE_SECONDS = 1.0
    private const val NORMAL_RATE_WPM = 175.0
    private const val OPUS_CLOCK_HZ = 48_000.0

    /** Returns "too long", "too short" or null. [speedFactor] is 1.0 at normal speaking speed. */
    fun durationVerdict(chars: Int, seconds: Double, speedFactor: Double): String? {
        if (chars <= 0 || seconds <= 0.0) return null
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

    /** Same, read from a render request's `semantic_settings` (or legacy `settings`) object. */
    fun speedFactor(settings: org.json.JSONObject?): Double? =
        speedFactor(
            settings?.optDouble("speed", Double.NaN)?.takeUnless { it.isNaN() },
            settings?.optDouble("rate_wpm", Double.NaN)?.takeUnless { it.isNaN() },
        )

    enum class DurationRule {
        NEURAL,
        SYSTEM_SPEECH,
    }

    private fun looseVerdict(text: String, seconds: Double): String? {
        if (seconds <= 0.0) return "implausible"
        val characters = text.codePoints().filter { Character.isLetterOrDigit(it) }.count()
        return if (characters >= 20 && characters / seconds !in 1.0..100.0) "implausible" else null
    }

    /** Returns true when [bytes] begin with an RFC 3533 Ogg page capture pattern (`OggS`). */
    fun isOggOpus(bytes: ByteArray): Boolean =
        bytes.size >= 28 &&
            bytes[0] == 'O'.code.toByte() &&
            bytes[1] == 'g'.code.toByte() &&
            bytes[2] == 'g'.code.toByte() &&
            bytes[3] == 'S'.code.toByte()

    /**
     * Parses RFC 7845 Ogg/Opus framing to compute `(sampleRate=48000, frames48k)` from OpusHead
     * `pre_skip` and the final Ogg page's granule position.
     */
    fun parseOggOpusDuration(bytes: ByteArray): Pair<Int, Long> {
        require(isOggOpus(bytes)) { "Audio bytes are not an Ogg/Opus stream." }
        var offset = 0
        var preSkip = 0L
        var lastGranule = 0L
        var seenOpusHead = false
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        while (offset + 27 <= bytes.size) {
            if (
                bytes[offset] != 'O'.code.toByte() ||
                    bytes[offset + 1] != 'g'.code.toByte() ||
                    bytes[offset + 2] != 'g'.code.toByte() ||
                    bytes[offset + 3] != 'S'.code.toByte()
            ) {
                break
            }
            val granule = bb.getLong(offset + 6)
            val segments = bytes[offset + 26].toInt() and 0xFF
            val headerEnd = offset + 27 + segments
            if (headerEnd > bytes.size) break
            var bodyLen = 0
            for (i in 0 until segments) bodyLen += bytes[offset + 27 + i].toInt() and 0xFF
            if (headerEnd + bodyLen > bytes.size) break
            if (
                !seenOpusHead &&
                    bodyLen >= 19 &&
                    String(bytes, headerEnd, 8, Charsets.US_ASCII) == "OpusHead"
            ) {
                preSkip = (bb.getShort(headerEnd + 10).toInt() and 0xFFFF).toLong()
                seenOpusHead = true
            }
            if (granule >= 0 && granule > lastGranule) lastGranule = granule
            offset = headerEnd + bodyLen
        }
        require(seenOpusHead) { "Ogg stream missing OpusHead identification header." }
        val frames = (lastGranule - preSkip).coerceAtLeast(0L)
        return 48_000 to frames
    }

    fun inspect(
        bytes: ByteArray,
        text: String,
        speedFactor: Double?,
        rule: DurationRule = DurationRule.NEURAL,
    ): Measurement {
        if (isOggOpus(bytes)) {
            val (rate, frames) = parseOggOpusDuration(bytes)
            val duration = frames.toDouble() / rate.toDouble()
            val characters = text.codePointCount(0, text.length)
            val neural = rule == DurationRule.NEURAL
            val skipped = neural && speedFactor == null && characters > 0
            val verdict =
                if (neural) speedFactor?.let { durationVerdict(characters, duration, it) }
                else looseVerdict(text, duration)
            val flags = buildList {
                if (duration < 0.05) add("short_audio")
                if (verdict != null) add("implausible_duration")
            }
            return Measurement(
                durationSeconds = duration,
                silenceFraction = 0.0,
                clippingFraction = 0.0,
                flags = flags,
                durationScreenSkipped = skipped,
            )
        }

        val info = WavInfo.parse(bytes)
        require(info.bits == 16) { "Audio screening requires PCM16 WAV or Ogg/Opus." }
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
