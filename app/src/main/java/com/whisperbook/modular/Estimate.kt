package com.whisperbook.modular

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * The quick estimate's rules (benchmark part 2, rune
 * `docs/plan/2026-11-27-quick-estimate-design.md`): a probe's time on this phone, scaled by the
 * calibration table, estimates what the full benchmark would measure. Pure, so it is tested on the
 * JVM.
 *
 * Units: a ranker pack's seconds are the full benchmark's (the bundled sample imported with that
 * pack); a voice's figure is its real-time factor, generation time over audio time.
 */
internal enum class Source {
    Estimated,
    Measured,
    /** The NPU on a SoC without a model built for it. */
    NoModel,
    /** No ratio for this path in the calibration table, or the table is a placeholder. */
    NotCalibrated,
    /** Needs hardware this phone does not have. */
    NotOnThisPhone,
    Failed,
}

internal data class Estimate(
    val module: String,
    val seconds: Double? = null,
    val low: Double? = null,
    val high: Double? = null,
    val rtf: Double? = null,
    val source: Source,
    val note: String? = null,
) {
    /**
     * The figure this row is about: seconds for a ranker pack, the real-time factor for a voice.
     */
    val value: Double?
        get() = seconds ?: rtf

    fun json(): JSONObject =
        JSONObject()
            .put("module", module)
            .put("seconds", seconds ?: JSONObject.NULL)
            .put("low", low ?: JSONObject.NULL)
            .put("high", high ?: JSONObject.NULL)
            .put("rtf", rtf ?: JSONObject.NULL)
            .put("source", source.name)
            .put("note", note ?: JSONObject.NULL)

    companion object {
        private fun JSONObject.double(key: String) = if (isNull(key)) null else getDouble(key)

        fun parse(j: JSONObject) =
            Estimate(
                j.getString("module"),
                j.double("seconds"),
                j.double("low"),
                j.double("high"),
                j.double("rtf"),
                Source.valueOf(j.getString("source")),
                if (j.isNull("note")) null else j.getString("note"),
            )
    }
}

/**
 * `assets/benchmark/calibration.json`: per path (a ranker pack's module, or a voice pack's), the
 * ratio full figure / probe milliseconds measured on each reference phone, keyed by its SoC; and
 * the NPU pack's measured seconds per SoC it has a model for.
 */
internal data class Calibration(
    val version: Int,
    /** The probes the ratios were measured with (`assets/benchmark/probe.json`'s version). */
    val probeVersion: Int,
    /** False while the ratios are placeholders: then no path gives a number. */
    val calibrated: Boolean,
    val paths: Map<String, Map<String, Double>>,
    val npuMeasured: Map<String, Double>,
) {
    companion object {
        const val ASSET = "benchmark/calibration.json"

        private fun JSONObject.doubles(): Map<String, Double> =
            keys().asSequence().associateWith { getDouble(it) }

        fun parse(j: JSONObject): Calibration {
            val paths = j.optJSONObject("paths") ?: JSONObject()
            return Calibration(
                j.getInt("version"),
                j.getInt("probe_version"),
                j.optBoolean("calibrated", false),
                paths.keys().asSequence().associateWith { paths.getJSONObject(it).doubles() },
                (j.optJSONObject("npu_measured") ?: JSONObject()).doubles(),
            )
        }

        fun load(context: Context): Calibration =
            parse(JSONObject(context.assets.open(ASSET).use { it.readBytes().decodeToString() }))
    }
}

internal data class RankerSuggestion(
    val module: String,
    /** The pack that is about as fast, when the suggestion is the smaller download of the two. */
    val aboutTheSameAs: String?,
)

internal enum class VoiceAdvice {
    /** Fast enough to keep well ahead of listening. */
    Neural,
    /** Keeps up, but a chapter may need to prepare before it is heard. */
    NeuralPrepareAhead,
    /** Slower than listening: the system voice. */
    SystemVoice,
    Unknown,
}

/** A quick estimate as `files/benchmark/estimate.json` keeps it. */
internal data class EstimateResult(
    val rows: List<Estimate>,
    val appVersion: String,
    val calibrationVersion: Int,
    val probeVersion: Int,
    val finishedAt: Long,
    /**
     * Each probe's median milliseconds by path ("cpu", "gpu"), kept even when the table has no
     * ratio for it: they are what calibration and the request email need.
     */
    val probeMs: Map<String, Double> = emptyMap(),
) {
    fun json(): JSONObject =
        JSONObject()
            .put("rows", JSONArray(rows.map { it.json() }))
            .put("app_version", appVersion)
            .put("calibration_version", calibrationVersion)
            .put("probe_version", probeVersion)
            .put("finished_at", finishedAt)
            .put("probe_ms", JSONObject(probeMs as Map<*, *>))

    companion object {
        fun parse(j: JSONObject): EstimateResult {
            val rows = j.getJSONArray("rows")
            return EstimateResult(
                (0 until rows.length()).map { Estimate.parse(rows.getJSONObject(it)) },
                j.getString("app_version"),
                j.getInt("calibration_version"),
                j.getInt("probe_version"),
                j.getLong("finished_at"),
                (j.optJSONObject("probe_ms") ?: JSONObject()).let { p ->
                    p.keys().asSequence().associateWith { p.getDouble(it) }
                },
            )
        }
    }
}

internal object Estimates {
    /** The row of the phone's own text-to-speech engine. */
    const val SYSTEM_VOICE = "system-voice"
    /** How far the range reaches beyond the reference phones' lowest and highest ratios. */
    const val LOW = 0.85
    const val HIGH = 1.15
    const val NEURAL_MAX = 0.5
    const val KEEPS_UP_MAX = 1.0

    /**
     * probe × mean ratio, within probe × [LOW × lowest ratio, HIGH × highest]; null without ratios.
     */
    private fun scaled(
        module: String,
        probeMs: Double?,
        table: Calibration,
    ): Triple<Double, Double, Double>? {
        val ratios = table.paths[module]?.values.orEmpty()
        if (!table.calibrated || ratios.isEmpty() || probeMs == null) return null
        return Triple(
            probeMs * ratios.average(),
            probeMs * LOW * ratios.min(),
            probeMs * HIGH * ratios.max(),
        )
    }

    private fun unscaled(module: String, probeMs: Double?, table: Calibration): Estimate? =
        when {
            probeMs == null -> Estimate(module, source = Source.Failed)
            scaled(module, probeMs, table) == null ->
                Estimate(module, source = Source.NotCalibrated)
            else -> null
        }

    /**
     * A ranker pack's seconds on the benchmark sample. The NPU pack has no probe: on a SoC with a
     * model its figure is the one measured there, elsewhere there is no model.
     */
    fun ranker(module: String, probeMs: Double?, socModel: String?, table: Calibration): Estimate {
        if (module == CastRouting.RANKER_NPU) {
            val measured = socModel?.let { table.npuMeasured[it] }
            return if (measured == null) Estimate(module, source = Source.NoModel)
            else
                Estimate(
                    module,
                    measured,
                    measured,
                    measured,
                    source = Source.Estimated,
                    note = "measured on $socModel",
                )
        }
        unscaled(module, probeMs, table)?.let {
            return it
        }
        val (value, low, high) = scaled(module, probeMs, table)!!
        return Estimate(module, value, low, high, source = Source.Estimated)
    }

    /** A voice pack's real-time factor, from the CPU probe. */
    fun voice(module: String, probeMs: Double?, table: Calibration): Estimate {
        unscaled(module, probeMs, table)?.let {
            return it
        }
        val (value, low, high) = scaled(module, probeMs, table)!!
        return Estimate(module, low = low, high = high, rtf = value, source = Source.Estimated)
    }

    fun systemVoice(generationS: Double, audioS: Double): Estimate {
        val rtf = generationS / audioS
        return Estimate(SYSTEM_VOICE, low = rtf, high = rtf, rtf = rtf, source = Source.Measured)
    }

    /**
     * The estimate's rows with every measurement in place of its estimate: the full benchmark's
     * ranker packs that ran to the end, and [voices] measured. Rows only a measurement has are
     * added.
     */
    fun merge(
        estimates: List<Estimate>,
        full: BenchmarkResult?,
        voices: List<Estimate> = emptyList(),
    ): List<Estimate> {
        val measured =
            full
                ?.results
                .orEmpty()
                .filter { it.state == PackState.Done && it.seconds != null }
                .map {
                    Estimate(
                        it.module,
                        it.seconds,
                        it.seconds,
                        it.seconds,
                        source = Source.Measured,
                    )
                } + voices.filter { it.source == Source.Measured }
        val byModule = measured.associateBy { it.module }
        val merged = estimates.map { byModule[it.module] ?: it }
        return merged + measured.filter { m -> merged.none { it.module == m.module } }
    }

    /**
     * The ranker pack to download: the fastest with a number. When another pack's range overlaps
     * the fastest's, they are about the same, and the smaller download of those wins.
     */
    fun suggestRanker(rows: List<Estimate>, downloads: Map<String, Long>): RankerSuggestion? {
        val candidates =
            rows.filter {
                it.module in Benchmark.ORDER &&
                    it.seconds != null &&
                    (it.source == Source.Estimated || it.source == Source.Measured)
            }
        val best = candidates.minByOrNull { it.seconds!! } ?: return null
        fun low(e: Estimate) = e.low ?: e.seconds!!
        fun high(e: Estimate) = e.high ?: e.seconds!!
        val close =
            candidates.filter { it !== best && low(it) <= high(best) && low(best) <= high(it) }
        if (close.isEmpty()) return RankerSuggestion(best.module, null)
        val group = close + best
        val pick = group.minBy { downloads[it.module] ?: Long.MAX_VALUE }
        val other = group.filter { it !== pick }.minBy { it.seconds!! }
        return RankerSuggestion(pick.module, other.module)
    }

    /** A figure as the screen and the request show it: 25, 4.6, 0.6, 0.01. */
    fun figure(x: Double): String =
        String.format(
            java.util.Locale.ROOT,
            when {
                x >= 10 -> "%.0f"
                x >= 0.1 -> "%.1f"
                else -> "%.2f"
            },
            x,
        )

    fun suggestVoice(rtf: Double?): VoiceAdvice =
        when {
            rtf == null -> VoiceAdvice.Unknown
            rtf <= NEURAL_MAX -> VoiceAdvice.Neural
            rtf <= KEEPS_UP_MAX -> VoiceAdvice.NeuralPrepareAhead
            else -> VoiceAdvice.SystemVoice
        }

    /** An estimate made with another calibration or other probes: run it again. */
    fun stale(saved: EstimateResult, table: Calibration): Boolean =
        saved.calibrationVersion != table.version || saved.probeVersion != table.probeVersion
}
