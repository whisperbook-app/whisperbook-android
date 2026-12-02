package com.whisperbook.modular.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.whisperbook.modular.R

/**
 * What "Your library" shows: every saved book, with its storage and the way to delete it. It was the
 * foot of Settings until the owner asked for the library and the settings apart (2026-11-23); it is
 * now its own page, reached from the shelf.
 */
internal data class LibraryModel(
    /** Size of everything stored on the device, already formatted. */
    val storage: String,
    val showArchived: Boolean,
    val books: List<LibraryBook>,
)

internal data class LibraryBook(
    val id: String,
    val title: String,
    /** The author the file name gives apart, when it gives one (bookName). */
    val author: String? = null,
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
    fun visible(model: LibraryModel): List<LibraryBook> =
        model.books.filter { !it.archived } +
            if (model.showArchived) model.books.filter { it.archived } else emptyList()

    fun offersArchived(model: LibraryModel): Boolean = model.books.any { it.archived }
}

internal class LibraryActions(
    val onBack: () -> Unit,
    val onAddStory: () -> Unit,
    val onToggleArchived: () -> Unit,
    /** Opens a book; an archived one is restored first. */
    val onOpenBook: (LibraryBook) -> Unit,
    /** Asks to delete a book for good ([DeleteBookDialog]). */
    val onDelete: (LibraryBook) -> Unit,
)

@Composable
internal fun LibraryScreen(model: LibraryModel, actions: LibraryActions, notice: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().background(wb.bg).windowInsetsPadding(WindowInsets.safeDrawing)) {
        Column(Modifier.fillMaxSize()) {
            BackRow(stringResource(R.string.back_to_stories), actions.onBack)
            Column(
                Modifier.fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = Measure.GapShelf)
            ) {
                PageHeader(
                    stringResource(R.string.settings_library),
                    below = stringResource(R.string.settings_storage, model.storage),
                )
                Column(
                    Modifier.padding(start = Measure.TextStart, end = Measure.TextEnd),
                    verticalArrangement = Arrangement.spacedBy(Measure.GapSmall),
                ) {
                    val rows = LibraryRows.visible(model)
                    if (rows.isEmpty())
                        Text(
                            stringResource(R.string.library_empty),
                            style = Type.Note,
                            color = wb.soft,
                        )
                    rows.forEach { BookRow(it, actions) }
                    if (LibraryRows.offersArchived(model)) {
                        Hairline()
                        QuietLink(
                            stringResource(
                                if (model.showArchived) R.string.hide_archived else R.string.show_archived
                            ),
                            actions.onToggleArchived,
                        )
                    }
                    Hairline()
                    QuietLink(stringResource(R.string.add_story), actions.onAddStory)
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
private fun BookRow(book: LibraryBook, actions: LibraryActions) {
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
                verticalArrangement = Arrangement.spacedBy(Measure.GapHair, Alignment.CenterVertically),
            ) {
                Text(
                    book.title,
                    style = Type.Row,
                    color = wb.ink,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    listOfNotNull(book.author, state).joinToString(" · "),
                    style = Type.Secondary,
                    color = wb.soft,
                )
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
