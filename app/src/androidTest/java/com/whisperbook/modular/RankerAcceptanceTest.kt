package com.whisperbook.modular

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Cast's English speaker ranker in the app, on a device with the packs provisioned in
 * `files/model-provision/<module>/` (exact catalog filenames) and an English book in
 * `files/model-provision/book.txt`. Opt-in: `-e ranker_path npu|gpu|cpu`.
 *
 * The import (every chapter's segmentation and mentions, reconcile, the first chapter's
 * attribution) runs in the real `:import` worker. The remaining chapters then run one by one in
 * this process, timed, without voice preparation between them. The book's decisions, the
 * observations and the timings are written to `files/verification/ranker-<path>.json`.
 */
@RunWith(AndroidJUnit4::class)
class RankerAcceptanceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val provision = File(context.filesDir, "model-provision")
    private val path = InstrumentationRegistry.getArguments().getString("ranker_path")

    /**
     * A folder of exact files (`model-provision/<module>/`) goes through [ModelPacks.provision]; a
     * ZIP (`model-provision/<module>.zip`) through [ModelPacks.import], the code behind "Import
     * pack", without the system picker.
     */
    @Test
    fun provisionRankerPacks() {
        val packs = ModelPacks(context)
        for (module in listOf(CastRouting.RANKER, CastRouting.RANKER_NPU, CastRouting.RANKER_GPU)) {
            val directory = File(provision, module)
            if (directory.isDirectory) {
                packs.provision(module, directory)
                directory.deleteRecursively()
            }
            val zip = File(provision, "$module.zip")
            if (zip.isFile) {
                val started = System.nanoTime()
                packs.import(module, android.net.Uri.fromFile(zip))
                println(
                    "RANKER_ZIP $module imported in ${"%.1f".format((System.nanoTime() - started) / 1e9)} s"
                )
                zip.delete()
            }
            println("RANKER_PACK $module installed=${packs.installed(module)}")
        }
    }

    private fun vmHwmKb(): Long =
        File("/proc/self/status")
            .readLines()
            .firstOrNull { it.startsWith("VmHWM:") }
            ?.split(Regex("\\s+"))
            ?.getOrNull(1)
            ?.toLong() ?: -1

    @Test
    fun importAnEnglishBookUnderOnePath() {
        assumeTrue("Run with -e ranker_path npu|gpu|cpu", path in listOf("npu", "gpu", "cpu"))
        val book = File(provision, "book.txt")
        assumeTrue("Provide files/model-provision/book.txt", book.isFile)
        val packs = ModelPacks(context)
        val module =
            when (path) {
                "npu" -> CastRouting.RANKER_NPU
                "gpu" -> CastRouting.RANKER_GPU
                else -> CastRouting.RANKER
            }
        assertTrue("Provision $module first", packs.installed(module))
        if (path == "npu")
            assertTrue(
                "This device's SoC (${CastRouting.deviceSoc()}) is not a measured NPU device",
                CastRouting.npuDevice(CastRouting.deviceSoc()),
            )
        if (path == "gpu")
            assertTrue(
                "This device's SoC maker (${CastRouting.deviceSocManufacturer()}) is not Qualcomm",
                CastRouting.gpuDevice(CastRouting.deviceSocManufacturer()),
            )
        val selection = File(context.filesDir, "library/models/selection.json")
        val original = if (selection.exists()) selection.readBytes() else null
        val host = NativeComposition(context)
        try {
            for (m in CastRouting.MODULES) packs.select(m, m == module)
            val started = System.nanoTime()
            val imported = runBlocking {
                host.importOnWorker("ranker-$path.txt", book.readBytes(), "text/plain", "en")
            }
            val importSeconds = (System.nanoTime() - started) / 1e9
            val bookId = imported.getString("id")
            val profile = host.current()!!.getJSONObject("cast_profile")
            assertEquals(
                when (path) {
                    "npu" -> CastRouting.NPU_PROFILE
                    "gpu" -> CastRouting.GPU_PROFILE
                    else -> "en-speaker-ranker-v1"
                },
                profile.getString("profile_id"),
            )
            // The import worker set this for itself; the remaining chapters run in this process.
            android.system.Os.setenv(
                "ADSP_LIBRARY_PATH",
                CastRouting.adspLibraryPath(context.applicationInfo.nativeLibraryDir),
                true,
            )
            val chapters = JSONArray()
            while (true) {
                val attempt = UUID.randomUUID().toString()
                host.beginImportAttempt(attempt)
                val t = System.nanoTime()
                val more = host.preparePendingChapter(bookId, attempt)
                if (!more) break
                chapters.put((System.nanoTime() - t) / 1e6)
            }
            val saved = host.current()!!
            val decisions = JSONObject()
            val observations = JSONArray()
            // Candidate ids derive from the book's digest, which names the import: compare labels.
            val candidates =
                JSONObject(
                    File(
                            host.store,
                            "objects/${saved.getJSONObject("candidates").getString("sha256")}",
                        )
                        .readText()
                )
            val labels =
                ReaderLibrary.objects(candidates.getJSONArray("candidates")).associate {
                    val names = it.getJSONArray("labels")
                    it.getString("candidate_id") to
                        (0 until names.length()).joinToString(" / ") { k -> names.getString(k) }
                }
            for (plan in ReaderLibrary.objects(saved.getJSONArray("chapter_plans"))) {
                val ref = plan.getJSONObject("attribution")
                val attribution =
                    JSONObject(File(host.store, "objects/${ref.getString("sha256")}").readText())
                for (d in ReaderLibrary.objects(attribution.getJSONArray("decisions"))) decisions
                    .put(
                        d.getString("span_id"),
                        JSONArray()
                            .put(d.getString("speaker_kind"))
                            .put(labels[d.optString("candidate_id")] ?: ""),
                    )
            }
            val result =
                JSONObject()
                    .put("path", path)
                    .put("profile_id", profile.getString("profile_id"))
                    .put("soc", CastRouting.deviceSoc())
                    .put("book_id", bookId)
                    .put("reading_ref", saved.getJSONObject("reading_ref"))
                    .put("import_seconds", importSeconds)
                    .put("later_chapter_ms", chapters)
                    .put("test_process_vmhwm_kb", vmHwmKb())
                    .put("plans", saved.getJSONArray("chapter_plans").length())
                    .put("decisions", decisions)
                    .put("observations", observations)
            val out = File(context.filesDir, "verification/ranker-$path.json")
            out.parentFile?.mkdirs()
            out.writeText(result.toString())
            println(
                "RANKER_RESULT path=$path profile=${profile.getString("profile_id")} import_s=${"%.1f".format(importSeconds)} " +
                    "later_chapters=${chapters.length()} later_ms=${(0 until chapters.length()).sumOf { chapters.getDouble(it) }.toLong()} " +
                    "decisions=${decisions.length()} vmhwm_kb=${vmHwmKb()}"
            )
        } finally {
            if (original != null) selection.writeBytes(original) else selection.delete()
        }
    }
}
