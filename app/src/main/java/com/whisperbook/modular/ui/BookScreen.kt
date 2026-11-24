package com.whisperbook.modular.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.whisperbook.modular.R

/** What belongs to the open story alone: shown inside it, reached from the reading page. */
internal data class StorySettings(
    val title: String,
    val french: Boolean,
    val legacyWarning: String?,
    /** The preparation's state as its status file gives it: "", "preparing", "waiting", "error", "ready". */
    val preparationState: String,
    val preparationMessage: String,
    /** The preparation's own step and count, when it gives one. */
    val progress: Progress?,
    val chapters: List<ChapterToggle>,
    val chaptersPaged: Boolean,
    val chaptersHasMore: Boolean,
    val corrections: List<CorrectionRow>,
    val correctionsPaged: Boolean,
    val correctionsHasMore: Boolean,
    val setAside: List<SetAside>,
    /** A long book, opened one part at a time. */
    val longBook: Boolean,
    val hasNextPart: Boolean,
    val allPeopleShown: Boolean,
    /** Where this story's characters or voices come from, when a server runs them. */
    val server: ServerLine? = null,
)

/** A server that runs a stage of this story; [voice] says Voice, else Cast alone. */
internal data class ServerLine(val server: String, val voice: Boolean)

internal data class ChapterToggle(val id: String, val title: String, val included: Boolean)

internal data class CorrectionRow(
    val id: String,
    val kind: String,
    /** The correction's placement as the Conductor reports it; null once it is undone. */
    val placement: String?,
    val quote: String,
    val newText: String?,
    val active: Boolean,
)

/** Text the cleanup kept out of the story, shown for review. */
internal data class SetAside(val role: String, val text: String)

internal class BookActions(
    val onBack: () -> Unit,
    /** The other tab of Settings: the whole app's. */
    val onAppSettings: () -> Unit,
    val onPrepare: () -> Unit,
    val onChapter: (ChapterToggle, Boolean) -> Unit,
    val onFirstChapters: () -> Unit,
    val onMoreChapters: () -> Unit,
    val onUndoCorrection: (CorrectionRow) -> Unit,
    val onFirstCorrections: () -> Unit,
    val onMoreCorrections: () -> Unit,
    val onRevealPeople: () -> Unit,
    val onPartNarration: () -> Unit,
    val onPartText: () -> Unit,
    val onPartNext: () -> Unit,
)

/** The story's own page: its narration, chapters, changes, cleanup, people and parts. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BookScreen(
    story: StorySettings,
    actions: BookActions,
    notice: @Composable () -> Unit,
) {
    Box(Modifier.fillMaxSize().background(wb.bg).windowInsetsPadding(WindowInsets.safeDrawing)) {
        Column(Modifier.fillMaxSize()) {
            BackRow(stringResource(R.string.back_to_story), actions.onBack)
            Column(
                Modifier.fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = Measure.GapShelf)
            ) {
                SettingsTabs(
                    SettingsTab.Story,
                    storyOpen = true,
                    onStory = {},
                    onApp = actions.onAppSettings,
                    Modifier.padding(start = Measure.TextStart, end = Measure.TextEnd, top = Measure.GapSmall),
                )
                PageHeader(
                    story.title,
                    below =
                        stringResource(
                            if (story.french) R.string.story_language_fr
                            else R.string.story_language_en
                        ),
                )
                Column(
                    Modifier.padding(start = Measure.TextStart, end = Measure.TextEnd),
                    verticalArrangement = Arrangement.spacedBy(Measure.GapSmall),
                ) {
                    story.legacyWarning?.let { Text(it, style = Type.Secondary, color = wb.ink) }
                    story.server?.let {
                        Text(
                            stringResource(
                                if (it.voice) R.string.story_voices_from
                                else R.string.story_characters_from,
                                it.server,
                            ),
                            style = Type.Secondary,
                            color = wb.soft,
                        )
                    }
                    Narration(story, actions)
                    Chapters(story, actions)
                    Changes(story, actions)

                    Topic(
                        stringResource(R.string.settings_cleanup),
                        stringResource(R.string.settings_cleanup_note),
                    )
                    if (story.setAside.isEmpty())
                        Text(
                            stringResource(R.string.cleanup_none),
                            style = Type.Secondary,
                            color = wb.soft,
                        )
                    story.setAside.forEach { block ->
                        Text(block.role.replace('_', ' '), style = Type.Secondary, color = wb.soft)
                        Text(block.text, style = Type.Note, color = wb.ink)
                    }

                    Topic(stringResource(R.string.settings_people))
                    if (story.allPeopleShown)
                        Text(
                            stringResource(R.string.reveal_people_on),
                            style = Type.Secondary,
                            color = wb.soft,
                        )
                    else
                        QuietLink(
                            stringResource(
                                if (story.longBook) R.string.reveal_people_part
                                else R.string.reveal_people
                            ),
                            actions.onRevealPeople,
                        )

                    if (story.longBook) {
                        Topic(
                            stringResource(R.string.settings_parts),
                            stringResource(R.string.settings_parts_note),
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(Measure.GapCard)) {
                            QuietLink(
                                stringResource(R.string.part_narration),
                                actions.onPartNarration,
                            )
                            QuietLink(stringResource(R.string.part_text), actions.onPartText)
                            if (story.hasNextPart)
                                QuietLink(stringResource(R.string.part_next), actions.onPartNext)
                        }
                    }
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
private fun Narration(story: StorySettings, actions: BookActions) {
    Topic(stringResource(R.string.settings_preparation))
    // While it works: the card, as on the shelf. Otherwise what it last said, and the way to start it.
    if (story.preparationState == "preparing")
        WorkCard(
            story.preparationMessage,
            story.progress,
            Modifier.padding(top = Measure.GapSmall),
        )
    else if (story.preparationMessage.isNotBlank())
        Text(
            story.preparationMessage,
            style = Type.Secondary,
            color = if (story.preparationState == "error") wb.ink else wb.soft,
        )
    if (story.preparationState != "preparing" && story.preparationState != "waiting")
        QuietLink(
            stringResource(
                if (story.preparationState == "error") R.string.try_preparing_again
                else R.string.prepare_narration
            ),
            actions.onPrepare,
        )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Chapters(story: StorySettings, actions: BookActions) {
    Topic(
        stringResource(R.string.settings_chapters),
        stringResource(R.string.settings_chapters_note),
    )
    story.chapters.forEach { chapter ->
        Row(
            Modifier.fillMaxWidth().heightIn(min = Measure.Touch),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Measure.GapItem),
        ) {
            Text(
                chapter.title,
                style = Type.Row,
                color = if (chapter.included) wb.ink else wb.soft,
                modifier = Modifier.weight(1f),
            )
            val label = chapter.title
            Switch(
                checked = chapter.included,
                onCheckedChange = { actions.onChapter(chapter, it) },
                modifier = Modifier.semantics { contentDescription = label },
            )
        }
    }
    if (story.chaptersPaged)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Measure.GapCard)) {
            QuietLink(stringResource(R.string.first_chapters), actions.onFirstChapters)
            if (story.chaptersHasMore)
                QuietLink(stringResource(R.string.more_chapters), actions.onMoreChapters)
        }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Changes(story: StorySettings, actions: BookActions) {
    Topic(stringResource(R.string.settings_changes))
    if (story.correctionsPaged)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(Measure.GapCard)) {
            QuietLink(stringResource(R.string.first_corrections), actions.onFirstCorrections)
            if (story.correctionsHasMore)
                QuietLink(stringResource(R.string.more_corrections), actions.onMoreCorrections)
        }
    if (story.corrections.isEmpty())
        Text(stringResource(R.string.changes_none), style = Type.Secondary, color = wb.soft)
    story.corrections.forEach { correction ->
        Column(verticalArrangement = Arrangement.spacedBy(Measure.GapTight)) {
            Hairline()
            Text(
                stringResource(
                    R.string.correction_row,
                    correction.kind.replaceFirstChar { it.uppercase() },
                    correction.placement ?: stringResource(R.string.correction_undone),
                ),
                style = Type.RowStrong,
                color = wb.ink,
                modifier = Modifier.padding(top = Measure.GapSmall),
            )
            Text(
                correction.quote,
                style = Type.Secondary,
                color = wb.soft,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            correction.newText?.let {
                Text(
                    stringResource(R.string.correction_new_text, it),
                    style = Type.Secondary,
                    color = wb.ink,
                )
            }
            if (correction.active)
                QuietLink(
                    stringResource(R.string.undo_correction),
                    { actions.onUndoCorrection(correction) },
                )
        }
    }
}
