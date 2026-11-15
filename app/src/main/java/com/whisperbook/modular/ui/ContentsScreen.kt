package com.whisperbook.modular.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.text.TextStyle
import com.whisperbook.modular.R

/** What the listener can do in Contents. */
internal class ContentsActions(
    val onBack: () -> Unit,
    /** Tap on a chapter: listening starts there. */
    val onStartHere: (ContentsRow) -> Unit,
    /** Touch and hold on a chapter (or its accessibility action): leave it out. */
    val onLeaveOut: (ContentsRow) -> Unit,
    val onReadToo: (ContentsRow) -> Unit,
    val onEarlier: () -> Unit,
    val onMore: () -> Unit,
)

/**
 * The table of contents: dotted leaders, the margin mark and a heavier title on the listener's
 * chapter, and a plain state for each chapter.
 */
@Composable
internal fun ContentsScreen(
    model: ContentsModel,
    /** For long books shown a page of chapters at a time. */
    hasEarlier: Boolean,
    hasMore: Boolean,
    actions: ContentsActions,
    notice: @Composable () -> Unit,
) {
    Box(Modifier.fillMaxSize().background(wb.bg).windowInsetsPadding(WindowInsets.safeDrawing)) {
        Column(Modifier.fillMaxSize()) {
            BackRow(stringResource(R.string.back_to_story), actions.onBack)
            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = Measure.GapShelf),
            ) {
                item(key = "title") {
                    PageHeader(stringResource(R.string.contents), above = model.bookTitle)
                }
                if (hasEarlier)
                    item(key = "earlier") {
                        QuietLink(
                            stringResource(R.string.earlier_chapters),
                            actions.onEarlier,
                            Modifier.padding(start = Measure.TextStart),
                        )
                    }
                items(model.rows, key = { it.id }) { row ->
                    when (row.state) {
                        is ChapterState.Here -> CurrentRow(row, row.state.ready, actions)
                        ChapterState.LeftOut -> LeftOutRow(row, actions)
                        else -> ChapterRow(row, actions)
                    }
                }
                if (hasMore)
                    item(key = "more") {
                        QuietLink(
                            stringResource(R.string.more_chapters),
                            actions.onMore,
                            Modifier.padding(start = Measure.TextStart),
                        )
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
private fun rowDescription(row: ContentsRow, state: String): String =
    if (row.number != null)
        stringResource(R.string.contents_row_numbered, row.number, row.title, state)
    else stringResource(R.string.contents_row, row.title, state)

/** The number, the title, the dotted leader, and whatever closes the row. */
@Composable
private fun RowLine(
    row: ContentsRow,
    titleStyle: TextStyle,
    titleColor: Color,
    end: @Composable () -> Unit,
) {
    LeaderRow(
        number = {
            Text(
                row.number?.toString().orEmpty(),
                style = Type.Chapter,
                color = wb.soft,
                modifier = Modifier.widthIn(min = Measure.ChapterNumber),
            )
        },
        title = { Text(row.title, style = titleStyle, color = titleColor) },
        end = end,
        modifier = Modifier.fillMaxWidth(),
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChapterRow(row: ContentsRow, actions: ContentsActions) {
    val state = Wording.chapterState(row.state)
    val description = rowDescription(row, state)
    val leaveOut = stringResource(R.string.leave_chapter_out)
    val start = stringResource(R.string.start_from_chapter)
    Box(
        Modifier.fillMaxWidth()
            .heightIn(min = Measure.Row)
            .combinedClickable(
                role = Role.Button,
                onClickLabel = start,
                onLongClickLabel = leaveOut,
                onLongClick = { actions.onLeaveOut(row) },
                onClick = { actions.onStartHere(row) },
            )
            .clearAndSetSemantics {
                contentDescription = description
                customActions =
                    listOf(
                        CustomAccessibilityAction(leaveOut) {
                            actions.onLeaveOut(row)
                            true
                        }
                    )
            }
            .padding(start = Measure.TextStart, end = Measure.TextEnd),
        contentAlignment = Alignment.CenterStart,
    ) {
        RowLine(row, Type.Chapter, wb.ink) {
            Text(state, style = Type.Secondary, color = wb.soft)
        }
    }
}

/** The listener's chapter: the margin mark, a heavier title, "you are here", and what is ready. */
@Composable
private fun CurrentRow(row: ContentsRow, ready: ReadyAudio, actions: ContentsActions) {
    val here = stringResource(R.string.you_are_here)
    val readyLine = Wording.ready(ready, Wording.ReadyPlace.Contents)
    val description = rowDescription(row, "$here. $readyLine")
    val back = stringResource(R.string.back_to_story)
    Box(
        Modifier.fillMaxWidth()
            .heightIn(min = Measure.ChapterCurrentRow)
            .clickable(onClickLabel = back, role = Role.Button, onClick = actions.onBack)
            .clearAndSetSemantics { contentDescription = description }
            .padding(start = Measure.TextStart, end = Measure.TextEnd),
        contentAlignment = Alignment.CenterStart,
    ) {
        Column(
            Modifier.fillMaxWidth().marginMark(wb.accent, Measure.MarkChapter),
            verticalArrangement = Arrangement.spacedBy(Measure.GapHair),
        ) {
            RowLine(row, Type.ChapterCurrent, wb.ink) {
                Text(here, style = Type.Secondary, color = wb.ink)
            }
            Text(
                readyLine,
                style = Type.Secondary,
                color = wb.soft,
                modifier = Modifier.padding(start = Measure.ChapterNumber + Measure.GapRow),
            )
        }
    }
}

/** A chapter left out of the reading: set in the secondary colour, with the way to read it too. */
@Composable
private fun LeftOutRow(row: ContentsRow, actions: ContentsActions) {
    Box(
        Modifier.fillMaxWidth()
            .heightIn(min = Measure.Row)
            .padding(start = Measure.TextStart, end = Measure.TextEnd),
        contentAlignment = Alignment.CenterStart,
    ) {
        RowLine(row, Type.Chapter, wb.soft) {
            QuietLink(
                stringResource(R.string.state_left_out_read_too),
                { actions.onReadToo(row) },
                style = Type.Secondary,
            )
        }
    }
}
