package com.whisperbook.modular.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import com.whisperbook.modular.ReaderToolsViewModel

/**
 * Conductor v2 Bookmarks & Notes sheet: view saved bookmarks, add a bookmark at the current
 * sentence with an optional note, jump to any bookmark, or remove bookmarks.
 */
@Composable
internal fun BookmarksSheet(
    bookmarks: List<ReaderToolsViewModel.BookmarkItem>,
    currentQuote: String?,
    onAdd: (note: String?) -> Unit,
    onDelete: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var note by remember { mutableStateOf("") }
    WbSheet(onDismiss) {
        SheetHead(
            title = "Bookmarks",
            note =
                if (bookmarks.isEmpty()) "Save places and notes in this book."
                else "${bookmarks.size} saved bookmark${if (bookmarks.size == 1) "" else "s"}",
        )
        if (!currentQuote.isNullOrBlank()) {
            Column(verticalArrangement = Arrangement.spacedBy(Measure.GapSmall)) {
                Text(
                    "Current passage: \"${currentQuote.take(90)}\"",
                    style = Type.Secondary,
                    color = wb.soft,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text("Optional note") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    textStyle = Type.Row,
                )
                PrimaryButton(
                    text = "Save bookmark here",
                    onClick = {
                        onAdd(note.trim().takeIf { it.isNotEmpty() })
                        note = ""
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        if (bookmarks.isEmpty()) {
            Text("No bookmarks yet.", style = Type.Note, color = wb.soft)
        } else {
            Column {
                bookmarks.forEach { item ->
                    Hairline()
                    Row(
                        Modifier.fillMaxWidth()
                            .heightIn(min = Measure.Row)
                            .padding(vertical = Measure.GapSmall),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Measure.GapItem),
                    ) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Measure.GapHair)) {
                            Text(
                                item.quote,
                                style = Type.Row,
                                color = wb.ink,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            item.note?.let { Text(it, style = Type.Secondary, color = wb.accent) }
                        }
                        PlainLink("Remove", { onDelete(item.id) })
                    }
                }
                Hairline()
            }
        }
    }
}

/**
 * Full-book search sheet: searches chapters and passages off the main thread and jumps directly to
 * any matching passage or chapter.
 */
@Composable
internal fun SearchSheet(
    query: String,
    onQueryChange: (String) -> Unit,
    results: List<ReaderToolsViewModel.SearchMatch>,
    onSelect: (ReaderToolsViewModel.SearchMatch) -> Unit,
    onDismiss: () -> Unit,
) {
    WbSheet(onDismiss) {
        SheetHead(
            title = "Search this story",
            note = "Find words, characters, or scenes across every chapter.",
        )
        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            label = { Text("Search text") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            textStyle = Type.Row,
        )
        when {
            query.trim().length < 2 ->
                Text("Type at least 2 characters to search.", style = Type.Secondary, color = wb.soft)
            results.isEmpty() ->
                Text("No passages matched \"$query\".", style = Type.Note, color = wb.soft)
            else ->
                Column {
                    results.forEach { match ->
                        Hairline()
                        Column(
                            Modifier.fillMaxWidth()
                                .heightIn(min = Measure.Row)
                                .clickable(role = Role.Button) { onSelect(match) }
                                .padding(vertical = Measure.GapSmall),
                            verticalArrangement = Arrangement.spacedBy(Measure.GapHair),
                        ) {
                            Text(match.chapterTitle, style = Type.Eyebrow, color = wb.accent)
                            Text(
                                match.snippet,
                                style = Type.Note,
                                color = wb.ink,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Hairline()
                }
        }
    }
}
