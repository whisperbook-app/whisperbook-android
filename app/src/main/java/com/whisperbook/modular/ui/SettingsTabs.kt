package com.whisperbook.modular.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.LibraryBooks
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import com.whisperbook.modular.R

/** The two halves of Settings: the open story's own, and the whole app's. */
internal enum class SettingsTab { Story, App }

/**
 * The switch at the head of both halves of Settings (the owner, 2026-11-23: split the app's settings
 * from the current book's). "This story" is offered only while a story is open; without one,
 * Settings is the app's alone and the switch is not drawn.
 */
@Composable
internal fun SettingsTabs(
    selected: SettingsTab,
    storyOpen: Boolean,
    onStory: () -> Unit,
    onApp: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!storyOpen) return
    Row(
        modifier
            .fillMaxWidth()
            .clip(Shapes.Pill)
            .background(wb.hair)
            .padding(Measure.TabPad)
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(Measure.TabPad),
    ) {
        Tab(stringResource(R.string.settings_tab_story), selected == SettingsTab.Story, onStory, Modifier.weight(1f))
        Tab(stringResource(R.string.settings_tab_app), selected == SettingsTab.App, onApp, Modifier.weight(1f))
    }
}

@Composable
private fun Tab(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier) {
    Box(
        modifier
            .height(Measure.TabHeight)
            .clip(Shapes.Pill)
            .background(if (selected) wb.buttonBg else wb.hair)
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .padding(horizontal = Measure.TabSide),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            style = Type.Tab,
            color = if (selected) wb.buttonInk else wb.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** The way into Settings, fixed at the top of the page so no list can push it out of sight. */
@Composable
internal fun SettingsButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    IconButton(onClick = onClick, modifier = modifier.size(Measure.Touch)) {
        Icon(
            Icons.Outlined.Settings,
            contentDescription = stringResource(R.string.settings),
            tint = wb.ink,
            modifier = Modifier.size(Measure.Icon),
        )
    }
}

/** The way into the library, beside Settings at the top of the shelf. */
@Composable
internal fun LibraryButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
    IconButton(onClick = onClick, modifier = modifier.size(Measure.Touch)) {
        Icon(
            Icons.AutoMirrored.Outlined.LibraryBooks,
            contentDescription = stringResource(R.string.settings_library),
            tint = wb.ink,
            modifier = Modifier.size(Measure.Icon),
        )
    }
}
