package com.whisperbook.modular

import org.json.JSONArray
import org.json.JSONObject

/** What became of one ranker pack in a benchmark. */
internal enum class PackState {
    /** Ran to the end; before a run, [PackResult.seconds] is null: the pack is still to run. */
    Done,
    Failed,
    NotInstalled,
    /** Needs hardware this phone does not have, or an NPU not measured with the pack. */
    NotOnThisPhone,
}

internal data class PackResult(
    val module: String,
    val state: PackState,
    val seconds: Double? = null,
    /** The share of the CPU run's lines this pack attributed the same way; null for the CPU. */
    val agreement: Double? = null,
    val error: String? = null,
)

/**
 * One voice in the full benchmark: the bundled voice sample prepared with it through the real
 * preparation. [generationS] is the time its synthesis took, [audioS] the audio it made.
 */
internal data class VoiceResult(
    /** "voice", "voice-fr" or [Estimates.SYSTEM_VOICE]. */
    val module: String,
    val state: PackState,
    val generationS: Double? = null,
    val audioS: Double? = null,
    val error: String? = null,
) {
    /** Generation time over audio time; null unless it ran to the end. */
    val rtf: Double?
        get() =
            if (state == PackState.Done && generationS != null && audioS != null && audioS > 0)
                generationS / audioS
            else null

    fun json(): JSONObject =
        JSONObject()
            .put("module", module)
            .put("state", state.name)
            .put("generation_s", generationS ?: JSONObject.NULL)
            .put("audio_s", audioS ?: JSONObject.NULL)
            .put("error", error ?: JSONObject.NULL)

    companion object {
        fun parse(j: JSONObject) =
            VoiceResult(
                j.getString("module"),
                PackState.valueOf(j.getString("state")),
                if (j.isNull("generation_s")) null else j.getDouble("generation_s"),
                if (j.isNull("audio_s")) null else j.getDouble("audio_s"),
                if (j.isNull("error")) null else j.getString("error"),
            )
    }
}

internal data class BenchmarkResult(
    val results: List<PackResult>,
    val appVersion: String,
    val finishedAt: Long,
    /** The voices timed after the ranker packs; empty in a result from before 1.8.4. */
    val voices: List<VoiceResult> = emptyList(),
) {
    /** The voices measured, as rows the estimate's rows can be merged with. */
    fun voiceRows(): List<Estimate> =
        voices.mapNotNull { v ->
            v.rtf?.let { Estimate(v.module, low = it, high = it, rtf = it, source = Source.Measured) }
        }

    fun json(): JSONObject =
        JSONObject()
            .put("app_version", appVersion)
            .put("finished_at", finishedAt)
            .put(
                "results",
                JSONArray(
                    results.map {
                        JSONObject()
                            .put("module", it.module)
                            .put("state", it.state.name)
                            .put("seconds", it.seconds ?: JSONObject.NULL)
                            .put("agreement", it.agreement ?: JSONObject.NULL)
                            .put("error", it.error ?: JSONObject.NULL)
                    }
                ),
            )
            .put("voices", JSONArray(voices.map { it.json() }))

    companion object {
        fun parse(json: JSONObject): BenchmarkResult {
            val list = json.getJSONArray("results")
            return BenchmarkResult(
                (0 until list.length()).map {
                    val r = list.getJSONObject(it)
                    PackResult(
                        r.getString("module"),
                        PackState.valueOf(r.getString("state")),
                        if (r.isNull("seconds")) null else r.getDouble("seconds"),
                        if (r.isNull("agreement")) null else r.getDouble("agreement"),
                        if (r.isNull("error")) null else r.getString("error"),
                    )
                },
                json.getString("app_version"),
                json.getLong("finished_at"),
                json.optJSONArray("voices")?.let { v ->
                    (0 until v.length()).map { VoiceResult.parse(v.getJSONObject(it)) }
                } ?: emptyList(),
            )
        }
    }
}

/**
 * The benchmark's rules: which English speaker ranker packs run on this phone, which was fastest,
 * and how often each agreed with the CPU pack (design: rune `docs/plan/2026-11-25-benchmark-design.md`).
 */
internal object Benchmark {
    /** Pure permissive Core APK ranker order (CPU ONNX; GPU/NPU via optional QAIRT plugin). */
    val ORDER = listOf(CastRouting.RANKER)

    /**
     * One entry per pack in [ORDER]. The NPU pack runs only on a measured NPU, never on another
     * SoC, whose HTP its context binaries may not fit.
     */
    fun plan(socModel: String?, socMaker: String?, installed: (String) -> Boolean): List<PackResult> =
        ORDER.map { module ->
            val fits =
                when (module) {
                    CastRouting.RANKER_GPU -> CastRouting.gpuDevice(socMaker)
                    CastRouting.RANKER_NPU -> CastRouting.npuDevice(socModel)
                    else -> true
                }
            PackResult(
                module,
                when {
                    !fits -> PackState.NotOnThisPhone
                    !installed(module) -> PackState.NotInstalled
                    else -> PackState.Done
                },
            )
        }

    fun toRun(plan: List<PackResult>): List<String> =
        plan.filter { it.state == PackState.Done && it.seconds == null }.map { it.module }

    /** The share of [reference]'s lines with the same decision in [other]; null with none. */
    fun agreement(reference: Map<String, String>, other: Map<String, String>): Double? =
        if (reference.isEmpty()) null
        else reference.count { (span, decision) -> other[span] == decision }.toDouble() / reference.size

    /** The fastest pack that ran to the end; a tie goes to the earlier in [ORDER]. */
    fun recommend(results: List<PackResult>): String? =
        results
            .filter { it.state == PackState.Done && it.seconds != null }
            .minWithOrNull(
                compareBy<PackResult> { it.seconds }
                    .thenBy { ORDER.indexOf(it.module).takeIf { i -> i >= 0 } ?: Int.MAX_VALUE }
            )
            ?.module

    /**
     * The selection that makes [best] the pack new books use. `CastRouting.module` prefers the NPU,
     * then the GPU, then the CPU, so only the packs it would prefer to [best] are turned off; the
     * slower ones stay as they are, as fallbacks.
     */
    fun selectionFor(best: String): Map<String, Boolean> {
        val at = ORDER.indexOf(best)
        require(at >= 0) { "Not a ranker pack: $best" }
        return mapOf(best to true) + ORDER.drop(at + 1).associateWith { false }
    }
}
