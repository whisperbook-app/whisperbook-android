package com.whisperbook.modular

import android.content.Context
import android.net.TrafficStats
import android.os.Process
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.whisperbook.modular.CastRouting.RANKER
import com.whisperbook.modular.CastRouting.RANKER_GPU
import com.whisperbook.modular.CastRouting.RANKER_NPU
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The quick estimate on a device: probes in the `:import` worker, the system voice timed, and
 * nothing in the library changed. Needs the probe files in the APK (`scripts/install-probes.sh`).
 */
@RunWith(AndroidJUnit4::class)
class QuickEstimateAcceptanceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val host = NativeComposition(context)
    private val preparation = File(host.home, "preparation.json")
    private var savedPreparation: ByteArray? = null

    @Before
    fun setUp() {
        assumeTrue(
            "Install the probes first: scripts/install-probes.sh",
            ProbeFiles.bundled(context),
        )
        File(context.filesDir, "benchmark/estimate.json").delete()
        savedPreparation = if (preparation.exists()) preparation.readBytes() else null
    }

    @After
    fun tearDown() {
        savedPreparation?.let { preparation.writeBytes(it) } ?: preparation.delete()
    }

    private fun run(estimate: QuickEstimate = QuickEstimate(host)) = runBlocking { estimate.run() }

    /** Every file under the library's home, with its length and last change. */
    private fun library(): Map<String, Pair<Long, Long>> =
        host.home
            .walkTopDown()
            .filter { it.isFile }
            .associate { it.relativeTo(host.home).path to (it.length() to it.lastModified()) }

    @Test
    fun quick_estimate_changes_nothing() {
        val before = library()
        val open = host.currentBookId()
        val openedAt = host.current()?.optLong("opened_at")
        val sent = TrafficStats.getUidTxBytes(Process.myUid())
        val result = run()
        assertEquals("the library's files", before, library())
        assertEquals(open, host.currentBookId())
        assertEquals(openedAt, host.current()?.optLong("opened_at"))
        if (sent != TrafficStats.UNSUPPORTED.toLong())
            assertTrue("nothing sent", TrafficStats.getUidTxBytes(Process.myUid()) - sent < 1024)
        assertFalse(File(context.filesDir, ProbeFiles.MARKER).exists())
        assertTrue(result.rows.isNotEmpty())
    }

    @Test
    fun every_path_has_a_row_and_the_probe_time_is_kept() {
        val result = run()
        val rows = result.rows.associateBy { it.module }
        assertEquals(
            setOf(RANKER, RANKER_GPU, RANKER_NPU, "voice", "voice-fr", Estimates.SYSTEM_VOICE),
            rows.keys,
        )
        assertTrue(result.probeMs.toString(), result.probeMs.getValue("cpu") > 0)
        val table = Calibration.load(context)
        if (!table.calibrated) {
            assertEquals(Source.NotCalibrated, rows.getValue(RANKER).source)
            assertEquals(Source.NotCalibrated, rows.getValue("voice").source)
        }
        if (!CastRouting.gpuDevice(CastRouting.deviceSocManufacturer()))
            assertEquals(Source.NotOnThisPhone, rows.getValue(RANKER_GPU).source)
        if (!CastRouting.npuDevice(CastRouting.deviceSoc()))
            assertEquals(Source.NoModel, rows.getValue(RANKER_NPU).source)
        assertEquals(table.version, result.calibrationVersion)
    }

    @Test
    fun system_voice_is_measured() {
        val row = run().rows.single { it.module == Estimates.SYSTEM_VOICE }
        assertEquals(row.toString(), Source.Measured, row.source)
        assertTrue(row.rtf!! > 0)
        assertTrue(row.note.orEmpty().contains("en"))
    }

    @Test
    fun estimate_is_saved_and_reloaded() {
        val estimate = QuickEstimate(host)
        val result = runBlocking { estimate.run() }
        assertEquals(result, estimate.last())
        assertFalse(Estimates.stale(result, Calibration.load(context)))
    }

    @Test
    fun refuses_while_preparing() {
        preparation.writeText(JSONObject().put("state", "preparing").toString())
        try {
            run()
            fail("A quick estimate started during a preparation.")
        } catch (e: IllegalStateException) {
            assertEquals("Wait for the current preparation to finish.", e.message)
        }
        assertFalse(File(context.filesDir, "benchmark/estimate.json").exists())
    }

    @Test
    fun probe_crash_is_recorded() {
        val crashing =
            QuickEstimate(
                host,
                probe = { requests ->
                    host.probeOnWorker(
                        requests.mapIndexed { i, r ->
                            if (i == 0) JSONObject(r.toString()).put("debug_abort", true) else r
                        }
                    )
                },
            )
        val rows = runBlocking { crashing.run() }.rows.associateBy { it.module }
        assertEquals(Source.Failed, rows.getValue(RANKER).source)
        assertEquals("Stopped unexpectedly", rows.getValue(RANKER).note)
        assertEquals(Source.Failed, rows.getValue("voice").source)
        // What does not need the probe still shows.
        assertEquals(Source.Measured, rows.getValue(Estimates.SYSTEM_VOICE).source)
        assertFalse(File(context.filesDir, ProbeFiles.MARKER).exists())
    }

    @Test
    fun recovery_clears_a_run_the_screen_did_not_live_to_finish() {
        val marker = File(context.filesDir, ProbeFiles.MARKER)
        val left = File(context.filesDir, "${ProbeFiles.RUNS}/00000000-0000-0000-0000-000000000000")
        left.mkdirs()
        File(left, "request.json").writeText("[]")
        marker.writeText("{}")
        assertTrue(QuickEstimate.recover(context))
        assertFalse(marker.exists())
        assertFalse(left.exists())
        assertFalse(QuickEstimate.recover(context))
    }
}
