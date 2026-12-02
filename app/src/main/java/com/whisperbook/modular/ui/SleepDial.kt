package com.whisperbook.modular.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The sleep timer as an analog dial (owner, 2026-12-02: "an analog timer"): a clock face of an
 * hour, turned like a kitchen timer in five-minute steps. An amber wedge from twelve o'clock is the
 * time chosen; it shrinks as the time runs out, and a small one in the player shows what is left.
 */
internal object SleepDial {
    const val STEP_MINUTES = 5
    const val HOUR_MINUTES = 60

    /**
     * The minutes a touch at [degrees] (clockwise from twelve) chooses, in five-minute steps. The
     * dial never jumps across twelve o'clock: wound to the hour it stays an hour a little past the
     * top, and unwound to nothing it stays nothing.
     */
    fun minutesAt(degrees: Float, previous: Int): Int {
        val steps = HOUR_MINUTES / STEP_MINUTES
        var minutes = ((degrees / 360f) * steps).roundToInt().coerceIn(0, steps) * STEP_MINUTES
        if (previous >= 45 && minutes <= 15) minutes = HOUR_MINUTES
        if (previous <= 15 && minutes >= 45) minutes = 0
        return minutes
    }

    /** The angle of a touch at ([x], [y]) on a dial centred at [centre], clockwise from twelve. */
    fun degrees(x: Float, y: Float, centre: Float): Float {
        val angle = Math.toDegrees(atan2((x - centre).toDouble(), (centre - y).toDouble())).toFloat()
        return if (angle < 0) angle + 360f else angle
    }

    /** How much of the face the wedge covers for [remainingMs] left: the face is an hour. */
    fun fraction(remainingMs: Long?): Float =
        ((remainingMs ?: 0L) / (HOUR_MINUTES * 60_000f)).coerceIn(0f, 1f)
}

/**
 * The dial in the sleep sheet. [shownMinutes] is what it shows when not being turned: the time
 * left, or nothing. Turning reports each step through [onTurning] (null when let go) with a small
 * tick of haptics; letting go, or a tap, chooses through [onSet], 0 to keep reading.
 */
@Composable
internal fun SleepDialFace(
    shownMinutes: Float,
    label: String,
    state: String,
    onTurning: (Int?) -> Unit,
    onSet: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = wb
    val haptics = LocalHapticFeedback.current
    val measurer = rememberTextMeasurer()
    var turning by remember { mutableStateOf<Int?>(null) }
    val shown by rememberUpdatedState(shownMinutes)
    val turned by rememberUpdatedState(onTurning)
    val chosen by rememberUpdatedState(onSet)
    fun step(minutes: Float) =
        ((minutes / SleepDial.STEP_MINUTES).roundToInt() * SleepDial.STEP_MINUTES).coerceIn(0, SleepDial.HOUR_MINUTES)
    val drawn = turning?.toFloat() ?: shownMinutes
    val labelStyle = TextStyle(fontFamily = Type.Ui, fontSize = 12.sp, color = colors.soft)
    Canvas(
        modifier
            .size(Measure.SleepDial)
            .pointerInput(Unit) {
                fun at(offset: Offset, previous: Int) =
                    SleepDial.minutesAt(SleepDial.degrees(offset.x, offset.y, size.width / 2f), previous)
                detectDragGestures(
                    onDragStart = { offset ->
                        val minutes = at(offset, step(shown))
                        turning = minutes
                        turned(minutes)
                    },
                    onDrag = { change, _ ->
                        val minutes = at(change.position, turning ?: 0)
                        if (minutes != turning) {
                            turning = minutes
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            turned(minutes)
                        }
                    },
                    onDragEnd = {
                        turning?.let { chosen(it) }
                        turning = null
                        turned(null)
                    },
                    onDragCancel = {
                        turning = null
                        turned(null)
                    },
                )
            }
            .pointerInput(Unit) {
                detectTapGestures { offset ->
                    chosen(SleepDial.minutesAt(SleepDial.degrees(offset.x, offset.y, size.width / 2f), step(shown)))
                }
            }
            .semantics {
                contentDescription = label
                stateDescription = state
                progressBarRangeInfo =
                    ProgressBarRangeInfo(step(drawn).toFloat(), 0f..SleepDial.HOUR_MINUTES.toFloat(), steps = 11)
                setProgress { value ->
                    chosen(step(value))
                    true
                }
            }
    ) {
        // Drawn on a face of 300 units, as the approved prototype was.
        val unit = size.minDimension / 300f
        val centre = Offset(size.width / 2f, size.height / 2f)
        val radius = 104 * unit
        fun at(minutes: Float, distance: Float): Offset {
            val angle = minutes / 60f * 2 * PI - PI / 2
            return Offset(centre.x + distance * cos(angle).toFloat(), centre.y + distance * sin(angle).toFloat())
        }
        drawCircle(colors.hair, radius, centre, style = Stroke(1.5f * unit))
        for (minute in 0 until 60) {
            val five = minute % 5 == 0
            val quarter = minute % 15 == 0
            drawLine(
                if (five) colors.soft else colors.hair,
                at(minute.toFloat(), radius + (if (quarter) 2 else if (five) 6 else 10) * unit),
                at(minute.toFloat(), radius + 14 * unit),
                strokeWidth = (if (quarter) 2f else 1.4f) * unit,
                cap = StrokeCap.Round,
            )
        }
        for ((minute, text) in listOf(15 to "15", 30 to "30", 45 to "45", 0 to "60")) {
            val layout = measurer.measure(text, labelStyle)
            val place = at(minute.toFloat(), radius + 31 * unit)
            drawText(layout, topLeft = Offset(place.x - layout.size.width / 2f, place.y - layout.size.height / 2f))
        }
        if (drawn > 0f) {
            val wedge = radius - 2 * unit
            drawArc(
                colors.accent.copy(alpha = 0.75f),
                startAngle = -90f,
                sweepAngle = drawn / 60f * 360f,
                useCenter = true,
                topLeft = Offset(centre.x - wedge, centre.y - wedge),
                size = Size(wedge * 2, wedge * 2),
            )
        }
        drawCircle(colors.ink, 5 * unit, centre)
        if (drawn > 0f) {
            val knob = at(drawn, radius - 2 * unit)
            drawCircle(colors.surface, 12 * unit, knob)
            drawCircle(colors.ink, 9 * unit, knob)
        }
    }
}

/** The small dial that takes the moon's place in the player while the timer runs. */
@Composable
internal fun SleepDialGlyph(fraction: Float, ring: Color, wedge: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val unit = size.width / 24f
        val centre = Offset(size.width / 2f, size.height / 2f)
        drawCircle(ring, 9.3f * unit, centre, style = Stroke(1.4f * unit))
        if (fraction > 0f) {
            val radius = 7.6f * unit
            drawArc(
                wedge,
                startAngle = -90f,
                sweepAngle = fraction * 360f,
                useCenter = true,
                topLeft = Offset(centre.x - radius, centre.y - radius),
                size = Size(radius * 2, radius * 2),
            )
        }
    }
}
