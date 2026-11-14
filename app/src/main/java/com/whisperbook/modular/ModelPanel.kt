package com.whisperbook.modular

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelPanel(
    packs: ModelPacks,
    onDismiss: () -> Unit,
    onDownload: (String) -> Unit,
    onImport: (String) -> Unit,
) {
    var revision by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(700)
            revision++
        }
    }
    val status = remember(revision) { packs.status() }
    val running =
        status.optString("state") in listOf("downloading", "importing") && packs.setupRunning()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            Modifier.fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 28.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Text("Offline models", style = MaterialTheme.typography.headlineSmall)
            Text(
                "Download once, then prepare books without a connection. Model files come from Hugging Face; your book stays on this device.",
                style = MaterialTheme.typography.bodyMedium,
            )
            listOf("voice", "cast").forEach { module ->
                val catalog = packs.catalog(module)
                val installed = remember(revision) { packs.installed(module) }
                val selected = remember(revision) { packs.selected(module) }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (module == "cast") "Character understanding · Experimental"
                        else catalog.getString("title"),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Medium,
                    )
                    if (module == "cast")
                        Text(
                            "Enable to try local speaker suggestions. They can be wrong; review character voices and correct any passage.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    Text(
                        catalog.getString("description"),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        if (installed)
                            "Installed and verified · ${size(packs.total(module))} · ready offline"
                        else "Download required · ${size(packs.total(module))}",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(
                            if (module == "voice") "Neural narration for new books"
                            else "Neural character proposals for new imports",
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Switch(
                            checked = selected,
                            onCheckedChange = {
                                packs.select(module, it)
                                revision++
                            },
                            enabled = !running,
                        )
                    }
                    if (!selected)
                        Text(
                            if (module == "voice")
                                "New books use installed Android system voices. Existing books keep their pinned narration profiles. Missing offline voices remain an error."
                            else
                                "Using structural character proposals. Neural speaker understanding is disabled for future imports.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    else if (!installed)
                        Text(
                            "Install this pack before ${if (module == "voice") "preparing narration" else "importing a book locally"}.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    if (
                        status.optString("module") == module &&
                            (!installed || status.optString("state") != "ready")
                    ) {
                        Text(
                            status.optString("message"),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (running) {
                            LinearProgressIndicator(
                                progress = {
                                    (status.optLong("bytes").toFloat() / packs.total(module))
                                        .coerceIn(0f, 1f)
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(
                                "${size(status.optLong("bytes"))} of ${size(packs.total(module))}",
                                style = MaterialTheme.typography.labelSmall,
                            )
                        } else if (status.optString("state") in listOf("downloading", "importing"))
                            Text(
                                "Setup stopped. Resume to keep downloaded files.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (!installed)
                            Button(onClick = { onDownload(module) }, enabled = !running) {
                                Text(
                                    if (status.optString("module") == module) "Resume download"
                                    else "Download"
                                )
                            }
                        OutlinedButton(onClick = { onImport(module) }, enabled = !running) {
                            Text("Import pack")
                        }
                    }
                    Text(
                        if (module == "voice")
                            "Import a ZIP containing the seven Supertonic 3 files. Every file must match this app’s pinned SHA-256."
                        else
                            "Import the pinned Qwen3 4B Instruct Q4_K_M .gguf file (2.50 GB). Every byte is verified before activation.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        "License: ${catalog.getString("license")}",
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
                if (module == "voice") HorizontalDivider()
            }
            Text(
                "Model defaults apply to new imports. Existing books keep their pinned profiles, accepted recordings and listening progress.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

private fun size(bytes: Long): String =
    if (bytes >= 1_000_000_000)
        String.format(java.util.Locale.ROOT, "%.2f GB", bytes / 1_000_000_000.0)
    else String.format(java.util.Locale.ROOT, "%.1f MB", bytes / 1_000_000.0)
