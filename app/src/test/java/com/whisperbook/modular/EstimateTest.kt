package com.whisperbook.modular

import com.whisperbook.modular.CastRouting.RANKER
import com.whisperbook.modular.CastRouting.RANKER_GPU
import com.whisperbook.modular.CastRouting.RANKER_NPU
import com.whisperbook.modular.Source.Estimated
import com.whisperbook.modular.Source.Failed
import com.whisperbook.modular.Source.Measured
import com.whisperbook.modular.Source.NoModel
import com.whisperbook.modular.Source.NotCalibrated
import com.whisperbook.modular.Source.NotOnThisPhone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rules. Their JSON (`EstimateResult`, `Calibration`) is tested on a device,
 * `EstimateJsonTest`: the JVM tests have no `org.json`.
 */
class EstimateTest {
    private val delta = 1e-9

    /** Ratios shaped like the reference phones: A024 (SM8735) and the OnePlus 6T (SDM845). */
    private val table =
        Calibration(
            version = 3,
            probeVersion = 1,
            calibrated = true,
            paths =
                mapOf(
                    RANKER to mapOf("SM8735" to 0.20, "SDM845" to 0.30),
                    RANKER_GPU to mapOf("SDM845" to 1.20),
                    "voice" to mapOf("SM8735" to 0.010, "SDM845" to 0.014),
                ),
            npuMeasured = mapOf("SM8735" to 4.6),
        )

    private val downloads =
        mapOf(RANKER to 605_300_000L, RANKER_GPU to 325_300_000L, RANKER_NPU to 589_100_000L)

    @Test
    fun cpu_estimate_uses_mean_ratio_and_widened_range() {
        val e = Estimates.ranker(RANKER, probeMs = 40.0, socModel = "SM8650", table = table)
        assertEquals(Estimated, e.source)
        assertEquals(40.0 * 0.25, e.seconds!!, delta)
        assertEquals(40.0 * 0.20 * 0.85, e.low!!, delta)
        assertEquals(40.0 * 0.30 * 1.15, e.high!!, delta)
        assertNull(e.rtf)
    }

    @Test
    fun gpu_on_sdm845_loses_to_cpu() {
        // The 6T: CPU 25.0 s and GPU 143.9 s measured; probes in the same proportion.
        val rows =
            listOf(
                Estimates.ranker(RANKER, 83.0, "SDM845", table),
                Estimates.ranker(RANKER_GPU, 120.0, "SDM845", table),
                Estimate(RANKER_NPU, source = NotOnThisPhone),
            )
        val s = Estimates.suggestRanker(rows, downloads)!!
        assertEquals(RANKER, s.module)
        assertNull(s.aboutTheSameAs)
    }

    @Test
    fun npu_on_sm8735_is_the_measurement() {
        val e = Estimates.ranker(RANKER_NPU, probeMs = null, socModel = "SM8735", table = table)
        assertEquals(Estimated, e.source)
        assertEquals(4.6, e.seconds!!, delta)
        assertEquals(e.seconds, e.low)
        assertEquals(e.seconds, e.high)
    }

    @Test
    fun npu_elsewhere_is_no_model() {
        assertEquals(NoModel, Estimates.ranker(RANKER_NPU, null, "SM8650", table).source)
        assertEquals(NoModel, Estimates.ranker(RANKER_NPU, null, null, table).source)
    }

    @Test
    fun no_ratio_no_estimate() {
        val noGpu = table.copy(paths = table.paths - RANKER_GPU)
        val e = Estimates.ranker(RANKER_GPU, 120.0, "SM8650", noGpu)
        assertEquals(NotCalibrated, e.source)
        assertNull(e.seconds)
        assertEquals(NotCalibrated, Estimates.voice("voice-fr", 40.0, table).source)
    }

    @Test
    fun uncalibrated_shows_no_number() {
        val placeholder = table.copy(calibrated = false)
        for (e in
            listOf(
                Estimates.ranker(RANKER, 40.0, "SM8735", placeholder),
                Estimates.voice("voice", 40.0, placeholder),
            )) {
            assertEquals(NotCalibrated, e.source)
            assertNull(e.seconds)
            assertNull(e.rtf)
        }
        // The NPU figure is a measurement on the A024, not a calibration: it stays.
        assertEquals(
            4.6,
            Estimates.ranker(RANKER_NPU, null, "SM8735", placeholder).seconds!!,
            delta,
        )
    }

    @Test
    fun a_failed_probe_gives_a_failed_row() {
        val e = Estimates.ranker(RANKER_GPU, probeMs = null, socModel = "SM8650", table = table)
        assertEquals(Failed, e.source)
        assertNull(e.seconds)
    }

    @Test
    fun voice_estimate_is_a_real_time_factor() {
        val e = Estimates.voice("voice", 40.0, table)
        assertEquals(Estimated, e.source)
        assertEquals(40.0 * 0.012, e.rtf!!, delta)
        assertEquals(40.0 * 0.010 * 0.85, e.low!!, delta)
        assertEquals(40.0 * 0.014 * 1.15, e.high!!, delta)
        assertNull(e.seconds)
    }

    @Test
    fun system_voice_is_measured() {
        val e = Estimates.systemVoice(generationS = 1.5, audioS = 10.0)
        assertEquals(Measured, e.source)
        assertEquals(Estimates.SYSTEM_VOICE, e.module)
        assertEquals(0.15, e.rtf!!, delta)
    }

    @Test
    fun measured_replaces_estimate() {
        val estimates =
            listOf(
                Estimates.ranker(RANKER, 40.0, "SM8735", table),
                Estimates.ranker(RANKER_GPU, 50.0, "SM8735", table),
                Estimates.voice("voice", 40.0, table),
            )
        val full =
            BenchmarkResult(
                listOf(
                    PackResult(RANKER, PackState.Done, seconds = 8.9),
                    PackResult(RANKER_GPU, PackState.NotInstalled),
                    PackResult(RANKER_NPU, PackState.Done, seconds = 4.6, agreement = 0.993),
                ),
                "1.8.1",
                1L,
            )
        val voices = listOf(Estimate("voice", rtf = 0.3, low = 0.3, high = 0.3, source = Measured))
        val merged = Estimates.merge(estimates, full, voices).associateBy { it.module }
        assertEquals(Measured, merged.getValue(RANKER).source)
        assertEquals(8.9, merged.getValue(RANKER).seconds!!, delta)
        assertEquals(8.9, merged.getValue(RANKER).low!!, delta)
        // A pack the full benchmark did not run keeps its estimate.
        assertEquals(Estimated, merged.getValue(RANKER_GPU).source)
        // A measured row the estimate did not have is added.
        assertEquals(Measured, merged.getValue(RANKER_NPU).source)
        assertEquals(0.3, merged.getValue("voice").rtf!!, delta)
        assertEquals(Measured, merged.getValue("voice").source)
    }

    @Test
    fun overlap_prefers_smaller_download() {
        val rows =
            listOf(
                Estimate(RANKER, seconds = 10.0, low = 8.0, high = 12.0, source = Estimated),
                Estimate(RANKER_GPU, seconds = 11.0, low = 9.0, high = 13.0, source = Estimated),
            )
        val s = Estimates.suggestRanker(rows, downloads)!!
        assertEquals(RANKER_GPU, s.module)
        assertEquals(RANKER, s.aboutTheSameAs)
        // Apart, the faster wins whatever its size.
        val apart = listOf(rows[0], rows[1].copy(seconds = 20.0, low = 18.0, high = 22.0))
        assertEquals(RankerSuggestion(RANKER, null), Estimates.suggestRanker(apart, downloads))
    }

    @Test
    fun no_number_no_suggestion() {
        val rows =
            listOf(Estimate(RANKER, source = NotCalibrated), Estimate(RANKER_GPU, source = Failed))
        assertNull(Estimates.suggestRanker(rows, downloads))
    }

    @Test
    fun voice_thresholds() {
        assertEquals(VoiceAdvice.Neural, Estimates.suggestVoice(0.5))
        assertEquals(VoiceAdvice.NeuralPrepareAhead, Estimates.suggestVoice(0.51))
        assertEquals(VoiceAdvice.NeuralPrepareAhead, Estimates.suggestVoice(1.0))
        assertEquals(VoiceAdvice.SystemVoice, Estimates.suggestVoice(1.01))
        assertEquals(VoiceAdvice.Unknown, Estimates.suggestVoice(null))
    }

    @Test
    fun old_calibration_is_stale() {
        val result =
            EstimateResult(listOf(Estimate(RANKER, source = NotCalibrated)), "1.8.1", 3, 1, 5L)
        assertFalse(Estimates.stale(result, table))
        assertTrue(Estimates.stale(result.copy(calibrationVersion = 2), table))
        assertTrue(Estimates.stale(result.copy(probeVersion = 0), table))
    }
}
