package com.whisperbook.modular

import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.Process
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * Times the quick estimate's probes (Cast's `wb_cast_probe`) in the `:import` process, so that a
 * native crash on a GPU the app has never been measured on cannot take the screen down (benchmark
 * part 2, rune `docs/plan/2026-11-27-quick-estimate-design.md`).
 *
 * Started by [probeOnWorker] with a run id. Reads `files/benchmark/probe-runs/<id>/request.json` (a
 * JSON array of probe requests), writes `answers.json` after each probe, so a crash leaves the
 * finished ones, then ends its process: ONNX Runtime's static teardown is not run, and the memory
 * the probes took goes with the process.
 */
class ProbeService : Service() {
    private var started = false

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (started) return START_NOT_STICKY
        val id = intent?.getStringExtra("id")
        if (id == null || !id.matches(Regex("[a-f0-9-]{36}"))) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        started = true
        val dir = File(filesDir, "${ProbeFiles.RUNS}/$id")
        Thread({ run(dir) }, "whisperbook-probe").start()
        return START_NOT_STICKY
    }

    private fun run(dir: File) {
        val answers = JSONArray()
        fun write(done: Boolean) =
            NativeComposition.atomic(
                File(dir, "answers.json"),
                JSONObject().put("done", done).put("answers", answers).toString().toByteArray(),
            )
        try {
            val requests = JSONArray(File(dir, "request.json").readText())
            write(false)
            for (i in 0 until requests.length()) {
                val request = requests.getJSONObject(i)
                // A crash on purpose, for the recovery test; never in a release build.
                if (BuildConfig.DEBUG && request.optBoolean("debug_abort"))
                    Process.killProcess(Process.myPid())
                request.remove("debug_abort")
                val answer = JSONObject(NativeBridge.probe(request.toString()))
                answer.put("pid", Process.myPid())
                if (Build.VERSION.SDK_INT >= 28)
                    answer.put("process", android.app.Application.getProcessName())
                answers.put(answer)
                write(false)
            }
        } catch (e: Exception) {
            answers.put(
                JSONObject()
                    .put("ok", false)
                    .put(
                        "error",
                        JSONObject()
                            .put("code", "internal")
                            .put("message", e.message ?: e.toString()),
                    )
            )
        } finally {
            runCatching { write(true) }
            stopSelf()
            Process.killProcess(Process.myPid())
        }
    }
}
