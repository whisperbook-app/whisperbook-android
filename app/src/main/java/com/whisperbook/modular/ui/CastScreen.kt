package com.whisperbook.modular.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.whisperbook.modular.R
import com.whisperbook.modular.SamePerson

/** What the listener can do among the people of the story. */
internal class CastActions(
    val onBack: () -> Unit,
    /** Tap on a person: choose the voice they speak in. */
    val onChooseVoice: (CastRow) -> Unit,
    val onHear: (CastRow) -> Unit,
    /** "Same person": the described person is the named one. */
    val onSamePerson: (CastRow) -> Unit,
    /** "Not the same": the question is not asked again. */
    val onNotSame: (CastRow) -> Unit,
    val onFirst: () -> Unit,
    val onMore: () -> Unit,
    /** "Not the same person": a confirmed description goes back to its own voice. */
    val onUndoSamePerson: (CastRow, SamePerson.Also) -> Unit = { _, _ -> },
)

/**
 * "The people in this story": the storyteller, then those the listener has met, each with the
 * voice they speak in. The person speaking now carries the margin mark and a heavier name.
 */
@Composable
internal fun CastScreen(
    model: CastModel,
    /** For long books shown a page of people at a time. */
    hasEarlier: Boolean,
    hasMore: Boolean,
    actions: CastActions,
    notice: @Composable () -> Unit,
) {
    Box(Modifier.fillMaxSize().background(wb.bg).windowInsetsPadding(WindowInsets.safeDrawing)) {
        Column(Modifier.fillMaxSize()) {
            BackRow(stringResource(R.string.back_to_story), actions.onBack)
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding =
                    PaddingValues(
                        start = Measure.TextStart,
                        end = Measure.ListEnd,
                        bottom = Measure.GapShelf,
                    ),
            ) {
                item(key = "title") {
                    PageHeader(
                        stringResource(R.string.people_title),
                        Modifier.padding(end = Measure.TextEnd - Measure.ListEnd),
                        below = stringResource(R.string.people_note),
                        inset = false,
                    )
                }
                items(model.rows, key = { it.id }) { row ->
                    PersonRow(row, last = row === model.rows.last(), actions)
                }
                if (hasEarlier)
                    item(key = "first") {
                        QuietLink(stringResource(R.string.first_people), actions.onFirst)
                    }
                if (hasMore)
                    item(key = "more") {
                        QuietLink(stringResource(R.string.more_people), actions.onMore)
                    }
            }
        }
        Box(
            Modifier.align(Alignment.BottomCenter)
                .padding(horizontal = Measure.PlayerSide, vertical = Measure.PlayerBottom)
        ) {
            notice()
        }
    }
}

@Composable
private fun PersonRow(row: CastRow, last: Boolean, actions: CastActions) {
    val name = Wording.name(row.who)
    val voice =
        when {
            row.who == Speaker.Storyteller ->
                row.voiceName?.let { stringResource(R.string.storyteller_voice, it) }
                    ?: stringResource(R.string.storyteller_no_voice)
            row.speakingNow ->
                row.voiceName?.let { stringResource(R.string.speaking_now_voice, it) }
                    ?: stringResource(R.string.speaking_now)
            else ->
                row.voiceName?.let { stringResource(R.string.voice_called, it) }
                    ?: stringResource(R.string.no_voice_yet)
        }
    val chooseVoice = stringResource(R.string.choose_voice_action)
    Column {
        Row(
            Modifier.fillMaxWidth()
                .marginMark(wb.accent, Measure.MarkPerson, show = row.speakingNow)
                .padding(vertical = Measure.PersonRowPad),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Measure.GapRow),
        ) {
            Column(
                Modifier.weight(1f)
                    .heightIn(min = Measure.Touch)
                    .clip(Shapes.Link)
                    .clickable(onClickLabel = chooseVoice, role = Role.Button) {
                        actions.onChooseVoice(row)
                    },
                verticalArrangement = Arrangement.spacedBy(Measure.GapHair, Alignment.CenterVertically),
            ) {
                Text(
                    name,
                    style = if (row.speakingNow) Type.PersonSpeaking else Type.Person,
                    color = wb.ink,
                )
                Text(voice, style = Type.Secondary, color = wb.soft)
            }
            if (row.sampleLineId != null) {
                val hear = stringResource(R.string.hear_voice, Wording.possessive(row.who))
                Box(
                    Modifier.size(Measure.Touch)
                        .clip(CircleShape)
                        .border(Measure.Hairline, wb.leader, CircleShape)
                        .clickable(role = Role.Button) { actions.onHear(row) }
                        .semantics { contentDescription = hear },
                    contentAlignment = Alignment.Center,
                ) {
                    PlayGlyph(wb.ink, Modifier.size(Measure.HearGlyph))
                }
            }
        }
        row.samePerson?.let { ask ->
            Column(
                Modifier.fillMaxWidth().padding(bottom = Measure.GapItem),
                verticalArrangement = Arrangement.spacedBy(Measure.GapTight),
            ) {
                Text(
                    stringResource(R.string.same_person_question, ask.namedName),
                    style = Type.Note,
                    color = wb.ink,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(Measure.GapParagraph)) {
                    QuietLink(stringResource(R.string.same_person_yes), { actions.onSamePerson(row) })
                    PlainLink(stringResource(R.string.same_person_no), { actions.onNotSame(row) })
                }
                Text(
                    stringResource(R.string.same_person_later_lines, ask.namedName),
                    style = Type.Secondary,
                    color = wb.soft,
                )
            }
        }
        row.alsoSpeaksAs.forEach { also ->
            Column(
                Modifier.fillMaxWidth().padding(bottom = Measure.GapItem),
                verticalArrangement = Arrangement.spacedBy(Measure.GapTight),
            ) {
                Text(
                    stringResource(R.string.same_person_undo_line, also.label),
                    style = Type.Secondary,
                    color = wb.soft,
                )
                PlainLink(stringResource(R.string.same_person_undo), { actions.onUndoSamePerson(row, also) })
            }
        }
        if (!last) Hairline()
    }
}

/** What the listener can do in a voice sheet. */
internal class VoiceActions(
    val onChoose: (VoiceChoice) -> Unit,
    val onPrepare: () -> Unit,
    val onDismiss: () -> Unit,
    /** Auditions a voice with a short ephemeral `voice.preview` sample (Contracts v2.0). */
    val onPreview: ((VoiceChoice) -> Unit)? = null,
)

/** One of the book's offline voices. */
internal data class VoiceChoice(
    val id: String,
    val name: String,
    /** The engine behind the voice, as the book records it; null when it records none. */
    val engine: String?,
    /** The voice's place in the book's list, counted from one. */
    val number: Int,
    val selected: Boolean,
    /** Its name and measured traits, for the voices [VoiceNames] knows. */
    val named: VoiceNames.Named? = null,
)

/** The voices a person (or one line) can speak in: the book's own offline voices. */
@Composable
internal fun VoiceSheet(
    title: String,
    voices: List<VoiceChoice>,
    actions: VoiceActions,
    previewingVoiceId: String? = null,
) {
    WbSheet(actions.onDismiss) {
        SheetHead(title, stringResource(R.string.voice_note))
        if (voices.isEmpty()) {
            Text(stringResource(R.string.voices_none), style = Type.Note, color = wb.ink)
            PrimaryButton(
                stringResource(R.string.prepare_narration),
                actions.onPrepare,
                Modifier.fillMaxWidth(),
            )
        } else
            Column {
                voices.forEach { voice ->
                    val note =
                        voice.named?.let { Wording.voiceTraits(it) }
                            ?: stringResource(
                                R.string.voice_offline,
                                voice.engine ?: stringResource(R.string.voice_numbered, voice.number),
                            )
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Measure.GapSmall),
                    ) {
                        Box(Modifier.weight(1f)) {
                            ChoiceRow(
                                voice.name,
                                voice.selected,
                                { actions.onChoose(voice) },
                                note = note,
                            )
                        }
                        if (actions.onPreview != null) {
                            val busyThis = previewingVoiceId == voice.id
                            PlainLink(
                                text = if (busyThis) "…" else "Hear",
                                onClick = { if (previewingVoiceId == null) actions.onPreview.invoke(voice) },
                            )
                        }
                    }
                }
                Hairline()
            }
    }
}
