package com.whisperbook.modular

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class AudioScreeningTest {
    private fun verdict(chars: Int, seconds: Double, speed: Double = 1.0) =
        AudioScreening.durationVerdict(chars, seconds, speed)

    private fun wav(seconds: Double, rate: Int = 16000): ByteArray {
        val frames = (seconds * rate).toInt()
        val data = ByteBuffer.allocate(44 + frames * 2).order(ByteOrder.LITTLE_ENDIAN)
        data
            .put("RIFF".toByteArray())
            .putInt(36 + frames * 2)
            .put("WAVEfmt ".toByteArray())
            .putInt(16)
            .putShort(1)
            .putShort(1)
            .putInt(rate)
            .putInt(rate * 2)
            .putShort(2)
            .putShort(16)
            .put("data".toByteArray())
            .putInt(frames * 2)
        repeat(frames) { data.putShort((4000 * kotlin.math.sin(it * 0.12)).toInt().toShort()) }
        return data.array()
    }

    @Test
    fun flagsRunOnsAndDroppedWordsButNotShortLines() {
        assertEquals("too long", verdict(61, 19.5))
        assertEquals("too short", verdict(125, 3.0))
        for ((chars, seconds) in listOf(8 to 1.37, 117 to 8.1, 35 to 3.1, 19 to 0.99)) assertNull(
            "$chars/$seconds",
            verdict(chars, seconds),
        )
    }

    @Test
    fun shortLinesAreScreenedToo() {
        assertEquals("too long", verdict(5, 2.0)) // limit 5/7 + 1 = 1.71 s
        assertEquals("too short", verdict(10, 0.3))
        assertNull(verdict(0, 5.0))
    }

    @Test
    fun boundariesAreInclusive() {
        assertNull(verdict(70, 11.0)) // exactly chars/7 + 1
        assertEquals("too long", verdict(70, 11.01))
        assertNull(verdict(56, 2.0)) // exactly 28 chars/s
        assertEquals("too short", verdict(56, 1.99))
    }

    @Test
    fun boundsScaleWithSpeed() {
        for (speed in listOf(0.5, 2.0)) assertNull("speed $speed", verdict(117, 8.1 / speed, speed))
        for (wpm in listOf(80.0, 400.0)) {
            val factor = AudioScreening.speedFactor(null, wpm)!!
            assertNull("wpm $wpm", verdict(117, 8.1 / factor, factor))
        }
        assertEquals("too long", verdict(35, 6.2, 1.0))
        assertNull(verdict(35, 6.2, 0.5))
        assertEquals("too long", verdict(61, 19.5 / 0.5, 0.5))
        assertEquals("too short", verdict(125, 3.0 / 2.0, 2.0))
    }

    @Test
    fun speedFactorExtraction() {
        assertEquals(0.5, AudioScreening.speedFactor(0.5, null)!!, 1e-9)
        assertEquals(0.5, AudioScreening.speedFactor(0.5, 350.0)!!, 1e-9) // speed wins
        assertEquals(2.0, AudioScreening.speedFactor(null, 350.0)!!, 1e-9)
        assertNull(AudioScreening.speedFactor(null, null))
        assertNull(AudioScreening.speedFactor(0.0, null))
        assertNull(AudioScreening.speedFactor(Double.NaN, null))
    }

    @Test
    fun unknownSpeedSkipsTheDurationScreenAndRecordsIt() {
        val run = "a".repeat(61)
        val skipped = AudioScreening.inspect(wav(19.5), run, null)
        assertTrue(skipped.durationScreenSkipped)
        assertFalse(skipped.flags.contains("implausible_duration"))
        AudioScreening.requireAcceptable(wav(19.5), run, null) // does not throw

        val known = AudioScreening.inspect(wav(19.5), run, 1.0)
        assertFalse(known.durationScreenSkipped)
        assertTrue(known.flags.contains("implausible_duration"))
        assertTrue(AudioScreening.inspect(wav(2.0), "", null).let { !it.durationScreenSkipped })
    }

    @Test
    fun systemSpeechKeepsTheEarlierLooseRule() {
        val system = AudioScreening.DurationRule.SYSTEM_SPEECH
        val run = "a".repeat(61)
        // 3.1 characters per second: flagged by the neural rule, accepted for system speech.
        assertTrue(AudioScreening.inspect(wav(19.5), run, 1.0).flags.isNotEmpty())
        val loose = AudioScreening.inspect(wav(19.5), run, null, system)
        assertTrue(loose.flags.toString(), loose.flags.isEmpty())
        assertFalse(loose.durationScreenSkipped)
        // Lines under 20 letters are not screened for duration.
        assertTrue(AudioScreening.inspect(wav(2.0), "Non.", null, system).flags.isEmpty())
        // Grossly truncated audio is still caught: 61 characters in 0.1 s.
        assertTrue(
            AudioScreening.inspect(wav(0.1), run, null, system)
                .flags
                .contains("implausible_duration")
        )
        AudioScreening.requireAcceptable(wav(19.5), run, null, system) // does not throw
    }

    @Test
    fun requireAcceptableRejectsWithTheRetryMarker() {
        val failure =
            runCatching { AudioScreening.requireAcceptable(wav(19.5), "a".repeat(61), 1.0) }
                .exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertTrue(failure!!.message!!.startsWith("audio_quality:"))
        AudioScreening.requireAcceptable(wav(2.0), "A synthetic signal checks it.", 1.0)
    }
}
