package com.whisperbook.modular.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import com.whisperbook.modular.R

/** What the listener can do in "Add a story". */
internal class AddStoryActions(
    val onLanguage: (String) -> Unit,
    val onChooseFile: () -> Unit,
    val onFromLink: () -> Unit,
    /** Only offered in debug builds. */
    val onSample: (() -> Unit)?,
    /** The listener's tap on the server switch; the only way a route is chosen. */
    val onServer: (Boolean) -> Unit,
    val onDismiss: () -> Unit,
)

/** A paired server that could run this story's models; [chosen] only once the listener tapped. */
internal data class ServerChoice(
    val server: String,
    val cast: Boolean,
    val voice: Boolean,
    val chosen: Boolean,
    /**
     * Whether the server keeps a copy of a story's text: true unless it lists a job retention
     * (Companion 0.3.0 and later hold it only while they prepare it, ADR 0021).
     */
    val keepsCopy: Boolean = true,
)

/**
 * "Add a story": the language the story is written in, then a file or a link. The earlier
 * interface kept these on its first screen; the design's home has one link for them.
 */
@Composable
internal fun AddStorySheet(
    language: String,
    busy: Boolean,
    server: ServerChoice?,
    actions: AddStoryActions,
) {
    WbSheet(actions.onDismiss) {
        SheetHead(stringResource(R.string.add_story), stringResource(R.string.add_language))
        Column {
            ChoiceRow(
                stringResource(R.string.language_english),
                language == "en",
                { actions.onLanguage("en") },
            )
            ChoiceRow(
                stringResource(R.string.language_french),
                language == "fr",
                { actions.onLanguage("fr") },
            )
            Hairline()
        }
        PrimaryButton(
            stringResource(if (busy) R.string.opening_story else R.string.add_choose_file),
            actions.onChooseFile,
            Modifier.fillMaxWidth(),
            enabled = !busy,
        )
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            QuietLink(stringResource(R.string.add_from_link), actions.onFromLink, enabled = !busy)
            actions.onSample?.let {
                QuietLink(stringResource(R.string.add_sample), it, enabled = !busy)
            }
        }
        server?.let { ServerSwitch(it, actions.onServer) }
        Text(
            stringResource(
                if (server?.chosen == true) R.string.add_formats_server else R.string.add_formats
            ),
            style = Type.Secondary,
            color = wb.soft,
        )
    }
}

/** A name the story proposes that is not yet one of its people. */
internal data class NewName(
    val candidateId: String,
    val name: String,
    val chapter: String,
    val evidence: String,
)

/** What "More for this line" shows. */
internal data class LineToolsModel(
    val lineId: String,
    val text: String,
    /** Null while the proposals are being read. */
    val newNames: List<NewName>?,
    /** Why the proposals could not be read, when they could not. */
    val newNamesProblem: String?,
)

internal class LineToolsActions(
    val onEditWords: () -> Unit,
    val onSayAgain: () -> Unit,
    val onLineVoice: () -> Unit,
    val onUseName: (NewName) -> Unit,
    val onDismiss: () -> Unit,
)

/**
 * "More for this line": the passage tools of the earlier interface that the speaker sheet of the
 * design does not show. Behaviour is unchanged.
 */
@Composable
internal fun LineToolsSheet(model: LineToolsModel, actions: LineToolsActions) {
    WbSheet(actions.onDismiss) {
        SheetHead(stringResource(R.string.line_tools_title), null)
        Text(
            model.text,
            style = Type.Note,
            color = wb.soft,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
        Column {
            ToolRow(stringResource(R.string.edit_words), actions.onEditWords)
            ToolRow(stringResource(R.string.say_again), actions.onSayAgain)
            ToolRow(stringResource(R.string.line_voice), actions.onLineVoice)
            Hairline()
        }
        model.newNamesProblem?.let { Text(it, style = Type.Secondary, color = wb.soft) }
        val names = model.newNames
        if (!names.isNullOrEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(Measure.GapTight)) {
                Text(stringResource(R.string.new_names_title), style = Type.RowStrong, color = wb.ink)
                Text(stringResource(R.string.new_names_note), style = Type.Secondary, color = wb.soft)
            }
            Column {
                names.forEach { name ->
                    Hairline()
                    Row(
                        Modifier.fillMaxWidth()
                            .heightIn(min = Measure.Row)
                            .clickable(role = Role.Button) { actions.onUseName(name) }
                            .padding(vertical = Measure.GapText),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Measure.GapItem),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                stringResource(R.string.new_name_row, name.name),
                                style = Type.Row,
                                color = wb.ink,
                            )
                            Text(
                                stringResource(R.string.new_name_evidence, name.chapter, name.evidence),
                                style = Type.Secondary,
                                color = wb.soft,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        UnderlinedText(
                            stringResource(R.string.use_speaker),
                            Type.Secondary,
                            wb.ink,
                        )
                    }
                }
                Hairline()
            }
        }
    }
}

@Composable
private fun ToolRow(label: String, onClick: () -> Unit) {
    Column {
        Hairline()
        Row(
            Modifier.fillMaxWidth()
                .heightIn(min = Measure.Row)
                .clickable(role = Role.Button, onClick = onClick),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, style = Type.Choice, color = wb.ink)
        }
    }
}

/** A plain question with two answers, in the theme: used for the dialogs kept from before. */
@Composable
internal fun ConfirmDialog(
    title: String,
    text: String,
    confirm: String,
    dismiss: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = wb.surface,
        titleContentColor = wb.ink,
        textContentColor = wb.soft,
        title = { Text(title, style = Type.Heading) },
        text = { Text(text, style = Type.Note) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(confirm, style = Type.ButtonSmall) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(dismiss, style = Type.ButtonSmall) } },
    )
}

/** A dialog with one text field and two answers, in the theme. */
@Composable
internal fun FieldDialog(
    title: String,
    note: String?,
    label: String,
    value: String,
    onValue: (String) -> Unit,
    confirm: String,
    confirmEnabled: Boolean,
    fieldEnabled: Boolean,
    singleLine: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = wb.surface,
        titleContentColor = wb.ink,
        textContentColor = wb.soft,
        title = { Text(title, style = Type.Heading) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Measure.GapItem)) {
                if (note != null) Text(note, style = Type.Note)
                OutlinedTextField(
                    value = value,
                    onValueChange = onValue,
                    label = { Text(label) },
                    singleLine = singleLine,
                    minLines = if (singleLine) 1 else 3,
                    maxLines = if (singleLine) 1 else 8,
                    enabled = fieldEnabled,
                    textStyle = Type.Row,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = confirmEnabled) {
                Text(confirm, style = Type.ButtonSmall)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = fieldEnabled) {
                Text(stringResource(R.string.cancel), style = Type.ButtonSmall)
            }
        },
    )
}

/**
 * "Run character and voice models on SERVER": names the server before the listener taps, and says
 * what leaves the phone. Off until tapped.
 */
@Composable
internal fun ServerSwitch(choice: ServerChoice, onChange: (Boolean) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(Measure.GapTight)) {
        Row(
            Modifier.fillMaxWidth()
                .heightIn(min = Measure.Touch)
                .toggleable(value = choice.chosen, role = Role.Switch, onValueChange = onChange)
                .semantics(mergeDescendants = true) {},
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(
                    when {
                        choice.cast && choice.voice -> R.string.server_switch
                        choice.cast -> R.string.server_switch_cast
                        else -> R.string.server_switch_voice
                    },
                    choice.server,
                ),
                style = Type.RowStrong,
                color = wb.ink,
                modifier = Modifier.weight(1f),
            )
            Switch(
                checked = choice.chosen,
                onCheckedChange = null,
                modifier = Modifier.clearAndSetSemantics {},
            )
        }
        Text(
            stringResource(
                if (choice.keepsCopy) R.string.server_switch_note else R.string.server_switch_note_held,
                choice.server,
            ),
            style = Type.Secondary,
            color = wb.soft,
        )
    }
}
