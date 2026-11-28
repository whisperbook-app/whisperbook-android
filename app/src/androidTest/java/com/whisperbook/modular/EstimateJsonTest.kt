package com.whisperbook.modular

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.whisperbook.modular.CastRouting.RANKER
import com.whisperbook.modular.CastRouting.RANKER_GPU
import com.whisperbook.modular.CastRouting.RANKER_NPU
import com.whisperbook.modular.Source.Estimated
import com.whisperbook.modular.Source.Failed
import com.whisperbook.modular.Source.NotCalibrated
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The quick estimate's JSON, on a device: the JVM tests have no `org.json` (`EstimateTest` has the
 * rules).
 */
@RunWith(AndroidJUnit4::class)
class EstimateJsonTest {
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

    @Test
    fun calibration_parses() {
        val json =
            JSONObject(
                """{"version":3,"probe_version":1,"calibrated":true,
                "paths":{"cast-ranker":{"SM8735":0.2,"SDM845":0.3},"cast-ranker-gpu":{"SDM845":1.2},
                "voice":{"SM8735":0.01,"SDM845":0.014}},"npu_measured":{"SM8735":4.6}}"""
            )
        assertEquals(table, Calibration.parse(json))
    }

    @Test
    fun estimate_round_trips() {
        val result =
            EstimateResult(
                listOf(
                    Estimates.ranker(RANKER, 40.0, "SM8735", table),
                    Estimates.ranker(RANKER_NPU, null, "SM8735", table),
                    Estimates.voice("voice", 40.0, table),
                    Estimates.systemVoice(1.5, 10.0),
                    Estimate(RANKER_GPU, source = Failed, note = "Stopped unexpectedly"),
                ),
                "1.8.1",
                3,
                1,
                1_700_000_000_000L,
                mapOf("cpu" to 37.8, "gpu" to 12.5),
            )
        assertEquals(result, EstimateResult.parse(result.json()))
    }

    @Test
    fun the_bundled_calibration_is_the_a024s() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val table = Calibration.load(context)
        assertTrue(table.calibrated)
        assertEquals(2, table.version)
        assertEquals(ProbeFiles.manifest(context).getInt("version"), table.probeVersion)
        assertEquals(setOf(RANKER, RANKER_GPU, "voice"), table.paths.keys)
        assertEquals(4.3, table.npuMeasured.getValue("SM8735"), 1e-9)
        // The A024's round 2: CPU probe 122.76 ms, full benchmark 8.85 s.
        val cpu = Estimates.ranker(RANKER, 122.76, "SM8735", table)
        assertEquals(Estimated, cpu.source)
        assertEquals(8.85, cpu.seconds!!, 0.1)
        // No ratio for the French voices yet.
        assertEquals(NotCalibrated, Estimates.voice("voice-fr", 122.76, table).source)
    }
}
