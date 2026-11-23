package com.whisperbook.modular.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import com.whisperbook.modular.R

/**
 * What a preparation shows while it works (the owner, 2026-11-23: text alone went unnoticed). A card
 * in the work hue: a ring that fills as the chapters or pages are done, the count in figures inside
 * it, and beside it a pulsing "Getting ready", the step being worked on, and the time left.
 *
 * The count and the time are the same as [CountLine] said them; only the form changed. The ring
 * turns slowly when there is no count yet (a step that counts nothing). Nothing moves when the
 * system asks for no animation: the ring is drawn as it stands and the pulse holds still.
 */
@Composable
internal fun WorkCard(
    /** The step being worked on, in the preparation's own words; null keeps only the count. */
    step: String?,
    progress: Progress?,
    modifier: Modifier = Modifier,
    /** Above the step: whose preparation this is, when the page does not already say. */
    title: String? = null,
    content: @Composable () -> Unit = {},
) {
    val described = progress?.let { Wording.countLine(it) }
    Column(
        modifier
            .fillMaxWidth()
            .clip(Shapes.Card)
            .background(wb.workTint)
            .padding(Measure.CardPad),
        verticalArrangement = Arrangement.spacedBy(Measure.GapItem),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Measure.GapCard),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WorkRing(progress, Measure.Ring, Measure.RingStroke)
            Column(
                Modifier.weight(1f).semantics(mergeDescendants = true) {
                    liveRegion = LiveRegionMode.Polite
                },
                verticalArrangement = Arrangement.spacedBy(Measure.GapTight),
            ) {
                WorkEyebrow()
                if (title != null) Text(title, style = Type.Heading, color = wb.ink)
                if (!step.isNullOrBlank()) Text(step, style = Type.Stage, color = wb.ink)
                // The ring already shows a count of chapters; the line then says only the time left.
                // A share in per cent says less, so the line gives the count in words beside it.
                val left = progress?.let { Wording.timeLeft(it.minutesLeft) }
                val under =
                    when {
                        progress == null -> null
                        !WorkFigures.inPercent(progress) ->
                            left?.replaceFirstChar { it.uppercase() }
                        left != null -> stringResource(R.string.count_and_time, Wording.count(progress), left)
                        else -> Wording.count(progress)
                    }
                if (under != null) Text(under, style = Type.Note, color = wb.soft)
                if (described == null && step.isNullOrBlank())
                    Text(stringResource(R.string.work_starting), style = Type.Note, color = wb.soft)
            }
        }
        content()
    }
}

/** "GETTING READY" in the work hue, after a dot that pulses while the work goes on. */
@Composable
private fun WorkEyebrow() {
    val still = rememberNoMotion()
    val pulse =
        if (still) 1f
        else {
            val transition = rememberInfiniteTransition(label = "work pulse")
            val value by
                transition.animateFloat(
                    initialValue = 1f,
                    targetValue = 0.3f,
                    animationSpec =
                        infiniteRepeatable(tween(900, easing = FastOutSlowInEasing), RepeatMode.Reverse),
                    label = "work pulse alpha",
                )
            value
        }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Measure.GapSmall),
    ) {
        Box(Modifier.size(Measure.WorkPulse).alpha(pulse).clip(CircleShape).background(wb.work))
        Text(stringResource(R.string.work_eyebrow).uppercase(), style = Type.Eyebrow, color = wb.work)
    }
}

/**
 * The ring: the share done of the whole step, with the count inside in figures, "4/8" for chapters
 * and the share in per cent for pages or past 99 of anything. Without a count it is a short arc that
 * turns, saying only that something is happening.
 */
@Composable
internal fun WorkRing(progress: Progress?, size: Dp, stroke: Dp, modifier: Modifier = Modifier) {
    val still = rememberNoMotion()
    val track = wb.workTrack
    val fill = wb.work
    val fraction by
        animateFloatAsState(
            progress?.fraction?.coerceIn(0f, 1f) ?: 0f,
            animationSpec = if (still) tween(0) else tween(250, easing = FastOutSlowInEasing),
            label = "work ring",
        )
    val turn =
        if (progress != null || still) 0f
        else {
            val transition = rememberInfiniteTransition(label = "work turn")
            val value by
                transition.animateFloat(
                    0f,
                    360f,
                    infiniteRepeatable(tween(1600, easing = LinearEasing)),
                    label = "work turn angle",
                )
            value
        }
    val described = progress?.let { Wording.count(it) } ?: stringResource(R.string.work_eyebrow)
    Box(
        modifier.size(size).clearAndSetSemantics {
            contentDescription = described
            if (progress != null) progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
        },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(size)) {
            val width = stroke.toPx()
            val inset = width / 2
            val arc = Size(this.size.width - width, this.size.height - width)
            val topLeft = Offset(inset, inset)
            drawArc(track, 0f, 360f, false, topLeft, arc, style = Stroke(width))
            if (progress != null)
                drawArc(fill, -90f, 360f * fraction, false, topLeft, arc, style = Stroke(width, cap = StrokeCap.Round))
            else drawArc(fill, turn - 90f, 70f, false, topLeft, arc, style = Stroke(width, cap = StrokeCap.Round))
        }
        if (progress != null)
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                val figure = WorkFigures.figure(progress)
                Text(
                    figure,
                    style = if (WorkFigures.compact(figure)) Type.FigureCompact else Type.Figure,
                    color = fill,
                )
                Text(
                    stringResource(
                        if (WorkFigures.inPercent(progress)) R.string.work_done
                        else if (progress.unit == CountUnit.Page) R.string.work_unit_pages
                        else R.string.work_unit_chapters
                    ),
                    style = Type.FigureNote,
                    color = wb.soft,
                )
            }
    }
}

/** The figures inside the ring, kept apart so they can be checked on the JVM. */
internal object WorkFigures {
    /** Two counts side by side fit the ring up to 99 of 99; past that, or for pages, the share. */
    fun inPercent(progress: Progress): Boolean =
        progress.unit == CountUnit.Page || progress.total > 99

    fun figure(progress: Progress): String =
        if (inPercent(progress)) "${Math.round(progress.fraction * 100).coerceIn(0, 100)}%"
        else "${progress.current}/${progress.total}"

    /** "11/36" does not fit the ring at the full size; up to four characters ("4/8", "100%") do. */
    fun compact(figure: String): Boolean = figure.length > 4
}

/** Whether the system asks for no animation (animator duration scale set to off). */
@Composable
internal fun rememberNoMotion(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            android.provider.Settings.Global.getFloat(
                context.contentResolver,
                android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) == 0f
        }.getOrDefault(false)
    }
}
