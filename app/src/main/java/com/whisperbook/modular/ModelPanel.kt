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
            val npuDevice = remember { CastRouting.npuDevice(CastRouting.deviceSoc()) }
            val gpuDevice = remember {
                CastRouting.gpuDevice(CastRouting.deviceSocManufacturer())
            }
            ModelPacks.MODULES.forEach { module ->
                val catalog = packs.catalog(module)
                val ranker =
                    module == CastRouting.RANKER ||
                        module == CastRouting.RANKER_NPU ||
                        module == CastRouting.RANKER_GPU
                val unavailable =
                    (module == CastRouting.RANKER_NPU && !npuDevice) ||
                        (module == CastRouting.RANKER_GPU && !gpuDevice)
                val installed = remember(revision) { packs.installed(module) }
                val selected = remember(revision) { packs.selected(module) }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        if (module == "cast") "Character understanding · Experimental"
                        else if (module == "voice") "English neural voices"
                        else catalog.getString("title"),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Medium,
                    )
                    if (module == "cast")
                        Text(
                            "Enable to try local speaker suggestions. They can be wrong; review character voices and correct any passage. ${ProcessorFailure.CHARACTER_MODEL_HINT}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    if (ranker)
                        Text(
                            if (unavailable && module == CastRouting.RANKER_GPU)
                                "Not available on this phone: this pack needs a Qualcomm Adreno GPU. Use the English speaker ranker."
                            else if (unavailable)
                                "Not available on this phone: its NPU has not been measured with this pack. Use the English speaker ranker."
                            else if (module == CastRouting.RANKER_GPU)
                                "Used for new English books when the NPU pack is not in use. Its answers match the English speaker ranker's on all but about one line in two thousand."
                            else if (module == CastRouting.RANKER_NPU)
                                "Used first for new English books on this phone. Its answers can differ from the English speaker ranker's on about one line in a hundred."
                            else
                                "For new English books: Cast's rules first, then the ranker names the speakers it is sure of and leaves the others unknown. Review character voices and correct any passage.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    Text(
                        if (module == "voice")
                            "Supertonic 3 · English · ten presets. Older French books retain their original profile with a warning."
                        else catalog.getString("description"),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Text(
                        if (installed)
                            "Installed and verified · ${size(packs.total(module))} · ready offline"
                        else if (packs.downloadable(module))
                            "Download required · ${size(packs.total(module))}"
                        else "Import required · ${size(packs.total(module))}",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(
                            if (module == "voice") "Neural narration for new English books"
                            else if (module == "voice-fr") "Neural narration for new French books"
                            else if (ranker) "Speaker attribution for new English books"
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
                            enabled = !running && !unavailable,
                        )
                    }
                    if (!selected)
                        Text(
                            if (module.startsWith("voice"))
                                "New books in this language use installed Android system voices. Existing books keep their pinned narration profiles. Missing offline voices remain an error."
                            else if (ranker)
                                "Off. New English books use the next pack that is on, or structural character proposals."
                            else
                                "Using structural character proposals. Neural speaker understanding is disabled for future imports.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    else if (!installed)
                        Text(
                            "Install this pack before ${if (module.startsWith("voice")) "preparing narration" else "importing a book locally"}.",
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
                        if (!installed && packs.downloadable(module))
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
                        else if (module == "voice-fr")
                            "Import each original Siwis or Tom .tar.bz2, or a ZIP containing both exact archive filenames. Every archive is verified; the Voice processor extracts only its pinned contents."
                        else if (ranker)
                            "Import a ZIP containing the ${catalog.getJSONArray("files").length()} files of this pack (${size(packs.total(module))}). Every file must match this app’s pinned SHA-256."
                        else
                            "Import the pinned Qwen3 4B Instruct Q4_K_M .gguf file (2.50 GB). Every byte is verified before activation.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        "License: ${catalog.getString("license")}",
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
                if (module != ModelPacks.MODULES.last()) HorizontalDivider()
            }
            Text(
                "A new English book uses the NPU ranker when it is on, else the English speaker ranker, else Character understanding. Model defaults apply to new imports. Existing books keep their pinned profiles, accepted recordings and listening progress.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

private fun size(bytes: Long): String =
    if (bytes >= 1_000_000_000)
        String.format(java.util.Locale.ROOT, "%.2f GB", bytes / 1_000_000_000.0)
    else String.format(java.util.Locale.ROOT, "%.1f MB", bytes / 1_000_000.0)
