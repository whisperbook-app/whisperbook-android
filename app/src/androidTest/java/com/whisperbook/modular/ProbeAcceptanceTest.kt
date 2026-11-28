package com.whisperbook.modular

import android.content.Context
import android.os.Process
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The quick estimate's probes (Cast's `wb_cast_probe`) in the `:import` worker. Needs the probe
 * files in the APK: `scripts/install-probes.sh` before building.
 */
@RunWith(AndroidJUnit4::class)
class ProbeAcceptanceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val host = NativeComposition(context)

    @Before
    fun setUp() {
        assumeTrue(
            "Install the probes first: scripts/install-probes.sh",
            ProbeFiles.bundled(context),
        )
        File(context.filesDir, "benchmark/probe").deleteRecursively()
        File(context.filesDir, "benchmark/probe-runs").deleteRecursively()
        File(context.filesDir, ProbeFiles.MARKER).delete()
    }

    private fun installed() = ProbeFiles.install(context)

    private fun probe(vararg requests: JSONObject) =
        runBlocking { host.probeOnWorker(requests.toList()) }
            .onEach { android.util.Log.i("ProbeAcceptanceTest", it.toString()) }

    private fun importWorkerAlive() =
        context
            .getSystemService(android.app.ActivityManager::class.java)
            .runningAppProcesses
            .orEmpty()
            .any { it.processName == "${context.packageName}:import" }

    private fun assertLeftNothing() {
        assertFalse("the run marker is gone", File(context.filesDir, ProbeFiles.MARKER).exists())
        assertEquals(
            emptyList<String>(),
            File(context.filesDir, "benchmark/probe-runs").list().orEmpty().toList(),
        )
        assertFalse("the worker has exited", importWorkerAlive())
    }

    @Test
    fun cpu_probe_runs_in_the_import_process() {
        val (answer) = probe(ProbeRequests.cpu(installed().getValue("cpu")))
        assertTrue(answer.toString(), answer.getBoolean("ok"))
        assertEquals("cpu", answer.getString("path"))
        assertEquals(ProbeRequests.RUNS, answer.getJSONArray("runs_ms").length())
        assertTrue(answer.getDouble("median_ms") > 0)
        assertNotEquals(Process.myPid(), answer.getInt("pid"))
        assertEquals("${context.packageName}:import", answer.getString("process"))
        assertLeftNothing()
    }

    @Test
    fun a_refused_request_comes_back_as_its_error() {
        val bad = ProbeRequests.cpu(installed().getValue("cpu")).put("graph", "probe-cpu.onnx")
        val (answer) = probe(bad)
        assertFalse(answer.getBoolean("ok"))
        assertEquals("invalid_request", answer.getJSONObject("error").getString("code"))
        assertLeftNothing()
    }

    @Test
    fun probe_crash_is_recorded() {
        val cpu = ProbeRequests.cpu(installed().getValue("cpu"))
        val answers = probe(JSONObject(cpu.toString()).put("debug_abort", true), cpu)
        assertEquals(2, answers.size)
        for (a in answers) {
            assertFalse(a.toString(), a.getBoolean("ok"))
            assertEquals("crashed", a.getJSONObject("error").getString("code"))
        }
        assertLeftNothing()
        // The next run starts afresh.
        val (again) = probe(cpu)
        assertTrue(again.toString(), again.getBoolean("ok"))
    }

    @Test
    fun gpu_probe_off_an_adreno_fails_in_the_worker() {
        val gpu = installed()["gpu"]
        assumeTrue("The GPU probe is not bundled", gpu != null)
        val (answer) = probe(ProbeRequests.gpu(gpu!!, context.applicationInfo.nativeLibraryDir))
        // The emulator has no Adreno: QNN refuses or the worker dies; the test's process does
        // neither.
        assertFalse(answer.toString(), answer.getBoolean("ok"))
        assertTrue(answer.getJSONObject("error").getString("code").isNotEmpty())
        assertLeftNothing()
    }

    @Test
    fun probe_files_are_installed_and_checked() {
        val files = installed()
        val cpu = files.getValue("cpu")
        assertEquals(ProbeFiles.probes(context).getValue("cpu").sha256, ProbeFiles.sha256(cpu))
        cpu.writeBytes(ByteArray(cpu.length().toInt()))
        val again = installed().getValue("cpu")
        assertEquals(ProbeFiles.probes(context).getValue("cpu").sha256, ProbeFiles.sha256(again))
    }
}
