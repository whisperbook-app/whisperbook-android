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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.whisperbook.modular.PluginDiscovery
import com.whisperbook.modular.R

/** What the listener can do on the model pages. */
internal class ModelsActions(
    val onBack: () -> Unit,
    /** A pack's own page. */
    val onOpen: (String) -> Unit,
    val onDownload: (packId: String, acceptLicense: Boolean) -> Unit,
    val onImport: (packId: String, acceptLicense: Boolean) -> Unit,
    /** Switches a pack on or off for new books. */
    val onSelect: (String, Boolean) -> Unit,
    /** Cancels an active model download while preserving partial bytes for resume. */
    val onCancelDownload: () -> Unit = {},
    /** Uninstalls an installed model pack and frees its CAS storage. */
    val onUninstall: (String) -> Unit = {},
    /** Accepts an external signed plugin APK's licence (e.g. GPL-3.0 Piper / QAIRT). */
    val onAcceptPlugin: (packageName: String, signingSha256: String) -> Unit = { _, _ -> },
    /** Revokes acceptance of an external plugin APK. */
    val onRevokePlugin: (packageName: String) -> Unit = {},
    /** Opens an external plugin APK's own model downloader/importer screen. */
    val onManagePluginModels: (packageName: String) -> Unit = {},
    /** Switches between This phone and Companion in the Model Library (ADR 0030). */
    val onSelectTarget: (ModelsTarget) -> Unit = {},
    /** Refreshes the paired Companion's `/v2/packs` catalog. */
    val onRefreshCompanion: () -> Unit = {},
    /** Triggers a catalog-ID-only download on Companion (`POST /v2/packs/{id}/install`). */
    val onCompanionInstall: (packId: String, acceptLicense: Boolean) -> Unit = { _, _ -> },
    /** Removes an installed pack on Companion (`DELETE /v2/packs/{id}`). */
    val onCompanionRemove: (packId: String) -> Unit = {},
    /** Opens the Companion pairing/connection panel when unpaired. */
    val onOpenCompanion: () -> Unit = {},
)

/**
 * "Offline models": every pack as one row, like a list of extensions: what is on this phone, what
 * can be added, and what this phone cannot use. A row opens the pack's own page; a pack that can be
 * fetched in one step offers it at the end of its row.
 */
@Composable
internal fun ModelsScreen(
    model: ModelsModel,
    actions: ModelsActions,
    notice: @Composable () -> Unit,
    plugins: List<PluginDiscovery.DiscoveredPlugin> = emptyList(),
    target: ModelsTarget = ModelsTarget.Phone,
    companion: CompanionPacksState = CompanionPacksState(),
) {
    Page(stringResource(R.string.back_to_settings), actions.onBack, notice) {
        PageHeader(stringResource(R.string.models_title), below = stringResource(R.string.models_intro))
        Column(
            Modifier.padding(start = Measure.TextStart, end = Measure.TextEnd),
            verticalArrangement = Arrangement.spacedBy(Measure.GapSection),
        ) {
            TargetSwitcher(target = target, onSelect = actions.onSelectTarget)
            if (target == ModelsTarget.Phone) {
                Group(stringResource(R.string.models_installed), model.installed, model.busy, actions)
                Group(stringResource(R.string.models_available), model.available, model.busy, actions)
                Group(stringResource(R.string.models_not_for_phone), model.notForPhone, model.busy, actions)
                PluginsGroup(plugins, actions)
                Text(stringResource(R.string.models_order), style = Type.Secondary, color = wb.soft)
            } else {
                CompanionLibrarySection(companion = companion, actions = actions)
            }
        }
    }
}

@Composable
private fun TargetSwitcher(
    target: ModelsTarget,
    onSelect: (ModelsTarget) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(Measure.GapTight)) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Measure.GapItem),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TargetTab("This phone", selected = target == ModelsTarget.Phone) {
                onSelect(ModelsTarget.Phone)
            }
            TargetTab("Companion", selected = target == ModelsTarget.Companion) {
                onSelect(ModelsTarget.Companion)
            }
        }
        Hairline()
    }
}

@Composable
private fun TargetTab(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Box(
        Modifier.heightIn(min = Measure.Touch)
            .clickable(role = Role.Tab, onClick = onClick)
            .padding(vertical = Measure.GapSmall),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            label,
            style = if (selected) Type.RowStrong else Type.Row,
            color = if (selected) wb.ink else wb.soft,
        )
    }
}

@Composable
private fun CompanionLibrarySection(
    companion: CompanionPacksState,
    actions: ModelsActions,
) {
    if (!companion.paired) {
        Column(verticalArrangement = Arrangement.spacedBy(Measure.GapSmall)) {
            Text(
                "No Companion server paired.",
                style = Type.RowStrong,
                color = wb.ink,
            )
            Text(
                "Pair a Companion server to browse its model library and run heavier voices or character models off your phone.",
                style = Type.Secondary,
                color = wb.soft,
            )
            QuietLink("Connect Companion", actions.onOpenCompanion)
        }
        return
    }

    Column(verticalArrangement = Arrangement.spacedBy(Measure.GapSection)) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val catalog = companion.catalog
            val summary =
                when {
                    companion.loading && catalog == null -> "Loading Companion library…"
                    catalog != null ->
                        "Storage: ${Packs.size(catalog.usedBytes)} / ${Packs.size(catalog.maxDiskBytes)}"
                    else -> "Companion model library"
                }
            Text(summary, style = Type.Secondary, color = wb.soft)
            QuietLink(
                if (companion.loading) "Refreshing…" else "Refresh",
                actions.onRefreshCompanion,
                enabled = !companion.loading && companion.workingPackId == null,
                style = Type.Secondary,
            )
        }

        companion.error?.let { err ->
            Text(err, style = Type.Secondary, color = wb.accent)
        }

        val catalog = companion.catalog
        if (catalog != null) {
            if (!catalog.remoteManagementEnabled) {
                Text(
                    "Read-only view. Remote installs are disabled on this Companion — enable packs.allow_remote_management in config.local.json or use `whisperbook-companion pack` on the server.",
                    style = Type.Secondary,
                    color = wb.soft,
                )
            }
            CompanionPackGroup(
                title = "Installed on Companion",
                packs = catalog.installed,
                remoteEnabled = catalog.remoteManagementEnabled,
                workingPackId = companion.workingPackId,
                loading = companion.loading,
                actions = actions,
            )
            CompanionPackGroup(
                title = "Available for Companion",
                packs = catalog.available,
                remoteEnabled = catalog.remoteManagementEnabled,
                workingPackId = companion.workingPackId,
                loading = companion.loading,
                actions = actions,
            )
        }
    }
}

@Composable
private fun CompanionPackGroup(
    title: String,
    packs: List<CompanionPackSummary>,
    remoteEnabled: Boolean,
    workingPackId: String?,
    loading: Boolean,
    actions: ModelsActions,
) {
    if (packs.isEmpty()) return
    Column {
        Text(
            title,
            style = Type.Label,
            color = wb.soft,
            modifier = Modifier.padding(bottom = Measure.GapTight).semantics { heading() },
        )
        packs.forEach { pack ->
            val langText = languages(pack.languages)
            val meta =
                buildList {
                    if (langText.isNotEmpty()) add(langText)
                    add(Packs.size(pack.totalBytes))
                    if (pack.license.isNotEmpty()) add(pack.license)
                }.joinToString(" · ")
            Column {
                Hairline()
                Row(
                    Modifier.fillMaxWidth().heightIn(min = Measure.ShelfRow).padding(vertical = Measure.GapSmall),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Measure.GapItem),
                ) {
                    Column(
                        Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(Measure.GapHair),
                    ) {
                        Text(pack.title, style = Type.Row, color = wb.ink)
                        Text(meta, style = Type.Secondary, color = wb.soft)
                        if (pack.description.isNotEmpty()) {
                            Text(pack.description, style = Type.Secondary, color = wb.soft)
                        }
                    }
                    when {
                        workingPackId == pack.packId ->
                            Text("Working…", style = Type.Secondary, color = wb.accent)
                        pack.installed && remoteEnabled ->
                            QuietLink(
                                "Remove",
                                { actions.onCompanionRemove(pack.packId) },
                                enabled = workingPackId == null,
                                style = Type.Secondary,
                            )
                        pack.installed ->
                            Text("Installed", style = Type.Secondary, color = wb.ink)
                        !pack.downloadable ->
                            Text("CLI import", style = Type.Secondary, color = wb.soft)
                        remoteEnabled -> {
                            val enabled =
                                !loading && workingPackId == null &&
                                    (!pack.requiresAcceptance || pack.license.isNotBlank())
                            val download = packSetupAction(
                                packId = pack.packId,
                                title = pack.title,
                                license = pack.license,
                                licenseUrl = pack.licenseUrl,
                                requiresAcceptance = pack.requiresAcceptance,
                                enabled = enabled,
                                confirmation = R.string.pack_accept_download,
                            ) { accepted -> actions.onCompanionInstall(pack.packId, accepted) }
                            QuietLink(
                                stringResource(R.string.pack_download),
                                download,
                                enabled = enabled,
                                style = Type.Secondary,
                            )
                        }
                        else ->
                            Text("Available", style = Type.Secondary, color = wb.soft)
                    }
                }
            }
        }
        Hairline()
    }
}

@Composable
private fun PluginsGroup(
    plugins: List<PluginDiscovery.DiscoveredPlugin>,
    actions: ModelsActions,
) {
    Column(verticalArrangement = Arrangement.spacedBy(Measure.GapSmall)) {
        Text(
            "External processor plugins",
            style = Type.Label,
            color = wb.soft,
            modifier = Modifier.semantics { heading() },
        )
        if (plugins.isEmpty()) {
            Text(
                "Core Whisperbook ships 100% permissive MIT/Apache-2.0 models. Optional hardware acceleration (Qualcomm QAIRT NPU/GPU) and GPL French Piper voices can be added by installing signed Whisperbook plugin APKs.",
                style = Type.Secondary,
                color = wb.soft,
            )
        } else {
            plugins.forEach { plugin ->
                Hairline()
                Column(
                    Modifier.fillMaxWidth().padding(vertical = Measure.GapSmall),
                    verticalArrangement = Arrangement.spacedBy(Measure.GapTight),
                ) {
                    Text(plugin.label, style = Type.RowStrong, color = wb.ink)
                    val readyNote =
                        if (plugin.readyProfileIds.isEmpty()) "no model weights installed yet"
                        else "ready: ${plugin.readyProfileIds.joinToString(", ")}"
                    Text(
                        "${plugin.adapterId} ${plugin.adapterVersion} · profiles: ${plugin.profileIds.joinToString(", ").ifEmpty { "none" }} · $readyNote",
                        style = Type.Secondary,
                        color = wb.soft,
                    )
                    plugin.licences.forEach { lic ->
                        Text(
                            "Licence: ${lic.name} (${lic.spdx})",
                            style = Type.Secondary,
                            color = wb.soft,
                        )
                    }
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        when {
                            plugin.usable ->
                                Text(
                                    if (plugin.readyProfileIds.isNotEmpty()) "Enabled & ready"
                                    else "Enabled (download models in plugin)",
                                    style = Type.Secondary,
                                    color = wb.accent,
                                )
                            else ->
                                QuietLink(
                                    "Accept licence & enable plugin",
                                    { actions.onAcceptPlugin(plugin.packageName, plugin.signingSha256) },
                                )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(Measure.GapItem)) {
                            PlainLink("Manage models", { actions.onManagePluginModels(plugin.packageName) })
                            if (plugin.usable) {
                                PlainLink("Disable", { actions.onRevokePlugin(plugin.packageName) })
                            }
                        }
                    }
                }
            }
            Hairline()
        }
    }
}

@Composable
internal fun Page(
    back: String,
    onBack: () -> Unit,
    notice: @Composable () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Box(Modifier.fillMaxSize().background(wb.bg).windowInsetsPadding(WindowInsets.safeDrawing)) {
        Column(Modifier.fillMaxSize()) {
            BackRow(back, onBack)
            Column(
                Modifier.fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = Measure.GapShelf),
                content = content,
            )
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
private fun Group(title: String, rows: List<PackRow>, busy: Boolean, actions: ModelsActions) {
    if (rows.isEmpty()) return
    Column {
        Text(
            title,
            style = Type.Label,
            color = wb.soft,
            modifier = Modifier.padding(bottom = Measure.GapTight).semantics { heading() },
        )
        rows.forEach { PackLine(it, busy, actions) }
        Hairline()
    }
}

@Composable
internal fun kindLabel(kind: PackKind): String =
    stringResource(
        when (kind) {
            PackKind.Voice -> R.string.pack_kind_voice
            PackKind.Characters -> R.string.pack_kind_characters
            PackKind.Speakers -> R.string.pack_kind_speakers
        }
    )

@Composable
private fun languages(codes: List<String>): String =
    codes.map {
        when (it) {
            "en" -> stringResource(R.string.pack_language_en)
            "fr" -> stringResource(R.string.pack_language_fr)
            else -> it
        }
    }.joinToString(" · ")

/** One pack: its title, what it is, its languages and size, and its state or one step to take. */
@Composable
private fun PackLine(row: PackRow, busy: Boolean, actions: ModelsActions) {
    val facts = row.facts
    val note =
        stringResource(
            R.string.pack_row_note,
            kindLabel(facts.kind),
            languages(facts.languages),
            Packs.size(facts.bytes),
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
                    .clickable(role = Role.Button) { actions.onOpen(row.id) }
                    .padding(vertical = Measure.GapSmall),
                verticalArrangement = Arrangement.spacedBy(Measure.GapHair, Alignment.CenterVertically),
            ) {
                Text(facts.title, style = Type.Row, color = if (row.state == PackState.NotForPhone) wb.soft else wb.ink)
                Text(note, style = Type.Secondary, color = wb.soft)
            }
            val stateLabel = row.state.label()
            when (val state = row.state) {
                PackState.Download -> {
                    val download = localPackSetupAction(facts, !busy, R.string.pack_accept_download, actions.onDownload)
                    QuietLink(
                        stringResource(R.string.pack_download),
                        download,
                        Modifier.semantics { contentDescription = "${facts.title}: $stateLabel" },
                        enabled = !busy,
                        style = Type.Secondary,
                    )
                }
                else -> Text(stateLabel, style = Type.Secondary, color = if (state == PackState.InUse) wb.ink else wb.soft)
            }
        }
    }
}

@Composable
private fun PackState.label(): String =
    when (this) {
        PackState.InUse -> stringResource(R.string.pack_state_in_use)
        PackState.Installed -> stringResource(R.string.pack_state_installed)
        is PackState.Working -> stringResource(R.string.pack_state_working, (fraction * 100).toInt())
        PackState.Stopped -> stringResource(R.string.pack_state_stopped)
        PackState.Download -> stringResource(R.string.pack_download)
        PackState.Import -> stringResource(R.string.pack_import)
        PackState.NotForPhone -> stringResource(R.string.pack_state_not_for_phone)
    }

/**
 * One pack's own page: what it is and does, whether it is on this phone, the switch that uses it for
 * new books, the way to fetch or import it, and its licence.
 */
@Composable
internal fun ModelPackScreen(row: PackRow, busy: Boolean, actions: ModelsActions, notice: @Composable () -> Unit) {
    val facts = row.facts
    val state = row.state
    Page(stringResource(R.string.back_to_models), actions.onBack, notice) {
        PageHeader(
            facts.title,
            above = kindLabel(facts.kind),
            below = "${languages(facts.languages)} · ${Packs.size(facts.bytes)}",
        )
        Column(
            Modifier.padding(start = Measure.TextStart, end = Measure.TextEnd),
            verticalArrangement = Arrangement.spacedBy(Measure.GapItem),
        ) {
            Text(facts.description, style = Type.Note, color = wb.text)
            facts.words.note?.let { Text(it, style = Type.Secondary, color = wb.soft) }
            Text(
                stringResource(
                    when {
                        facts.installed -> R.string.pack_installed_line
                        facts.downloadable -> R.string.pack_download_line
                        else -> R.string.pack_import_line
                    },
                    Packs.size(facts.bytes),
                ),
                style = Type.RowStrong,
                color = wb.ink,
            )
            Setup(facts, state)
            Hairline()
            Row(
                Modifier.fillMaxWidth()
                    .heightIn(min = Measure.Row)
                    .toggleable(
                        value = facts.selected,
                        enabled = !busy && facts.fitsPhone,
                        role = Role.Switch,
                        onValueChange = { actions.onSelect(facts.id, it) },
                    )
                    .semantics(mergeDescendants = true) {},
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Measure.GapItem),
            ) {
                Text(facts.words.use, style = Type.Row, color = wb.ink, modifier = Modifier.weight(1f))
                Switch(
                    checked = facts.selected,
                    onCheckedChange = null,
                    enabled = !busy && facts.fitsPhone,
                    modifier = Modifier.clearAndSetSemantics {},
                )
            }
            if (!facts.selected) Text(facts.words.off, style = Type.Secondary, color = wb.soft)
            else if (!facts.installed) Text(facts.words.missing, style = Type.Secondary, color = wb.soft)
            Hairline()
            if (facts.fitsPhone) {
                if (state is PackState.Working) {
                    OutlineButton(
                        "Cancel download",
                        actions.onCancelDownload,
                        Modifier.fillMaxWidth(),
                    )
                }
                if (!facts.installed && facts.downloadable && state !is PackState.Working) {
                    val download = localPackSetupAction(facts, !busy, R.string.pack_accept_download, actions.onDownload)
                    PrimaryButton(
                        stringResource(
                            if (facts.setup != null) R.string.pack_resume else R.string.pack_download
                        ),
                        download,
                        Modifier.fillMaxWidth(),
                        enabled = !busy,
                    )
                }
                val importPack = localPackSetupAction(facts, !busy, R.string.pack_accept_import, actions.onImport)
                OutlineButton(
                    stringResource(R.string.pack_import),
                    importPack,
                    Modifier.fillMaxWidth(),
                    enabled = !busy,
                )
                if (facts.installed) {
                    QuietLink(
                        "Uninstall pack (${Packs.size(facts.bytes)})",
                        { actions.onUninstall(facts.id) },
                        enabled = !busy,
                    )
                }
                Text(facts.words.importHint, style = Type.Secondary, color = wb.soft)
            }
            Text(stringResource(R.string.pack_license, facts.license), style = Type.Secondary, color = wb.soft)
        }
    }
}

@Composable
private fun localPackSetupAction(
    pack: PackFacts,
    enabled: Boolean,
    confirmation: Int,
    onProceed: (String, Boolean) -> Unit,
): () -> Unit =
    packSetupAction(
        packId = pack.id,
        title = pack.title,
        license = pack.license,
        licenseUrl = pack.licenseUrl,
        requiresAcceptance = pack.requiresAcceptance,
        enabled = enabled,
        confirmation = confirmation,
    ) { accepted -> onProceed(pack.id, accepted) }

@Composable
private fun packSetupAction(
    packId: String,
    title: String,
    license: String,
    licenseUrl: String?,
    requiresAcceptance: Boolean,
    enabled: Boolean,
    confirmation: Int,
    onProceed: (Boolean) -> Unit,
): () -> Unit {
    var reviewing by remember(packId, license, licenseUrl, requiresAcceptance, enabled) { mutableStateOf(false) }
    if (enabled && reviewing && requiresAcceptance && license.isNotBlank()) {
        val uriHandler = LocalUriHandler.current
        AlertDialog(
            onDismissRequest = { reviewing = false },
            containerColor = wb.surface,
            titleContentColor = wb.ink,
            textContentColor = wb.soft,
            title = { Text(stringResource(R.string.pack_review_license, title), style = Type.Heading) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(Measure.GapSmall)) {
                    Text(
                        stringResource(R.string.pack_license, license),
                        style = Type.Note,
                    )
                    // A paired catalog supplies this URL. Only open web links, after a separate tap.
                    if (licenseUrl?.startsWith("https://", ignoreCase = true) == true) {
                        QuietLink(stringResource(R.string.pack_open_license), {
                            runCatching { uriHandler.openUri(licenseUrl) }
                        })
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { reviewing = false }) {
                    Text(stringResource(R.string.cancel), style = Type.ButtonSmall)
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (reviewing) {
                            reviewing = false
                            onProceed(true)
                        }
                    },
                ) {
                    Text(stringResource(confirmation), style = Type.ButtonSmall)
                }
            },
        )
    }
    return {
        if (requiresAcceptance) reviewing = true
        else onProceed(false)
    }
}

/** The setup's own words and how far it has come, while it is about this pack. */
@Composable
private fun Setup(facts: PackFacts, state: PackState) {
    val setup = facts.setup ?: return
    if (facts.installed && setup.state == "ready") return
    if (setup.message.isNotBlank()) Text(setup.message, style = Type.Secondary, color = wb.soft)
    when (state) {
        is PackState.Working -> {
            ProgressLine(state.fraction, Modifier.fillMaxWidth())
            Text(
                stringResource(R.string.pack_progress, Packs.size(state.bytes), Packs.size(facts.bytes)),
                style = Type.Secondary,
                color = wb.soft,
            )
        }
        PackState.Stopped -> Text(stringResource(R.string.pack_setup_stopped), style = Type.Secondary, color = wb.soft)
        else -> {}
    }
}
