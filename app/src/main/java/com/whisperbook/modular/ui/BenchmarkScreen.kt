package com.whisperbook.modular.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.whisperbook.modular.Benchmark
import com.whisperbook.modular.BenchmarkResult
import com.whisperbook.modular.CastRouting
import com.whisperbook.modular.EstimateResult
import com.whisperbook.modular.Estimates
import com.whisperbook.modular.QuickEstimate
import com.whisperbook.modular.Source
import com.whisperbook.modular.PackResult
import com.whisperbook.modular.R
import com.whisperbook.modular.RequestKind
import java.util.Locale
import com.whisperbook.modular.PackState as RunState

/** What one pack's row says. */
internal sealed interface RowValue {
    data class Seconds(val seconds: Double) : RowValue
    data object Failed : RowValue
    data object NotInstalled : RowValue
    data object NotOnThisPhone : RowValue
    data object NotRun : RowValue

    /** The quick estimate's figure and range, in seconds. */
    data class Estimated(val seconds: Double, val low: Double, val high: Double) : RowValue

    data object NotCalibrated : RowValue

    /** The NPU on a SoC that has no model yet. */
    data object NoModel : RowValue
}

internal data class BenchmarkRow(
    val module: String,
    val value: RowValue,
    /** The share of the CPU pack's answers this pack gave too; null for the CPU and when unknown. */
    val agreement: Double?,
    /** The CPU pack: the others are compared with it. */
    val reference: Boolean,
    /** False for a pack that is not installed but has an estimate. */
    val installed: Boolean = true,
)

internal object BenchmarkRows {
    /**
     * One row per pack, in [Benchmark.ORDER]. What the phone has now wins over the last run: a pack
     * removed or never installed says so even if it ran before.
     */
    fun build(plan: List<PackResult>, last: BenchmarkResult?, estimate: EstimateResult? = null): List<BenchmarkRow> {
        val ran = last?.results.orEmpty().associateBy { it.module }
        val guessed = estimate?.rows.orEmpty().associateBy { it.module }
        return plan.map { now ->
            val before = ran[now.module]
            val installed = now.state != RunState.NotInstalled
            val guess = guessed[now.module]
            val value =
                when {
                    now.state == RunState.NotOnThisPhone -> RowValue.NotOnThisPhone
                    // A measurement wins over an estimate.
                    installed && before?.state == RunState.Failed -> RowValue.Failed
                    installed && before?.state == RunState.Done && before.seconds != null ->
                        RowValue.Seconds(before.seconds)
                    guess?.source == Source.Estimated && guess.seconds != null ->
                        RowValue.Estimated(guess.seconds, guess.low ?: guess.seconds, guess.high ?: guess.seconds)
                    // Installing would not help: there is no model for this SoC.
                    guess?.source == Source.NoModel -> RowValue.NoModel
                    !installed -> RowValue.NotInstalled
                    guess?.source == Source.NotCalibrated -> RowValue.NotCalibrated
                    guess?.source == Source.Failed -> RowValue.Failed
                    else -> RowValue.NotRun
                }
            BenchmarkRow(
                now.module,
                value,
                agreement = before?.agreement.takeIf { value is RowValue.Seconds },
                reference = now.module == CastRouting.RANKER,
                installed = installed,
            )
        }
    }
}

internal data class BenchmarkModel(
    /** "SM8650 (QTI) · Android 15", or what the phone tells. */
    val phone: String,
    /** The pack running now, or null. */
    val running: String?,
    /** Why a run cannot start now, or a message from the last action; null when none. */
    val message: String?,
    val rows: List<BenchmarkRow>,
    /** The fastest pack of the last run, when it is not already the one new books use. */
    val best: String?,
    /** The request offered on this phone, or null on a measured NPU. */
    val request: RequestKind?,
    /** No mail app took the draft: the copy button is offered. */
    val noMailApp: Boolean,
    /** The build has no address for requests (a debug build without one). */
    val noAddress: Boolean,
    /** What the quick estimate is timing now, or null. */
    val estimating: QuickEstimate.Step? = null,
    val voices: List<VoiceRow> = emptyList(),
    val suggestions: List<Suggest> = emptyList(),
    /** The last estimate was made with another calibration. */
    val estimateStale: Boolean = false,
    /** Download sizes by module, as Offline models shows them. */
    val sizes: Map<String, String> = emptyMap(),
)

internal class BenchmarkActions(
    val onBack: () -> Unit,
    val onRun: () -> Unit,
    val onCancel: () -> Unit,
    val onUse: (String) -> Unit,
    val onRequest: () -> Unit,
    val onCopy: () -> Unit,
    val onEstimate: () -> Unit = {},
    /** Opens Offline models at this pack. */
    val onOpenPack: (String) -> Unit = {},
    /** Turns a voice pack on (true) or off (false) for new books. */
    val onVoice: (String, Boolean) -> Unit = { _, _ -> },
)

@Composable
internal fun packName(module: String): String =
    stringResource(
        when (module) {
            CastRouting.RANKER_GPU -> R.string.benchmark_pack_gpu
            CastRouting.RANKER_NPU -> R.string.benchmark_pack_npu
            else -> R.string.benchmark_pack_cpu
        }
    )

@Composable
internal fun voiceName(module: String): String =
    stringResource(
        when (module) {
            "voice-fr" -> R.string.benchmark_voice_fr
            Estimates.SYSTEM_VOICE -> R.string.benchmark_voice_system
            else -> R.string.benchmark_voice_en
        }
    )

/** A pack's name, ranker or voice. */
@Composable
private fun anyPackName(module: String): String =
    if (module == "voice" || module == "voice-fr" || module == Estimates.SYSTEM_VOICE) voiceName(module)
    else packName(module)

@Composable
private fun language(module: String): String =
    stringResource(if (module == "voice-fr") R.string.benchmark_language_fr else R.string.benchmark_language_en)

/** "CPU", "GPU" or "NPU", as the Use button names it. */
internal fun accelerator(module: String): String =
    when (module) {
        CastRouting.RANKER_GPU -> "GPU"
        CastRouting.RANKER_NPU -> "NPU"
        else -> "CPU"
    }

/**
 * The benchmark under Settings: each English speaker ranker pack timed on a short sample, the
 * fastest offered for new books, and, on a phone without a measured NPU, the request for a model.
 */
@Composable
internal fun BenchmarkScreen(model: BenchmarkModel, actions: BenchmarkActions, notice: @Composable () -> Unit) {
    Page(stringResource(R.string.back_to_settings), actions.onBack, notice) {
        PageHeader(
            stringResource(R.string.benchmark_title),
            below = stringResource(R.string.benchmark_intro),
        )
        Column(
            Modifier.padding(start = Measure.TextStart, end = Measure.TextEnd),
            verticalArrangement = Arrangement.spacedBy(Measure.GapSection),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(Measure.GapSmall)) {
                Text(stringResource(R.string.benchmark_phone, model.phone), style = Type.Note, color = wb.text)
                val idle = model.running == null && model.estimating == null
                if (model.estimating != null) {
                    Text(
                        stringResource(
                            if (model.estimating == QuickEstimate.Step.SystemVoice) R.string.benchmark_estimating_voice
                            else R.string.benchmark_estimating_probes
                        ),
                        style = Type.Row,
                        color = wb.ink,
                    )
                } else if (model.running == null) {
                    PrimaryButton(
                        stringResource(R.string.benchmark_estimate),
                        actions.onEstimate,
                        Modifier.fillMaxWidth(),
                        enabled = idle,
                    )
                    Text(stringResource(R.string.benchmark_estimate_note), style = Type.Secondary, color = wb.soft)
                    OutlineButton(
                        stringResource(R.string.benchmark_run),
                        actions.onRun,
                        Modifier.fillMaxWidth(),
                        enabled = idle,
                    )
                    Text(stringResource(R.string.benchmark_run_note), style = Type.Secondary, color = wb.soft)
                } else {
                    Text(
                        if (model.running == Estimates.SYSTEM_VOICE) stringResource(R.string.benchmark_estimating_voice)
                        else stringResource(R.string.benchmark_running, anyPackName(model.running)),
                        style = Type.Row,
                        color = wb.ink,
                    )
                    OutlineButton(stringResource(R.string.benchmark_cancel), actions.onCancel, Modifier.fillMaxWidth())
                }
                model.message?.let { Text(it, style = Type.Secondary, color = wb.ink) }
            }
            Column {
                Text(
                    stringResource(R.string.benchmark_results),
                    style = Type.Label,
                    color = wb.soft,
                    modifier = Modifier.padding(bottom = Measure.GapTight).semantics { heading() },
                )
                model.rows.forEach { ResultLine(it) }
                Hairline()
            }
            if (model.voices.isNotEmpty())
                Column {
                    Text(
                        stringResource(R.string.benchmark_voices),
                        style = Type.Label,
                        color = wb.soft,
                        modifier = Modifier.padding(bottom = Measure.GapTight).semantics { heading() },
                    )
                    model.voices.forEach { VoiceLine(it) }
                    Hairline()
                }
            if (model.estimateStale)
                Text(stringResource(R.string.benchmark_estimate_stale), style = Type.Secondary, color = wb.ink)
            if (model.suggestions.isNotEmpty()) Suggestions(model, actions)
            model.best?.let { best ->
                Column(verticalArrangement = Arrangement.spacedBy(Measure.GapSmall)) {
                    Text(stringResource(R.string.benchmark_fastest, packName(best)), style = Type.Row, color = wb.ink)
                    OutlineButton(
                        stringResource(R.string.benchmark_use, accelerator(best)),
                        { actions.onUse(best) },
                        Modifier.fillMaxWidth(),
                        enabled = model.running == null,
                    )
                }
            }
            model.request?.let { kind -> RequestSection(kind, model, actions) }
        }
    }
}

@Composable
private fun ResultLine(row: BenchmarkRow) {
    Column {
        Hairline()
        Row(
            Modifier.fillMaxWidth().heightIn(min = Measure.Touch).padding(vertical = Measure.GapSmall),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Measure.GapItem),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Measure.GapHair)) {
                Text(packName(row.module), style = Type.Row, color = wb.ink)
                val v = row.value
                val note =
                    when {
                        v is RowValue.NotInstalled -> stringResource(R.string.benchmark_not_installed)
                        v is RowValue.Estimated -> {
                            val range =
                                stringResource(R.string.benchmark_estimate_range, Estimates.figure(v.low), Estimates.figure(v.high))
                            if (row.installed) range
                            else "$range · ${stringResource(R.string.benchmark_not_installed_short)}"
                        }
                        row.reference && v is RowValue.Seconds ->
                            stringResource(R.string.benchmark_measured_with, stringResource(R.string.benchmark_reference))
                        row.agreement != null ->
                            stringResource(
                                R.string.benchmark_measured_with,
                                stringResource(R.string.benchmark_agreement, Math.round(row.agreement * 100).toInt()),
                            )
                        v is RowValue.Seconds -> stringResource(R.string.benchmark_measured)
                        else -> null
                    }
                note?.let { Text(it, style = Type.Secondary, color = wb.soft) }
            }
            Text(
                when (val v = row.value) {
                    is RowValue.Seconds ->
                        stringResource(R.string.benchmark_seconds, String.format(Locale.ROOT, "%.1f", v.seconds))
                    is RowValue.Estimated -> stringResource(R.string.benchmark_about_seconds, Estimates.figure(v.seconds))
                    RowValue.Failed -> stringResource(R.string.benchmark_failed)
                    RowValue.NotOnThisPhone -> stringResource(R.string.benchmark_not_on_phone)
                    RowValue.NotCalibrated -> stringResource(R.string.benchmark_not_calibrated)
                    RowValue.NoModel -> stringResource(R.string.benchmark_no_model)
                    RowValue.NotRun, RowValue.NotInstalled -> stringResource(R.string.benchmark_not_run)
                },
                style = Type.Secondary,
                color = if (row.value is RowValue.Seconds || row.value is RowValue.Estimated) wb.ink else wb.soft,
            )
        }
    }
}

@Composable
private fun VoiceLine(row: VoiceRow) {
    Column {
        Hairline()
        Row(
            Modifier.fillMaxWidth().heightIn(min = Measure.Touch).padding(vertical = Measure.GapSmall),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Measure.GapItem),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Measure.GapHair)) {
                Text(voiceName(row.module), style = Type.Row, color = wb.ink)
                row.advice?.let { advice ->
                    val meaning =
                        when (advice) {
                            com.whisperbook.modular.VoiceAdvice.Neural -> R.string.benchmark_voice_neural
                            com.whisperbook.modular.VoiceAdvice.NeuralPrepareAhead -> R.string.benchmark_voice_prepare
                            com.whisperbook.modular.VoiceAdvice.SystemVoice -> R.string.benchmark_voice_slow
                            com.whisperbook.modular.VoiceAdvice.Unknown -> null
                        }
                    meaning?.let { Text(stringResource(it), style = Type.Secondary, color = wb.soft) }
                }
                val v = row.value
                if (v is VoiceValue.Rtf)
                    Text(
                        if (v.measured) stringResource(R.string.benchmark_measured)
                        else if (row.low != null && row.high != null)
                            stringResource(R.string.benchmark_rtf_range, Estimates.figure(row.low), Estimates.figure(row.high))
                        else stringResource(R.string.benchmark_estimate),
                        style = Type.Secondary,
                        color = wb.soft,
                    )
            }
            Text(
                when (val v = row.value) {
                    is VoiceValue.Rtf ->
                        stringResource(
                            if (v.measured) R.string.benchmark_rtf else R.string.benchmark_rtf_about,
                            Estimates.figure(v.rtf),
                        )
                    VoiceValue.NotCalibrated -> stringResource(R.string.benchmark_not_calibrated)
                    VoiceValue.Failed -> stringResource(R.string.benchmark_failed)
                    VoiceValue.NotRun -> stringResource(R.string.benchmark_not_run)
                },
                style = Type.Secondary,
                color = if (row.value is VoiceValue.Rtf) wb.ink else wb.soft,
            )
        }
    }
}

@Composable
private fun Suggestions(model: BenchmarkModel, actions: BenchmarkActions) {
    val idle = model.running == null && model.estimating == null
    Column(verticalArrangement = Arrangement.spacedBy(Measure.GapParagraph)) {
        Text(
            stringResource(R.string.benchmark_suggested),
            style = Type.Label,
            color = wb.soft,
            modifier = Modifier.semantics { heading() },
        )
        model.suggestions.forEach { s ->
            Column(verticalArrangement = Arrangement.spacedBy(Measure.GapTight)) {
                when (s) {
                    is Suggest.Download -> {
                        Text(
                            stringResource(
                                R.string.benchmark_suggest_download,
                                anyPackName(s.module),
                                model.sizes[s.module] ?: Packs.size(s.bytes),
                            ),
                            style = Type.Row,
                            color = wb.ink,
                        )
                        s.aboutTheSameAs?.let {
                            Text(
                                stringResource(R.string.benchmark_suggest_about_same, anyPackName(it)),
                                style = Type.Secondary,
                                color = wb.soft,
                            )
                        }
                        OutlineButton(
                            stringResource(R.string.benchmark_open_models),
                            { actions.onOpenPack(s.module) },
                            Modifier.fillMaxWidth(),
                            enabled = idle,
                        )
                    }
                    is Suggest.SystemVoice -> {
                        Text(
                            stringResource(R.string.benchmark_suggest_system, voiceName(s.module)),
                            style = Type.Row,
                            color = wb.ink,
                        )
                        OutlineButton(
                            stringResource(R.string.benchmark_use_system, language(s.module)),
                            { actions.onVoice(s.module, false) },
                            Modifier.fillMaxWidth(),
                            enabled = idle,
                        )
                    }
                    is Suggest.NeuralVoice -> {
                        Text(
                            stringResource(R.string.benchmark_suggest_neural, voiceName(s.module)),
                            style = Type.Row,
                            color = wb.ink,
                        )
                        OutlineButton(
                            stringResource(R.string.benchmark_use_neural, voiceName(s.module)),
                            { actions.onVoice(s.module, true) },
                            Modifier.fillMaxWidth(),
                            enabled = idle,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RequestSection(kind: RequestKind, model: BenchmarkModel, actions: BenchmarkActions) {
    Column(verticalArrangement = Arrangement.spacedBy(Measure.GapSmall)) {
        Text(
            stringResource(
                if (kind == RequestKind.Npu) R.string.benchmark_request_npu_title
                else R.string.benchmark_request_faster_title
            ),
            style = Type.Heading,
            color = wb.ink,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            stringResource(
                if (kind == RequestKind.Npu) R.string.benchmark_request_note_npu
                else R.string.benchmark_request_note_faster
            ),
            style = Type.Secondary,
            color = wb.soft,
        )
        OutlineButton(
            stringResource(
                if (kind == RequestKind.Npu) R.string.benchmark_request_npu else R.string.benchmark_request_faster
            ),
            actions.onRequest,
            Modifier.fillMaxWidth(),
        )
        if (model.noAddress) Text(stringResource(R.string.benchmark_no_address), style = Type.Secondary, color = wb.soft)
        if (model.noMailApp) {
            Text(stringResource(R.string.benchmark_no_mail), style = Type.Secondary, color = wb.ink)
            QuietLink(stringResource(R.string.benchmark_copy), actions.onCopy)
        }
    }
}
