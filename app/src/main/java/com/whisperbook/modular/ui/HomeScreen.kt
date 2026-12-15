package com.whisperbook.modular.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.whisperbook.modular.R

/** What the listener can do from "Your stories". */
internal class HomeActions(
    val onContinue: () -> Unit,
    val onOpenStory: (String) -> Unit,
    val onAddStory: () -> Unit,
    /** Every saved book, apart from Settings since the owner asked (2026-11-23). */
    val onLibrary: () -> Unit,
    val onSettings: () -> Unit,
    val onStopArriving: (String) -> Unit,
    val onRetryArriving: (String) -> Unit,
    /** Pauses the current story's preparation at once (GenerationPause). */
    val onPausePreparation: () -> Unit = {},
    /** Lifts that pause: the preparation carries on from the passages already recorded. */
    val onResumePreparation: () -> Unit = {},
)

/**
 * "Your stories": the greeting with the library and Settings beside it, the current book beside its title, its
 * preparation's card while it gets ready, "Continue the story", and the shelf as plain rows with "Add a
 * story" at its head. Settings and "Add a story" stay at the top however many books the shelf holds
 * (the owner, 2026-11-23: with several books, Settings was pushed out of sight at the foot).
 */
@Composable
internal fun HomeScreen(model: HomeModel, actions: HomeActions, notice: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().background(wb.bg).windowInsetsPadding(WindowInsets.safeDrawing)) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            Column(
                Modifier.fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .heightIn(min = maxHeight)
                    .padding(
                        start = Measure.PageSide,
                        end = Measure.PageSide,
                        top = Measure.PageTop,
                        bottom = Measure.PageBottom,
                    ),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Column {
                    val current = model.current
                    Column(verticalArrangement = Arrangement.spacedBy(Measure.GapText)) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(model.greeting, style = Type.Label, color = wb.soft)
                            Row(Modifier.offset(x = Measure.GapItem)) {
                                LibraryButton(actions.onLibrary)
                                SettingsButton(actions.onSettings)
                            }
                        }
                        Text(
                            stringResource(
                                when {
                                    current?.finished == true -> R.string.home_again
                                    current?.started == true -> R.string.home_go_on
                                    else -> R.string.home_begin
                                }
                            ),
                            style = Type.Display,
                            color = wb.ink,
                            modifier = Modifier.semantics { heading() },
                        )
                    }
                    model.arriving?.let {
                        Gap(Measure.GapBlock)
                        Arriving(it, actions, model.opening)
                    }
                    if (current != null) {
                        Gap(Measure.GapSection)
                        CurrentStoryBlock(current)
                        current.progress?.let {
                            Gap(Measure.GapCard)
                            WorkCard(current.step, it) {
                                QuietLink(
                                    stringResource(R.string.pause_preparation),
                                    actions.onPausePreparation,
                                )
                            }
                        }
                        if (current.paused) {
                            Gap(Measure.GapCard)
                            Text(
                                stringResource(R.string.preparation_paused),
                                style = Type.Secondary,
                                color = wb.soft,
                            )
                            QuietLink(
                                stringResource(R.string.resume_preparation),
                                actions.onResumePreparation,
                            )
                        }
                        Gap(Measure.GapBlock)
                        PrimaryButton(
                            stringResource(
                                when {
                                    current.finished -> R.string.hear_again
                                    current.started -> R.string.continue_story
                                    else -> R.string.begin_story
                                }
                            ),
                            actions.onContinue,
                            Modifier.fillMaxWidth(),
                        )
                    } else if (model.arriving == null) {
                        Gap(Measure.GapItem)
                        Text(
                            stringResource(R.string.home_begin_note),
                            style = Type.Note,
                            color = wb.soft,
                        )
                    }
                    if (model.shelf.isNotEmpty()) {
                        Gap(Measure.GapShelf)
                        Row(
                            Modifier.fillMaxWidth().padding(bottom = Measure.GapTight),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                stringResource(
                                    if (current != null) R.string.also_on_shelf
                                    else R.string.on_your_shelf
                                ),
                                style = Type.Label,
                                color = wb.soft,
                                modifier = Modifier.semantics { heading() },
                            )
                            AddStory(model.opening, actions.onAddStory)
                        }
                        model.shelf.forEach { ShelfRow(it, actions.onOpenStory) }
                        Hairline()
                    }
                }
                Column(
                    Modifier.fillMaxWidth().padding(top = Measure.GapBlock),
                    verticalArrangement = Arrangement.spacedBy(Measure.GapItem),
                ) {
                    notice()
                    // With no shelf, the page is short: "Add a story" stays at its foot.
                    if (model.shelf.isEmpty()) AddStory(model.opening, actions.onAddStory)
                }
            }
        }
    }
}

/** "Add a story", or while a file or a link is being opened, that it is. */
@Composable
private fun AddStory(opening: Boolean, onAdd: () -> Unit) {
    if (opening)
        Box(Modifier.heightIn(min = Measure.Touch), contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.opening_story), style = Type.Link, color = wb.soft)
        }
    else QuietLink(stringResource(R.string.add_story), onAdd)
}

/** The current book: its small cloth cover, and beside it the title, the chapter, what is ready. */
@Composable
private fun CurrentStoryBlock(story: CurrentStory) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Measure.GapCard),
    ) {
        BookCover(story.title, story.cloth, ribbon = story.started)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Measure.GapTight)) {
            Text(story.title, style = Type.BookTitle, color = wb.ink)
            story.author?.let { Text(it, style = Type.Note, color = wb.soft) }
            story.chapter?.let {
                Text(Wording.chapterLine(it), style = Type.Note, color = wb.soft)
            }
            Text(
                if (story.finished) stringResource(R.string.heard_to_end)
                else Wording.ready(story.ready, Wording.ReadyPlace.Home),
                style = Type.Note,
                color = wb.soft,
            )
        }
    }
}

/** One book on the shelf: a small cloth swatch, the title, a short state. */
@Composable
private fun ShelfRow(story: ShelfStory, onOpen: (String) -> Unit) {
    val state = Wording.shelfState(story.state)
    val description =
        if (state == null) story.title
        else stringResource(R.string.shelf_description, story.title, state)
    Column {
        Hairline()
        Row(
            Modifier.fillMaxWidth()
                .heightIn(min = Measure.ShelfRow)
                .clickable(role = Role.Button) { onOpen(story.id) }
                .clearAndSetSemantics { contentDescription = description }
                .padding(vertical = Measure.GapSmall),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Measure.GapMark),
        ) {
            ClothSwatch(story.cloth)
            Text(story.title, style = Type.Row, color = wb.ink, modifier = Modifier.weight(1f))
            if (state != null) Text(state, style = Type.Secondary, color = wb.soft)
        }
    }
}

/** A story arriving: what is happening, how far, and the way to stop or try again. */
@Composable
private fun Arriving(story: ArrivingStory, actions: HomeActions, opening: Boolean) {
    if (story.state == ArrivalState.Working) {
        WorkCard(story.happening, story.progress, title = story.title) {
            Text(stringResource(R.string.arriving_note), style = Type.Secondary, color = wb.soft)
            QuietLink(
                stringResource(R.string.arriving_stop),
                { actions.onStopArriving(story.attemptId) },
            )
        }
        return
    }
    Column(
        Modifier.fillMaxWidth()
            .clip(Shapes.Card)
            .background(wb.surface)
            .border(Measure.Hairline, wb.hair, Shapes.Card)
            .padding(Measure.CardPad),
        verticalArrangement = Arrangement.spacedBy(Measure.GapText),
    ) {
        Text(story.title, style = Type.Heading, color = wb.ink)
        Text(
            story.happening,
            style = Type.Secondary,
            color = if (story.state == ArrivalState.Failed) wb.ink else wb.soft,
        )
        if (story.canRetry)
            QuietLink(
                stringResource(R.string.arriving_retry),
                { actions.onRetryArriving(story.attemptId) },
                enabled = !opening,
            )
    }
}
