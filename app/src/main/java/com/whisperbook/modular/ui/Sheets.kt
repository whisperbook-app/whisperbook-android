package com.whisperbook.modular.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import com.whisperbook.modular.R

/**
 * The sheet of the design: the raised surface with a round top and a hairline edge, no handle, and
 * the page behind left undimmed so the picked sentence stays in view.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WbSheet(
    onDismiss: () -> Unit,
    scrolls: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = wb.surface,
        contentColor = wb.ink,
        shape = Shapes.Sheet,
        scrimColor = wb.sheetScrim,
        tonalElevation = Measure.None,
        dragHandle = null,
    ) {
        Column(
            Modifier.fillMaxWidth()
                .topEdge(wb.hair)
                .then(
                    // A sheet that keeps a footer in view scrolls inside its own body instead.
                    if (scrolls) Modifier.verticalScroll(rememberScrollState())
                    else Modifier.fillMaxHeight(0.94f)
                )
                .navigationBarsPadding()
                .padding(
                    start = Measure.SheetSide,
                    end = Measure.SheetSide,
                    top = Measure.SheetTop,
                    bottom = Measure.SheetBottom,
                ),
            verticalArrangement = Arrangement.spacedBy(Measure.GapParagraph),
            content = content,
        )
    }
}

/** The hairline along the sheet's rounded top edge. */
private fun Modifier.topEdge(color: Color): Modifier = drawBehind {
    val radius = Measure.SheetRadius.toPx()
    val inset = Measure.Hairline.toPx() / 2
    val path =
        Path().apply {
            moveTo(inset, radius)
            arcTo(Rect(inset, inset, 2 * radius, 2 * radius), 180f, 90f, false)
            lineTo(size.width - radius, inset)
            arcTo(
                Rect(size.width - 2 * radius, inset, size.width - inset, 2 * radius),
                270f,
                90f,
                false,
            )
        }
    drawPath(path, color, style = Stroke(Measure.Hairline.toPx()))
}

/** The head of a sheet: its question, and one line under it. */
@Composable
internal fun SheetHead(title: String, note: String?) {
    Column(verticalArrangement = Arrangement.spacedBy(Measure.GapText)) {
        Text(
            title,
            style = Type.SheetTitle,
            color = wb.ink,
            modifier = Modifier.semantics { heading() },
        )
        if (note != null) Text(note, style = Type.Note, color = wb.soft)
    }
}

/** One choice in a sheet: the mark, the words, and a small tag at the end when there is one. */
@Composable
internal fun ChoiceRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    dashed: Boolean = false,
    tag: String? = null,
    note: String? = null,
) {
    val chosen = stringResource(R.string.choice_selected, label)
    Column {
        Hairline()
        Row(
            Modifier.fillMaxWidth()
                .heightIn(min = Measure.Row)
                .clickable(role = Role.RadioButton, onClick = onClick)
                .clearAndSetSemantics {
                    contentDescription = if (selected) chosen else label
                    this.selected = selected
                }
                .padding(vertical = Measure.GapText),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Measure.GapMark),
        ) {
            ChoiceMark(selected, dashed)
            Column(Modifier.weight(1f)) {
                Text(
                    label,
                    style = if (selected) Type.ChoiceSelected else Type.Choice,
                    color = wb.ink,
                )
                if (note != null) Text(note, style = Type.Secondary, color = wb.soft)
            }
            if (tag != null) Text(tag, style = Type.Secondary, color = wb.soft)
        }
    }
}

/** What the listener can do in the sleep timer sheet: a time in minutes, or null to keep reading. */
internal class SleepActions(val onChoose: (Int?) -> Unit, val onDismiss: () -> Unit)

/**
 * "Stop reading after": a few lengths of time and "Keep reading". The voice fades out at the end
 * and the story waits where it stopped (SleepTimer).
 */
@Composable
internal fun SleepSheet(minutesLeft: Int?, actions: SleepActions) {
    WbSheet(actions.onDismiss) {
        SheetHead(
            stringResource(R.string.sleep_title),
            minutesLeft?.let {
                pluralStringResource(R.plurals.sleep_running, it, Numbers.words(it))
            } ?: stringResource(R.string.sleep_note),
        )
        Column {
            com.whisperbook.modular.SleepTimer.CHOICES.forEach { minutes ->
                ChoiceRow(Wording.sleepChoice(minutes), false, { actions.onChoose(minutes) })
            }
            ChoiceRow(stringResource(R.string.sleep_keep_reading), minutesLeft == null, { actions.onChoose(null) })
            Hairline()
        }
    }
}

/** What the listener can do in "Who is speaking?". */
internal class SpeakerActions(
    val onChoose: (SpeakerChoice) -> Unit,
    val onListenFromHere: () -> Unit,
    val onLeaveOut: () -> Unit,
    val onReadToo: () -> Unit,
    val onMore: () -> Unit,
    val onDismiss: () -> Unit,
)

/** "Who is speaking?": the people of the story, one tap each, and the two things to do with the line. */
@Composable
internal fun SpeakerSheet(model: SpeakerModel, actions: SpeakerActions) {
    WbSheet(actions.onDismiss) {
        SheetHead(
            stringResource(R.string.who_is_speaking),
            if (model.current == Speaker.SomeoneElse) stringResource(R.string.line_no_speaker)
            else stringResource(R.string.line_read_in, Wording.possessive(model.current)),
        )
        Column {
            model.choices.forEach { choice ->
                ChoiceRow(
                    Wording.choice(choice.who),
                    choice.selected,
                    { actions.onChoose(choice) },
                    dashed = choice.who == Speaker.SomeoneElse,
                )
            }
            Hairline()
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            QuietLink(
                stringResource(
                    if (model.canListenFromHere) R.string.listen_from_line
                    else R.string.line_not_ready
                ),
                actions.onListenFromHere,
                enabled = model.canListenFromHere,
            )
            if (model.leftOut) QuietLink(stringResource(R.string.read_line_too), actions.onReadToo)
            else QuietLink(stringResource(R.string.leave_line_out), actions.onLeaveOut)
        }
        PlainLink(stringResource(R.string.more_for_line), actions.onMore)
    }
}
