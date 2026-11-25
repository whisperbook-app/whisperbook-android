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
}

internal data class BenchmarkRow(
    val module: String,
    val value: RowValue,
    /** The share of the CPU pack's answers this pack gave too; null for the CPU and when unknown. */
    val agreement: Double?,
    /** The CPU pack: the others are compared with it. */
    val reference: Boolean,
)

internal object BenchmarkRows {
    /**
     * One row per pack, in [Benchmark.ORDER]. What the phone has now wins over the last run: a pack
     * removed or never installed says so even if it ran before.
     */
    fun build(plan: List<PackResult>, last: BenchmarkResult?): List<BenchmarkRow> {
        val ran = last?.results.orEmpty().associateBy { it.module }
        return plan.map { now ->
            val before = ran[now.module]
            val value =
                when (now.state) {
                    RunState.NotInstalled -> RowValue.NotInstalled
                    RunState.NotOnThisPhone -> RowValue.NotOnThisPhone
                    else ->
                        when {
                            before?.state == RunState.Failed -> RowValue.Failed
                            before?.state == RunState.Done && before.seconds != null -> RowValue.Seconds(before.seconds)
                            else -> RowValue.NotRun
                        }
                }
            BenchmarkRow(
                now.module,
                value,
                agreement = before?.agreement.takeIf { value is RowValue.Seconds },
                reference = now.module == CastRouting.RANKER,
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
)

internal class BenchmarkActions(
    val onBack: () -> Unit,
    val onRun: () -> Unit,
    val onCancel: () -> Unit,
    val onUse: (String) -> Unit,
    val onRequest: () -> Unit,
    val onCopy: () -> Unit,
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
                if (model.running == null) {
                    PrimaryButton(stringResource(R.string.benchmark_run), actions.onRun, Modifier.fillMaxWidth())
                    Text(stringResource(R.string.benchmark_run_note), style = Type.Secondary, color = wb.soft)
                } else {
                    Text(
                        stringResource(R.string.benchmark_running, packName(model.running)),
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
                val note =
                    when {
                        row.value is RowValue.NotInstalled -> stringResource(R.string.benchmark_not_installed)
                        row.reference && row.value is RowValue.Seconds -> stringResource(R.string.benchmark_reference)
                        row.agreement != null ->
                            stringResource(R.string.benchmark_agreement, Math.round(row.agreement * 100).toInt())
                        else -> null
                    }
                note?.let { Text(it, style = Type.Secondary, color = wb.soft) }
            }
            Text(
                when (val v = row.value) {
                    is RowValue.Seconds ->
                        stringResource(R.string.benchmark_seconds, String.format(Locale.ROOT, "%.1f", v.seconds))
                    RowValue.Failed -> stringResource(R.string.benchmark_failed)
                    RowValue.NotOnThisPhone -> stringResource(R.string.benchmark_not_on_phone)
                    RowValue.NotRun, RowValue.NotInstalled -> stringResource(R.string.benchmark_not_run)
                },
                style = Type.Secondary,
                color = if (row.value is RowValue.Seconds) wb.ink else wb.soft,
            )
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
