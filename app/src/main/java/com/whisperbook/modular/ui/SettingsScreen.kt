package com.whisperbook.modular.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.whisperbook.modular.R

/**
 * What Settings shows: every capability of the earlier interface that the design has no screen
 * for, unchanged in behaviour.
 */
internal data class SettingsModel(
    /** Size of everything stored on the device, already formatted. */
    val storage: String,
    val showArchived: Boolean,
    val books: List<LibraryBook>,
    val offload: OffloadNote?,
    val story: StorySettings?,
)

internal data class LibraryBook(
    val id: String,
    val title: String,
    val archived: Boolean,
    val current: Boolean,
)

/** The companion chosen for the next import. */
internal data class OffloadNote(val endpoint: String, val remoteBook: String, val neuralCast: Boolean)

internal data class StorySettings(
    val title: String,
    val french: Boolean,
    val legacyWarning: String?,
    /** The preparation's state as its status file gives it: "", "preparing", "error", "ready". */
    val preparationState: String,
    val preparationMessage: String,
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
)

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

internal class SettingsActions(
    val onBack: () -> Unit,
    val onModels: () -> Unit,
    val onCompanion: () -> Unit,
    val onKeepLocal: () -> Unit,
    val onToggleArchived: () -> Unit,
    val onOpenBook: (LibraryBook) -> Unit,
    val onArchive: (LibraryBook) -> Unit,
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

@Composable
internal fun SettingsScreen(
    model: SettingsModel,
    actions: SettingsActions,
    notice: @Composable () -> Unit,
) {
    Box(Modifier.fillMaxSize().background(wb.bg).windowInsetsPadding(WindowInsets.safeDrawing)) {
        Column(Modifier.fillMaxSize()) {
            BackRow(stringResource(R.string.back_to_stories), actions.onBack)
            Column(
                Modifier.fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = Measure.GapShelf)
            ) {
                PageHeader(stringResource(R.string.settings_title))
                Column(
                    Modifier.padding(start = Measure.TextStart, end = Measure.TextEnd),
                    verticalArrangement = Arrangement.spacedBy(Measure.GapSection),
                ) {
                    Section(null) {
                        SettingRow(
                            stringResource(R.string.settings_models),
                            stringResource(R.string.settings_models_note),
                            actions.onModels,
                        )
                        SettingRow(
                            stringResource(R.string.settings_companion),
                            stringResource(R.string.settings_companion_note),
                            actions.onCompanion,
                        )
                        model.offload?.let { OffloadLines(it, actions.onKeepLocal) }
                    }
                    model.story?.let { Story(it, actions) }
                    Library(model, actions)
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

/** The companion chosen for the next import, in the earlier interface's own words. */
@Composable
internal fun OffloadLines(note: OffloadNote, onKeepLocal: () -> Unit) {
    Text(
        stringResource(
            if (note.neuralCast) R.string.offload_neural else R.string.offload_structural,
            note.endpoint,
            note.remoteBook,
        ),
        style = Type.Secondary,
        color = wb.soft,
    )
    QuietLink(stringResource(R.string.offload_keep_local), onKeepLocal)
}

@Composable
private fun Section(title: String?, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(Measure.GapSmall)) {
        if (title != null)
            Text(
                title,
                style = Type.Heading,
                color = wb.ink,
                modifier = Modifier.semantics { heading() },
            )
        content()
    }
}

@Composable
private fun Topic(title: String, note: String? = null) {
    Column(
        Modifier.padding(top = Measure.GapItem),
        verticalArrangement = Arrangement.spacedBy(Measure.GapTight),
    ) {
        Text(
            title,
            style = Type.RowStrong,
            color = wb.ink,
            modifier = Modifier.semantics { heading() },
        )
        if (note != null) Text(note, style = Type.Secondary, color = wb.soft)
    }
}

@Composable
private fun SettingRow(title: String, note: String?, onClick: () -> Unit) {
    Column {
        Hairline()
        Column(
            Modifier.fillMaxWidth()
                .heightIn(min = Measure.ShelfRow)
                .clickable(role = Role.Button, onClick = onClick)
                .padding(vertical = Measure.GapRow),
            verticalArrangement = Arrangement.spacedBy(Measure.GapHair, Alignment.CenterVertically),
        ) {
            Text(title, style = Type.Row, color = wb.ink)
            if (note != null) Text(note, style = Type.Secondary, color = wb.soft)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Story(story: StorySettings, actions: SettingsActions) {
    Section(stringResource(R.string.settings_story)) {
        Text(story.title, style = Type.Row, color = wb.ink)
        Text(
            stringResource(
                if (story.french) R.string.story_language_fr else R.string.story_language_en
            ),
            style = Type.Secondary,
            color = wb.soft,
        )
        story.legacyWarning?.let { Text(it, style = Type.Secondary, color = wb.ink) }

        Topic(stringResource(R.string.settings_preparation))
        if (story.preparationMessage.isNotBlank())
            Text(
                story.preparationMessage,
                style = Type.Secondary,
                color = if (story.preparationState == "error") wb.ink else wb.soft,
            )
        if (story.preparationState != "preparing")
            QuietLink(
                stringResource(
                    if (story.preparationState == "error") R.string.try_preparing_again
                    else R.string.prepare_narration
                ),
                actions.onPrepare,
            )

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

        Topic(
            stringResource(R.string.settings_cleanup),
            stringResource(R.string.settings_cleanup_note),
        )
        if (story.setAside.isEmpty())
            Text(stringResource(R.string.cleanup_none), style = Type.Secondary, color = wb.soft)
        story.setAside.forEach { block ->
            Text(block.role.replace('_', ' '), style = Type.Secondary, color = wb.soft)
            Text(block.text, style = Type.Note, color = wb.ink)
        }

        Topic(stringResource(R.string.settings_people))
        if (story.allPeopleShown)
            Text(stringResource(R.string.reveal_people_on), style = Type.Secondary, color = wb.soft)
        else
            QuietLink(
                stringResource(
                    if (story.longBook) R.string.reveal_people_part else R.string.reveal_people
                ),
                actions.onRevealPeople,
            )

        if (story.longBook) {
            Topic(
                stringResource(R.string.settings_parts),
                stringResource(R.string.settings_parts_note),
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(Measure.GapCard)) {
                QuietLink(stringResource(R.string.part_narration), actions.onPartNarration)
                QuietLink(stringResource(R.string.part_text), actions.onPartText)
                if (story.hasNextPart)
                    QuietLink(stringResource(R.string.part_next), actions.onPartNext)
            }
        }
    }
}

@Composable
private fun Library(model: SettingsModel, actions: SettingsActions) {
    Section(stringResource(R.string.settings_library)) {
        Text(
            stringResource(R.string.settings_storage, model.storage),
            style = Type.Secondary,
            color = wb.soft,
        )
        model.books.forEach { book ->
            val state =
                stringResource(
                    when {
                        book.archived -> R.string.archived_restore
                        book.current -> R.string.book_current
                        else -> R.string.book_saved
                    }
                )
            Column {
                Hairline()
                Row(
                    Modifier.fillMaxWidth().heightIn(min = Measure.ShelfRow),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Measure.GapItem),
                ) {
                    Column(
                        Modifier.weight(1f)
                            .heightIn(min = Measure.Touch)
                            .clickable(role = Role.Button) { actions.onOpenBook(book) }
                            .padding(vertical = Measure.GapSmall),
                        verticalArrangement =
                            Arrangement.spacedBy(Measure.GapHair, Alignment.CenterVertically),
                    ) {
                        Text(
                            book.title,
                            style = Type.Row,
                            color = wb.ink,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(state, style = Type.Secondary, color = wb.soft)
                    }
                    if (!book.archived) {
                        val label = stringResource(R.string.archive_named, book.title)
                        QuietLink(
                            stringResource(R.string.archive),
                            { actions.onArchive(book) },
                            Modifier.semantics { contentDescription = label },
                            style = Type.Secondary,
                        )
                    }
                }
            }
        }
        Hairline()
        QuietLink(
            stringResource(
                if (model.showArchived) R.string.hide_archived else R.string.show_archived
            ),
            actions.onToggleArchived,
        )
    }
}
