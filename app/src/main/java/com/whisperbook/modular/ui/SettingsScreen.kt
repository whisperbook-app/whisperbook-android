package com.whisperbook.modular.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.whisperbook.modular.R

/**
 * What Settings shows: what belongs to the whole app (the model packs, the companion). What belongs
 * to one story is on that story's own page, [BookScreen]; the saved books are in [LibraryScreen].
 */
internal data class SettingsModel(
    /** A story is open, so Settings offers its tab, "This story", beside the app's. */
    val storyOpen: Boolean,
    val offload: OffloadNote?,
)

/** The server chosen for the next import, and the stages it runs. */
internal data class OffloadNote(val server: String, val cast: Boolean, val voice: Boolean)

internal class SettingsActions(
    val onBack: () -> Unit,
    /** The other tab of Settings: the open story's own. */
    val onStorySettings: () -> Unit,
    /** The model packs' own page, [ModelsScreen]. */
    val onModels: () -> Unit,
    /** The benchmark's own page, [BenchmarkScreen]. */
    val onBenchmark: () -> Unit,
    val onCompanion: () -> Unit,
    val onKeepLocal: () -> Unit,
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
                            stringResource(R.string.settings_benchmark),
                            stringResource(R.string.settings_benchmark_note),
                            actions.onBenchmark,
                        )
                        SettingRow(
                            stringResource(R.string.settings_companion),
                            stringResource(R.string.settings_companion_note),
                            actions.onCompanion,
                        )
                        model.offload?.let { OffloadLines(it, actions.onKeepLocal) }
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
