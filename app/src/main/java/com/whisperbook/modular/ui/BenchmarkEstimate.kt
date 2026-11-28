package com.whisperbook.modular.ui

import com.whisperbook.modular.BenchmarkResult
import com.whisperbook.modular.Estimate
import com.whisperbook.modular.EstimateResult
import com.whisperbook.modular.Estimates
import com.whisperbook.modular.Source
import com.whisperbook.modular.VoiceAdvice

/** What one voice's row says: its real-time factor, or why there is none. */
internal sealed interface VoiceValue {
    data class Rtf(val rtf: Double, val measured: Boolean) : VoiceValue

    data object NotCalibrated : VoiceValue

    data object Failed : VoiceValue

    data object NotRun : VoiceValue
}

internal data class VoiceRow(
    val module: String,
    val value: VoiceValue,
    /** What the figure means for listening; null without a figure. */
    val advice: VoiceAdvice?,
    val low: Double? = null,
    val high: Double? = null,
)

internal object VoiceRows {
    /** The English neural voice, the French voices, and the phone's own. */
    val ORDER = listOf("voice", "voice-fr", Estimates.SYSTEM_VOICE)

    /** One row per voice once there is an estimate or a measurement; none before. */
    fun build(estimate: EstimateResult?, measured: List<Estimate> = emptyList()): List<VoiceRow> {
        if (estimate == null && measured.isEmpty()) return emptyList()
        val rows =
            Estimates.merge(estimate?.rows.orEmpty(), null, measured).associateBy { it.module }
        return ORDER.map { module ->
            val e = rows[module]
            val value =
                when {
                    e == null -> VoiceValue.NotRun
                    e.rtf != null &&
                        (e.source == Source.Estimated || e.source == Source.Measured) ->
                        VoiceValue.Rtf(e.rtf, measured = e.source == Source.Measured)
                    e.source == Source.NotCalibrated -> VoiceValue.NotCalibrated
                    e.source == Source.Failed -> VoiceValue.Failed
                    else -> VoiceValue.NotRun
                }
            VoiceRow(
                module,
                value,
                (value as? VoiceValue.Rtf)?.let { Estimates.suggestVoice(it.rtf) },
                e?.low.takeIf { value is VoiceValue.Rtf },
                e?.high.takeIf { value is VoiceValue.Rtf },
            )
        }
    }
}

/** One suggestion the screen offers, each with its own button; nothing changes without the tap. */
internal sealed interface Suggest {
    /** Download [module] ([bytes]); [aboutTheSameAs] is about as fast and a bigger download. */
    data class Download(val module: String, val bytes: Long, val aboutTheSameAs: String?) : Suggest

    /** The neural voice [module] would not keep up here: the phone's voice for new books. */
    data class SystemVoice(val module: String) : Suggest

    /** The neural voice [module] keeps up but is switched off: switch it on for new books. */
    data class NeuralVoice(val module: String) : Suggest
}

internal object BenchmarkSuggestions {
    /**
     * From the quick estimate, with what the full benchmark measured in place of its estimates: the
     * ranker pack to download when the fastest is not installed, and per neural voice, what its
     * speed suggests for new books.
     */
    fun build(
        estimate: EstimateResult?,
        last: BenchmarkResult?,
        installed: (String) -> Boolean,
        selected: (String) -> Boolean,
        downloads: Map<String, Long>,
    ): List<Suggest> {
        if (estimate == null && last == null) return emptyList()
        val rows = Estimates.merge(estimate?.rows.orEmpty(), last, last?.voiceRows().orEmpty())
        val out = mutableListOf<Suggest>()
        Estimates.suggestRanker(rows, downloads)
            ?.takeIf { !installed(it.module) }
            ?.let {
                out += Suggest.Download(it.module, downloads[it.module] ?: 0L, it.aboutTheSameAs)
            }
        val byModule = rows.associateBy { it.module }
        for (voice in listOf("voice", "voice-fr")) {
            val row =
                byModule[voice]?.takeIf {
                    it.source == Source.Estimated || it.source == Source.Measured
                }
            when (Estimates.suggestVoice(row?.rtf)) {
                VoiceAdvice.SystemVoice ->
                    if (installed(voice) && selected(voice)) out += Suggest.SystemVoice(voice)
                VoiceAdvice.Neural,
                VoiceAdvice.NeuralPrepareAhead ->
                    when {
                        !installed(voice) ->
                            out += Suggest.Download(voice, downloads[voice] ?: 0L, null)
                        !selected(voice) -> out += Suggest.NeuralVoice(voice)
                    }
                VoiceAdvice.Unknown -> {}
            }
        }
        return out
    }
}
