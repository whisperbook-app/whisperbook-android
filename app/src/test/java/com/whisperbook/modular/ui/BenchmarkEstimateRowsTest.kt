package com.whisperbook.modular.ui

import com.whisperbook.modular.BenchmarkResult
import com.whisperbook.modular.CastRouting.RANKER
import com.whisperbook.modular.CastRouting.RANKER_GPU
import com.whisperbook.modular.CastRouting.RANKER_NPU
import com.whisperbook.modular.Estimate
import com.whisperbook.modular.EstimateResult
import com.whisperbook.modular.Estimates
import com.whisperbook.modular.PackResult
import com.whisperbook.modular.PackState
import com.whisperbook.modular.Source
import com.whisperbook.modular.VoiceAdvice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Benchmark screen with a quick estimate: what each row says, and what is suggested. */
class BenchmarkEstimateRowsTest {
    private val plan =
        listOf(
            PackResult(RANKER, PackState.Done),
            PackResult(RANKER_GPU, PackState.NotInstalled),
            PackResult(RANKER_NPU, PackState.NotOnThisPhone),
        )

    private fun estimate(vararg rows: Estimate) =
        EstimateResult(rows.toList(), "1.8.3", 1, 1, 0, mapOf("cpu" to 37.0))

    private val cpu = Estimate(RANKER, 25.0, 20.0, 31.0, source = Source.Estimated)
    private val gpu = Estimate(RANKER_GPU, 12.0, 9.0, 15.0, source = Source.Estimated)

    @Test
    fun rows_label_estimate_and_measured() {
        val last =
            BenchmarkResult(listOf(PackResult(RANKER, PackState.Done, seconds = 8.9)), "1.8.3", 0)
        val rows = BenchmarkRows.build(plan, last, estimate(cpu, gpu)).associateBy { it.module }
        // The measurement wins over the estimate.
        assertEquals(RowValue.Seconds(8.9), rows.getValue(RANKER).value)
        // A pack not installed shows its estimate, and says it is not installed.
        assertEquals(RowValue.Estimated(12.0, 9.0, 15.0), rows.getValue(RANKER_GPU).value)
        assertFalse(rows.getValue(RANKER_GPU).installed)
        assertEquals(RowValue.NotOnThisPhone, rows.getValue(RANKER_NPU).value)
    }

    @Test
    fun uncalibrated_row_has_no_number() {
        val rows =
            BenchmarkRows.build(
                    plan,
                    null,
                    estimate(
                        Estimate(RANKER, source = Source.NotCalibrated),
                        Estimate(RANKER_GPU, source = Source.NotCalibrated),
                    ),
                )
                .associateBy { it.module }
        assertEquals(RowValue.NotCalibrated, rows.getValue(RANKER).value)
        // Not installed and no number: as before the estimate.
        assertEquals(RowValue.NotInstalled, rows.getValue(RANKER_GPU).value)
    }

    @Test
    fun no_model_and_failed_rows() {
        val npuPlan =
            plan.map {
                if (it.module == RANKER_NPU) it.copy(state = PackState.NotInstalled) else it
            }
        val rows =
            BenchmarkRows.build(
                    npuPlan,
                    null,
                    estimate(
                        Estimate(RANKER, source = Source.Failed),
                        Estimate(RANKER_NPU, source = Source.NoModel),
                    ),
                )
                .associateBy { it.module }
        assertEquals(RowValue.Failed, rows.getValue(RANKER).value)
        assertEquals(RowValue.NoModel, rows.getValue(RANKER_NPU).value)
    }

    @Test
    fun without_an_estimate_the_rows_are_as_before() {
        assertEquals(BenchmarkRows.build(plan, null), BenchmarkRows.build(plan, null, null))
    }

    @Test
    fun voice_rows_and_their_advice() {
        val rows =
            VoiceRows.build(
                    estimate(
                        Estimate(
                            "voice",
                            low = 0.4,
                            high = 0.8,
                            rtf = 0.6,
                            source = Source.Estimated,
                        ),
                        Estimate("voice-fr", source = Source.NotCalibrated),
                        Estimates.systemVoice(0.3, 41.9),
                    )
                )
                .associateBy { it.module }
        assertEquals(listOf("voice", "voice-fr", Estimates.SYSTEM_VOICE), VoiceRows.ORDER)
        assertEquals(VoiceValue.Rtf(0.6, measured = false), rows.getValue("voice").value)
        assertEquals(VoiceAdvice.NeuralPrepareAhead, rows.getValue("voice").advice)
        assertEquals(VoiceValue.NotCalibrated, rows.getValue("voice-fr").value)
        assertNull(rows.getValue("voice-fr").advice)
        val system = rows.getValue(Estimates.SYSTEM_VOICE)
        assertTrue(system.value is VoiceValue.Rtf && (system.value as VoiceValue.Rtf).measured)
        assertEquals(VoiceAdvice.Neural, system.advice)
    }

    @Test
    fun no_estimate_no_voice_rows() {
        assertEquals(emptyList<VoiceRow>(), VoiceRows.build(null))
    }

    private val downloads =
        mapOf(RANKER to 605_300_000L, RANKER_GPU to 325_300_000L, RANKER_NPU to 589_100_000L)

    @Test
    fun suggestion_offers_download_not_install() {
        val got =
            BenchmarkSuggestions.build(
                estimate(cpu, gpu),
                null,
                installed = { it == RANKER || it == "voice" },
                selected = { true },
                downloads = downloads,
            )
        // The GPU is fastest and not installed: download it.
        assertEquals(listOf(Suggest.Download(RANKER_GPU, 325_300_000L, null)), got)
        // The fastest is installed already: nothing to download.
        val cpuFastest = gpu.copy(seconds = 40.0, low = 35.0, high = 45.0)
        assertEquals(
            emptyList<Suggest>(),
            BenchmarkSuggestions.build(
                estimate(cpu, cpuFastest),
                null,
                { it == RANKER },
                { true },
                downloads,
            ),
        )
    }

    @Test
    fun about_the_same_is_said() {
        val close = gpu.copy(seconds = 26.0, low = 22.0, high = 30.0)
        val got =
            BenchmarkSuggestions.build(estimate(cpu, close), null, { false }, { true }, downloads)
        assertEquals(listOf(Suggest.Download(RANKER_GPU, 325_300_000L, RANKER)), got)
    }

    @Test
    fun voice_suggestions_follow_the_advice() {
        val slow = Estimate("voice", low = 1.2, high = 1.8, rtf = 1.5, source = Source.Estimated)
        val fast =
            Estimate("voice-fr", low = 0.2, high = 0.3, rtf = 0.25, source = Source.Estimated)
        // Slow English neural voice, in use: offer the phone's voice. Fast French, not installed:
        // offer it.
        val got =
            BenchmarkSuggestions.build(
                estimate(slow, fast),
                null,
                { it == "voice" },
                { true },
                downloads + ("voice-fr" to 134_400_000L),
            )
        assertEquals(
            listOf(Suggest.SystemVoice("voice"), Suggest.Download("voice-fr", 134_400_000L, null)),
            got,
        )
        // Fast, installed but switched off: offer to switch it on.
        val off = BenchmarkSuggestions.build(estimate(fast), null, { true }, { false }, downloads)
        assertEquals(listOf(Suggest.NeuralVoice("voice-fr")), off)
    }

    @Test
    fun nothing_estimated_nothing_suggested() {
        assertEquals(
            emptyList<Suggest>(),
            BenchmarkSuggestions.build(null, null, { false }, { true }, downloads),
        )
    }
}
