package com.whisperbook.plugin.qairt

import android.os.Bundle
import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Standalone model & licence manager UI for `com.whisperbook.plugin.qairt` (ADR 0024).
 * Launchable either directly from the Android launcher or from Whisperbook Core's
 * Settings -> Offline models -> External processor plugins -> "Manage models".
 */
class QairtPluginActivity : ComponentActivity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val modelStore by lazy { QairtModelStore(this) }
    private val cancelFlag = AtomicBoolean(false)

    private var npuStatus by mutableStateOf<QairtModelStore.PackStatus?>(null)
    private var gpuStatus by mutableStateOf<QairtModelStore.PackStatus?>(null)
    private var busy by mutableStateOf(false)
    private var progressMsg by mutableStateOf<String?>(null)
    private var progressFraction by mutableStateOf<Float?>(null)
    private var noticeText by mutableStateOf<String?>(null)

    private val importPicker =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNullOrEmpty()) return@registerForActivityResult
            busy = true
            progressFraction = null
            progressMsg = "Importing selected NPU/GPU files…"
            scope.launch {
                val msg =
                    withContext(Dispatchers.IO) {
                        runCatching {
                                val count = modelStore.importUris(uris) { status ->
                                    scope.launch { progressMsg = status }
                                }
                                "Imported $count verified model file(s)."
                            }
                            .getOrElse { it.message ?: "Import failed." }
                    }
                progressMsg = msg
                busy = false
                refresh()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        refresh()
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(Modifier.fillMaxSize()) {
                    PluginScreen()
                }
            }
        }
    }

    private fun refresh() {
        scope.launch {
            val (npu, gpu) =
                withContext(Dispatchers.IO) {
                    modelStore.status(QairtModelStore.NPU_PROFILE) to
                        modelStore.status(QairtModelStore.GPU_PROFILE)
                }
            npuStatus = npu
            gpuStatus = gpu
        }
    }

    private fun startDownload(profileId: String) {
        if (busy) return
        busy = true
        cancelFlag.set(false)
        progressFraction = 0f
        progressMsg = "Starting download…"
        scope.launch {
            val result =
                withContext(Dispatchers.IO) {
                    runCatching {
                            modelStore.download(
                                profileId = profileId,
                                isCancelled = { cancelFlag.get() },
                                onProgress = { msg, done, total ->
                                    scope.launch {
                                        progressMsg = msg
                                        progressFraction =
                                            if (total > 0L) (done.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                                            else null
                                    }
                                },
                            )
                            "Download verified and ready."
                        }
                        .getOrElse { it.message ?: "Download failed." }
                }
            progressMsg = result
            progressFraction = null
            busy = false
            refresh()
        }
    }

    private fun removePack(profileId: String) {
        if (busy) return
        busy = true
        scope.launch {
            withContext(Dispatchers.IO) { modelStore.uninstall(profileId) }
            progressMsg = "Removed model pack."
            busy = false
            refresh()
        }
    }

    @Composable
    private fun PluginScreen() {
        Column(
            Modifier.fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 40.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text("Whisperbook QAIRT Plugin", style = MaterialTheme.typography.headlineSmall)
            Text(
                "Hardware speaker attribution plugin (ADR 0024). Runs in its own isolated process and serves Whisperbook Core over Binder IPC.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                "Device SoC: ${QairtModelStore.deviceSoc() ?: "unknown"} (${QairtModelStore.deviceMaker() ?: "unknown"})",
                style = MaterialTheme.typography.labelLarge,
            )

            if (busy || progressMsg != null) {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        progressMsg?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                        if (busy) {
                            val frac = progressFraction
                            if (frac != null) LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth())
                            else LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            OutlinedButton(onClick = { cancelFlag.set(true) }) { Text("Cancel") }
                        }
                    }
                }
            }

            npuStatus?.let { PackCard(it, allowImport = true) }
            gpuStatus?.let { PackCard(it, allowImport = true) }

            HorizontalDivider()
            Text("Qualcomm QAIRT Licence & Notices", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(
                    onClick = {
                        noticeText =
                            if (noticeText != null) null
                            else modelStore.readNotice("QNN_NOTICE.txt").take(12_000)
                    }
                ) {
                    Text(if (noticeText != null) "Hide QNN_NOTICE.txt" else "View QNN_NOTICE.txt")
                }
            }
            noticeText?.let {
                Text(it, style = MaterialTheme.typography.bodySmall)
            }
        }
    }

    @Composable
    private fun PackCard(pack: QairtModelStore.PackStatus, allowImport: Boolean) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(pack.title, style = MaterialTheme.typography.titleMedium)
                Text(pack.description, style = MaterialTheme.typography.bodySmall)
                val sizeText =
                    "${Formatter.formatFileSize(this@QairtPluginActivity, pack.installedBytes)} / ${Formatter.formatFileSize(this@QairtPluginActivity, pack.totalBytes)}"
                val stateLabel =
                    when {
                        pack.ready -> "Ready for Whisperbook Core"
                        !pack.hardwareSupported -> "Not supported on this SoC"
                        !pack.runtimeVerified -> "QAIRT runtime pin check failed"
                        pack.importOnlyMissingCount > 0 ->
                            "Needs ${pack.importOnlyMissingCount} compiled context binary file(s) imported" +
                                if (pack.downloadableMissingCount > 0)
                                    " + ${pack.downloadableMissingCount} downloadable file(s)"
                                else ""
                        else -> "Missing ${pack.missingCount} file(s) ($sizeText)"
                    }
                Text("Status: $stateLabel · $sizeText", style = MaterialTheme.typography.labelMedium)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (pack.downloadableMissingCount > 0 && pack.hardwareSupported) {
                        Button(enabled = !busy, onClick = { startDownload(pack.profileId) }) {
                            Text(if (pack.importOnlyMissingCount > 0) "Download open files" else "Download")
                        }
                    }
                    if (allowImport && pack.missingCount > 0 && pack.hardwareSupported) {
                        OutlinedButton(
                            enabled = !busy,
                            onClick = { importPicker.launch(arrayOf("*/*")) },
                        ) {
                            Text("Import zip / files")
                        }
                    }
                    if (pack.installedBytes > 0L) {
                        OutlinedButton(enabled = !busy, onClick = { removePack(pack.profileId) }) {
                            Text("Remove")
                        }
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        cancelFlag.set(true)
        scope.cancel()
        super.onDestroy()
    }
}
