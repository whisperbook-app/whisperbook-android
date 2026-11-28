package com.whisperbook.modular

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject

/**
 * The quick estimate (benchmark part 2, rune `docs/plan/2026-11-27-quick-estimate-design.md`): in
 * seconds, with no download and no book imported, an estimate per ranker pack and per voice on this
 * phone.
 * - The CPU probe and, on a phone whose GPU the GPU pack can use, the GPU probe, timed by Cast in
 *   the `:import` worker ([probeOnWorker]).
 * - The system voice, really timed: three sentences per language the phone's engine speaks.
 * - [Estimates] turns the times into rows with the bundled [Calibration], kept in
 *   `files/benchmark/estimate.json`.
 *
 * It reads and writes nothing in the library: no book, open book, pack selection or setting
 * changes.
 */
internal class QuickEstimate(
    private val host: NativeComposition,
    /** Runs probe requests in the worker. A seam for tests. */
    private val probe: suspend (List<JSONObject>) -> List<JSONObject> = { host.probeOnWorker(it) },
) {
    private val context = host.context
    private val file = File(context.filesDir, "benchmark/estimate.json")

    fun last(): EstimateResult? =
        runCatching { EstimateResult.parse(JSONObject(file.readText())) }.getOrNull()

    /** Why a run cannot start now, or null: the benchmark's rules. */
    fun busyReason(playing: Boolean): String? =
        when {
            playing -> "Pause listening first."
            host.workersRunning() -> "Wait for the current preparation to finish."
            else -> null
        }

    suspend fun run(playing: Boolean = false, onProgress: (Step) -> Unit = {}): EstimateResult {
        busyReason(playing)?.let { error(it) }
        check(active.compareAndSet(false, true)) { "An estimate is already running." }
        try {
            return withContext(Dispatchers.IO) { runLocked(onProgress) }
        } finally {
            active.set(false)
        }
    }

    private suspend fun runLocked(onProgress: (Step) -> Unit): EstimateResult {
        val table = Calibration.load(context)
        val soc = CastRouting.deviceSoc()
        val gpuFits = CastRouting.gpuDevice(CastRouting.deviceSocManufacturer())
        val files = if (ProbeFiles.bundled(context)) ProbeFiles.install(context) else emptyMap()
        val requests = buildMap {
            files["cpu"]?.let { put("cpu", ProbeRequests.cpu(it)) }
            if (gpuFits)
                files["gpu"]?.let {
                    put("gpu", ProbeRequests.gpu(it, context.applicationInfo.nativeLibraryDir))
                }
        }
        onProgress(Step.Probes)
        val answers =
            if (requests.isEmpty()) emptyMap()
            else requests.keys.zip(probe(requests.values.toList())).toMap()
        val probeMs =
            answers
                .filterValues { it.optBoolean("ok") }
                .mapValues { it.value.getDouble("median_ms") }
        fun failure(path: String): String =
            answers[path]?.optJSONObject("error")?.optString("message")?.takeIf { it.isNotEmpty() }
                ?: "The probes are not in this build."
        fun noted(e: Estimate, path: String) =
            if (e.source == Source.Failed) e.copy(note = failure(path)) else e
        val cpu = probeMs["cpu"]
        val rows = buildList {
            add(noted(Estimates.ranker(CastRouting.RANKER, cpu, soc, table), "cpu"))
            add(
                if (gpuFits)
                    noted(
                        Estimates.ranker(CastRouting.RANKER_GPU, probeMs["gpu"], soc, table),
                        "gpu",
                    )
                else Estimate(CastRouting.RANKER_GPU, source = Source.NotOnThisPhone)
            )
            add(Estimates.ranker(CastRouting.RANKER_NPU, null, soc, table))
            for (voice in listOf("voice", "voice-fr")) add(
                noted(Estimates.voice(voice, cpu, table), "cpu")
            )
            onProgress(Step.SystemVoice)
            add(systemVoice())
        }
        val result =
            EstimateResult(
                rows,
                BuildConfig.VERSION_NAME,
                table.version,
                ProbeFiles.manifest(context).getInt("version"),
                System.currentTimeMillis(),
                probeMs,
            )
        NativeComposition.atomic(file, result.json().toString().toByteArray())
        return result
    }

    /**
     * The phone's own engine on [SENTENCES]: the time to write each recording over its length,
     * summed over the languages it can speak offline. The recordings are deleted.
     */
    private suspend fun systemVoice(): Estimate {
        val sentences =
            JSONObject(context.assets.open(SENTENCES).use { it.readBytes().decodeToString() })
        val dir = File(context.cacheDir, "benchmark-voice").apply { mkdirs() }
        return try {
            val engine = engine()
            try {
                var generation = 0.0
                var audio = 0.0
                val spoken = mutableListOf<String>()
                for (language in listOf("en", "fr")) {
                    val locale = Locale.forLanguageTag(language)
                    if (engine.isLanguageAvailable(locale) < TextToSpeech.LANG_AVAILABLE) continue
                    if (engine.setLanguage(locale) < TextToSpeech.LANG_AVAILABLE) continue
                    val list: JSONArray = sentences.getJSONArray(language)
                    val out = File(dir, "take.wav")
                    // The first take warms the engine for this language and is not counted.
                    synthesize(engine, list.getString(0), out)
                    for (i in 0 until list.length()) {
                        val started = System.nanoTime()
                        synthesize(engine, list.getString(i), out)
                        generation += (System.nanoTime() - started) / 1e9
                        audio += Wav.seconds(out.readBytes()) ?: error("The engine wrote no WAV.")
                    }
                    spoken += language
                }
                if (spoken.isEmpty() || audio <= 0.0)
                    Estimate(
                        Estimates.SYSTEM_VOICE,
                        source = Source.Failed,
                        note = "The phone's voice speaks neither English nor French offline.",
                    )
                else
                    Estimates.systemVoice(generation, audio)
                        .copy(
                            note =
                                "${spoken.joinToString(", ")}: %.2f s for %.1f s of audio"
                                    .format(Locale.ROOT, generation, audio)
                        )
            } finally {
                engine.shutdown()
            }
        } catch (e: Exception) {
            Estimate(
                Estimates.SYSTEM_VOICE,
                source = Source.Failed,
                note = e.message ?: e.toString(),
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    private suspend fun engine(): TextToSpeech =
        withTimeout(15_000) {
            withContext(Dispatchers.Main) {
                suspendCancellableCoroutine { continuation ->
                    var created: TextToSpeech? = null
                    created =
                        TextToSpeech(context) { status ->
                            if (status == TextToSpeech.SUCCESS) continuation.resume(created!!)
                            else
                                continuation.resumeWithException(
                                    IllegalStateException("The phone's voice could not start.")
                                )
                        }
                }
            }
        }

    private suspend fun synthesize(engine: TextToSpeech, text: String, file: File) =
        withTimeout(60_000) {
            suspendCancellableCoroutine<Unit> { continuation ->
                val id = UUID.randomUUID().toString()
                engine.setOnUtteranceProgressListener(
                    object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {}

                        override fun onDone(utteranceId: String?) {
                            if (utteranceId == id && continuation.isActive)
                                continuation.resume(Unit)
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) = onError(utteranceId, -1)

                        override fun onError(utteranceId: String?, errorCode: Int) {
                            if (utteranceId == id && continuation.isActive)
                                continuation.resumeWithException(
                                    IllegalStateException("The phone's voice failed ($errorCode).")
                                )
                        }
                    }
                )
                continuation.invokeOnCancellation { engine.stop() }
                val params =
                    Bundle().apply {
                        putString(TextToSpeech.Engine.KEY_FEATURE_NETWORK_SYNTHESIS, "false")
                    }
                if (engine.synthesizeToFile(text, params, file, id) != TextToSpeech.SUCCESS)
                    continuation.resumeWithException(
                        IllegalStateException("The phone's voice refused a sentence.")
                    )
            }
        }

    /** What the estimate is doing, for the screen. */
    enum class Step {
        Probes,
        SystemVoice,
    }

    companion object {
        const val SENTENCES = "benchmark/voice-sentences.json"
        private val active = AtomicBoolean(false)

        private fun importWorkerAlive(context: Context) =
            context
                .getSystemService(android.app.ActivityManager::class.java)
                .runningAppProcesses
                .orEmpty()
                .any { it.processName == "${context.packageName}:import" }

        /**
         * Clears what an estimate cut short by the screen's process left: its marker and run
         * folders. Nothing in the library was changed, so there is nothing to put back. True when
         * something was cleared.
         */
        fun recover(context: Context): Boolean {
            if (active.get() || importWorkerAlive(context)) return false
            val marker = File(context.filesDir, ProbeFiles.MARKER)
            val runs = File(context.filesDir, ProbeFiles.RUNS)
            val left = marker.exists() || runs.list().orEmpty().isNotEmpty()
            marker.delete()
            runs.deleteRecursively()
            return left
        }
    }
}
