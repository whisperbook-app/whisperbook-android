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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import com.whisperbook.modular.R
import com.whisperbook.modular.Stage
import com.whisperbook.modular.StageRoute

/** What belongs to the open story alone: shown inside it, reached from the reading page. */
internal data class StorySettings(
    val title: String,
    /** The author the file name gives apart, when it gives one (bookName). */
    val author: String? = null,
    val french: Boolean,
    val legacyWarning: String?,
    /**
     * The preparation's state as its status file gives it: "", "preparing", "waiting", "error",
     * "ready", or "paused" when the listener paused it (GenerationPause).
     */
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
    /** The server that runs this story's characters or voices, when it has a route. */
    val server: ServerLine? = null,
    /** Where the page says this story's work happens. */
    val place: StoryPlace = StoryPlace.DEVICE,
    /** Status of an active or completed M4B / WAV audiobook export. */
    val exportStatus: String? = null,
    val exportBusy: Boolean = false,
)

/** The paired server a routed story's stages run on, by its host. */
internal data class ServerLine(
    val server: String,
    /** False when the server holds a story's text only while it prepares it (ADR 0021). */
    val keepsCopy: Boolean = true,
)

/**
 * Where the page says a story's work happens: "On this device" only for a story with no route; a
 * routed story names what its server makes (its voices, else its characters).
 */
internal enum class StoryPlace {
    DEVICE,
    CHARACTERS_ON_SERVER,
    VOICES_ON_SERVER;

    companion object {
        fun of(route: StageRoute): StoryPlace =
            when {
                Stage.VOICE in route.remote -> VOICES_ON_SERVER
                route.remote.isNotEmpty() -> CHARACTERS_ON_SERVER
                else -> DEVICE
            }
    }
}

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
    /** Restarts a routed story on this phone (ADR 0021); null when the story is already here. */
    val onRestartHere: (() -> Unit)? = null,
    /** Pauses the story's preparation at once (GenerationPause); Resume is [onPrepare]. */
    val onPause: () -> Unit = {},
    /** Exports ready chapters as a single M4B / Opus / WAV audiobook (`voice.export`). */
    val onExportAudiobook: () -> Unit = {},
    /** Runs Conductor v2 `compact_book` to prune superseded audio takes and free disk space. */
    val onCompactStorage: () -> Unit = {},
    /** Schedules WorkManager overnight charging preparation (ADR 0027). */
    val onScheduleOvernight: () -> Unit = {},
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
                val server = story.server?.server ?: stringResource(R.string.the_server)
                PageHeader(
                    story.title,
                    below =
                        listOfNotNull(
                                story.author,
                                when (story.place) {
                                    StoryPlace.DEVICE ->
                                        stringResource(
                                            if (story.french) R.string.story_language_fr
                                            else R.string.story_language_en
                                        )
                                    StoryPlace.VOICES_ON_SERVER ->
                                        stringResource(R.string.story_language_en_voices, server)
                                    StoryPlace.CHARACTERS_ON_SERVER ->
                                        stringResource(
                                            if (story.french) R.string.story_language_fr_characters
                                            else R.string.story_language_en_characters,
                                            server,
                                        )
                                },
                            )
                            .joinToString(" · "),
                )
                Column(
                    Modifier.padding(start = Measure.TextStart, end = Measure.TextEnd),
                    verticalArrangement = Arrangement.spacedBy(Measure.GapSmall),
                ) {
                    story.legacyWarning?.let { Text(it, style = Type.Secondary, color = wb.ink) }
                    if (story.place != StoryPlace.DEVICE)
                        Text(
                            stringResource(
                                if (story.server?.keepsCopy != false) R.string.story_server_copy
                                else R.string.story_server_held,
                                server,
                            ),
                            style = Type.Secondary,
                            color = wb.soft,
                        )
                    Narration(story, actions)
                    Topic(
                        "Export & storage",
                        "Export prepared chapters as a single audiobook, schedule charging-only preparation, or reclaim unused audio takes.",
                    )
                    story.exportStatus?.let { Text(it, style = Type.Secondary, color = wb.ink) }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(Measure.GapCard)) {
                        QuietLink(
                            if (story.exportBusy) "Exporting…" else "Export audiobook",
                            actions.onExportAudiobook,
                            enabled = !story.exportBusy,
                        )
                        QuietLink("Prepare while charging", actions.onScheduleOvernight)
                        QuietLink("Compact storage", actions.onCompactStorage)
                    }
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
        ) {
            QuietLink(stringResource(R.string.pause_preparation), actions.onPause)
        }
    else if (story.preparationMessage.isNotBlank())
        Text(
            story.preparationMessage,
            style = Type.Secondary,
            color = if (story.preparationState == "error") wb.ink else wb.soft,
        )
    // A wait for a server can be paused too: it is the same work, waiting to go on.
    if (story.preparationState == "waiting")
        QuietLink(stringResource(R.string.pause_preparation), actions.onPause)
    if (story.preparationState != "preparing" && story.preparationState != "waiting")
        QuietLink(
            stringResource(
                when (story.preparationState) {
                    "error" -> R.string.try_preparing_again
                    "paused" -> R.string.resume_preparation
                    else -> R.string.prepare_narration
                }
            ),
            actions.onPrepare,
        )
    // A routed story never moves to this phone on its own (ADR 0021): this is the listener's way.
    if (story.place != StoryPlace.DEVICE)
        actions.onRestartHere?.let { QuietLink(stringResource(R.string.restart_here), it) }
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
            Modifier.fillMaxWidth()
                .heightIn(min = Measure.Touch)
                .toggleable(
                    value = chapter.included,
                    role = Role.Switch,
                    onValueChange = { actions.onChapter(chapter, it) },
                )
                .semantics(mergeDescendants = true) {},
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Measure.GapItem),
        ) {
            Text(
                chapter.title,
                style = Type.Row,
                color = if (chapter.included) wb.ink else wb.soft,
                modifier = Modifier.weight(1f),
            )
            Switch(
                checked = chapter.included,
                onCheckedChange = null,
                modifier = Modifier.clearAndSetSemantics {},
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
