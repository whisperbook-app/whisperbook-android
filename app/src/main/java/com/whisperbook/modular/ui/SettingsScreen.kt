package com.whisperbook.modular.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
 * What Settings shows: what belongs to the whole app (models, the companion, the library). What
 * belongs to one story is on that story's own page, [BookScreen].
 */
internal data class SettingsModel(
    /** A story is open, so Settings offers its tab, "This story", beside the app's. */
    val storyOpen: Boolean,
    /** Size of everything stored on the device, already formatted. */
    val storage: String,
    val showArchived: Boolean,
    val books: List<LibraryBook>,
    val offload: OffloadNote?,
)

internal data class LibraryBook(
    val id: String,
    val title: String,
    val archived: Boolean,
    val current: Boolean,
    /** Being deleted now: no action until it is gone. */
    val deleting: Boolean = false,
)

/**
 * What "Your library" lists: every book that is not archived, then the archived ones while they
 * are shown. The switch to show them is offered only when there is an archived book (since 1.5.33
 * a book is deleted, not archived; books archived before stay until restored or deleted).
 */
internal object LibraryRows {
    fun visible(model: SettingsModel): List<LibraryBook> =
        model.books.filter { !it.archived } + if (model.showArchived) model.books.filter { it.archived } else emptyList()

    fun offersArchived(model: SettingsModel): Boolean = model.books.any { it.archived }
}

/** The server chosen for the next import, and the stages it runs. */
internal data class OffloadNote(val server: String, val cast: Boolean, val voice: Boolean)

internal class SettingsActions(
    val onBack: () -> Unit,
    /** The other tab of Settings: the open story's own. */
    val onStorySettings: () -> Unit,
    val onModels: () -> Unit,
    val onCompanion: () -> Unit,
    val onKeepLocal: () -> Unit,
    val onToggleArchived: () -> Unit,
    /** Opens a book; an archived one is restored first. */
    val onOpenBook: (LibraryBook) -> Unit,
    /** Asks to delete a book for good ([DeleteBookDialog]). */
    val onDelete: (LibraryBook) -> Unit,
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
                SettingsTabs(
                    SettingsTab.App,
                    storyOpen = model.storyOpen,
                    onStory = actions.onStorySettings,
                    onApp = {},
                    Modifier.padding(start = Measure.TextStart, end = Measure.TextEnd, top = Measure.GapSmall),
                )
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

/** The server chosen for the next import, and the way back to the phone. */
@Composable
internal fun OffloadLines(note: OffloadNote, onKeepLocal: () -> Unit) {
    Text(
        stringResource(
            when {
                note.cast && note.voice -> R.string.offload_cast_voice
                note.cast -> R.string.offload_cast
                else -> R.string.offload_voice
            },
            note.server,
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
internal fun Topic(title: String, note: String? = null) {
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

@Composable
private fun Library(model: SettingsModel, actions: SettingsActions) {
    Section(stringResource(R.string.settings_library)) {
        Text(
            stringResource(R.string.settings_storage, model.storage),
            style = Type.Secondary,
            color = wb.soft,
        )
        LibraryRows.visible(model).forEach { book ->
            val state =
                stringResource(
                    when {
                        book.deleting -> R.string.deleting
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
                            .clickable(enabled = !book.deleting, role = Role.Button) { actions.onOpenBook(book) }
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
                    if (!book.deleting) {
                        val label = stringResource(R.string.delete_named, book.title)
                        QuietLink(
                            stringResource(R.string.delete),
                            { actions.onDelete(book) },
                            Modifier.semantics { contentDescription = label },
                            style = Type.Secondary,
                        )
                    }
                }
            }
        }
        if (LibraryRows.offersArchived(model)) {
            Hairline()
            QuietLink(
                stringResource(
                    if (model.showArchived) R.string.hide_archived else R.string.show_archived
                ),
                actions.onToggleArchived,
            )
        }
    }
}

/** Deleting a book is for good and gives its storage back; the dialog says both. */
@Composable
internal fun DeleteBookDialog(title: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    ConfirmDialog(
        title = stringResource(R.string.delete_title),
        text = stringResource(R.string.delete_text, title),
        confirm = stringResource(R.string.delete_confirm),
        dismiss = stringResource(R.string.delete_keep),
        onConfirm = onConfirm,
        onDismiss = onDismiss,
    )
}
