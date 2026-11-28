package com.whisperbook.modular

import android.content.Context
import java.io.File
import java.security.MessageDigest
import org.json.JSONObject

/**
 * The quick estimate's probe files: bundled under `assets/benchmark/probe/` (not in git; put there
 * by `scripts/install-probes.sh`), named and pinned by `assets/benchmark/probe.json`. Cast opens
 * them by absolute path, so they are copied into `files/benchmark/probe/` and checked by SHA-256
 * there. Cast pins the same bytes and refuses any other file.
 */
internal object ProbeFiles {
    const val MANIFEST = "benchmark/probe.json"
    const val RUNS = "benchmark/probe-runs"
    /** Written while probes run, so a run cut short is known at the next launch. */
    const val MARKER = "benchmark/estimate-running.json"

    data class Probe(val name: String, val sha256: String, val bytes: Long)

    fun manifest(context: Context): JSONObject =
        JSONObject(context.assets.open(MANIFEST).use { it.readBytes().decodeToString() })

    /** The probes the manifest names, by path ("cpu", "gpu"). */
    fun probes(context: Context): Map<String, Probe> {
        val files = manifest(context).getJSONObject("files")
        return files.keys().asSequence().associateWith {
            val f = files.getJSONObject(it)
            Probe(f.getString("name"), f.getString("sha256"), f.getLong("bytes"))
        }
    }

    fun seed(context: Context): Long = manifest(context).getLong("seed")

    private fun asset(probe: Probe) = "benchmark/probe/${probe.name}"

    private fun present(context: Context, probe: Probe) =
        runCatching { context.assets.open(asset(probe)).close() }.isSuccess

    /** Whether every probe the manifest names is in this APK. */
    fun bundled(context: Context): Boolean = probes(context).values.all { present(context, it) }

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(256 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun matches(file: File, probe: Probe) =
        file.isFile && file.length() == probe.bytes && sha256(file) == probe.sha256

    /**
     * The bundled probes as checked files under `files/benchmark/probe/`, copied again when missing
     * or changed. A probe that is not in the APK is left out; one whose bytes differ from the
     * manifest is an error.
     */
    fun install(context: Context): Map<String, File> {
        val dir = File(context.filesDir, "benchmark/probe").apply { mkdirs() }
        return probes(context)
            .filterValues { present(context, it) }
            .mapValues { (_, probe) ->
                val file = File(dir, probe.name)
                if (!matches(file, probe)) {
                    val temp = File(dir, ".${probe.name}.tmp")
                    context.assets.open(asset(probe)).use { input ->
                        temp.outputStream().use { input.copyTo(it) }
                    }
                    check(matches(temp, probe)) {
                        temp.delete()
                        "The bundled ${probe.name} is not the one the manifest pins."
                    }
                    check(temp.renameTo(file)) { "Could not install ${probe.name}." }
                }
                file
            }
    }
}

/** Requests for Cast's `wb_cast_probe`, as the quick estimate sends them. */
internal object ProbeRequests {
    const val WARMUPS = 2
    const val RUNS = 5
    const val SEED = 20261127L

    fun cpu(graph: File, seed: Long = SEED): JSONObject =
        JSONObject()
            .put("path", "cpu")
            .put("graph", graph.absolutePath)
            .put("seed", seed)
            .put("warmups", WARMUPS)
            .put("runs", RUNS)

    /**
     * QAIRT's two GPU libraries are the app's own, in [nativeLibraryDir]; kernels are built each
     * time.
     */
    fun gpu(graph: File, nativeLibraryDir: String, seed: Long = SEED): JSONObject =
        JSONObject()
            .put("path", "gpu")
            .put("graph", graph.absolutePath)
            .put("seed", seed)
            .put("warmups", WARMUPS)
            .put("runs", RUNS)
            .put(
                "gpu",
                JSONObject()
                    .put("qnn_gpu", File(nativeLibraryDir, "libQnnGpu.so").absolutePath)
                    .put("qnn_system", File(nativeLibraryDir, "libQnnSystem.so").absolutePath),
            )
}
