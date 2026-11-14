package com.whisperbook.modular

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** An explicit per-import grant mapping, not a global execution preference. */
data class OffloadTarget(
    val endpoint: String,
    val certificateSha256: String,
    val clientId: String,
    val remoteBookId: String,
) {
    fun json() =
        JSONObject()
            .put("endpoint", endpoint)
            .put("certificate_sha256", certificateSha256)
            .put("client_id", clientId)
            .put("remote_book_id", remoteBookId)

    fun requireMatching(client: CompanionClient) {
        val actual =
            client.connectionSummary() ?: error("Pair this companion again before importing.")
        require(
            actual.endpoint == endpoint &&
                actual.certificateSha256 == certificateSha256 &&
                actual.clientId == clientId &&
                actual.selectedBookId == remoteBookId
        ) {
            "The companion grant changed. Choose the destination again before importing."
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun CompanionPanel(
    client: CompanionClient,
    localNeuralCast: Boolean = false,
    onDismiss: () -> Unit,
    onSelect: (OffloadTarget?) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var summary by remember {
        mutableStateOf(runCatching { client.connectionSummary() }.getOrNull())
    }
    var endpoint by remember { mutableStateOf(summary?.endpoint.orEmpty()) }
    var pin by remember { mutableStateOf(summary?.certificateSha256.orEmpty()) }
    var token by remember { mutableStateOf("") }
    var clientId by remember { mutableStateOf(summary?.clientId ?: "android-reader") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Prepare text on a companion", style = MaterialTheme.typography.headlineSmall)
            Text(
                if (localNeuralCast)
                    "For your next import, send the document to a paired computer for text cleanup. Neural character understanding and narration stay on your phone."
                else
                    "For your next import, send the book to a paired computer for text cleanup and structural speaker proposals. Narration stays on your phone.",
                fontSize = 16.sp,
                lineHeight = 24.sp,
            )
            OutlinedTextField(
                endpoint,
                { endpoint = it },
                label = { Text("Companion HTTPS address") },
                singleLine = true,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                pin,
                { pin = it },
                label = { Text("Certificate SHA-256 fingerprint") },
                singleLine = true,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                clientId,
                { clientId = it },
                label = { Text("Device name sent to companion") },
                singleLine = true,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                token,
                { token = it },
                label = { Text("One-time pairing token") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                "Pairing sends the device name and token to the address above. A selected import sends its document bytes and extracted text to the chosen book grant.",
                style = MaterialTheme.typography.bodySmall,
            )
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Button(
                enabled =
                    !busy &&
                        endpoint.startsWith("https://") &&
                        pin.length == 64 &&
                        token.length >= 16,
                onClick = {
                    busy = true
                    error = null
                    scope.launch {
                        runCatching {
                                withContext(Dispatchers.IO) {
                                    client.pair(endpoint, pin, token, clientId)
                                }
                            }
                            .onSuccess {
                                summary = it
                                token = ""
                            }
                            .onFailure { error = it.message }
                        busy = false
                    }
                },
            ) {
                Text(if (busy) "Pairing…" else "Pair companion")
            }
            summary?.let { connection ->
                Text(
                    "Destination: ${connection.endpoint}",
                    style = MaterialTheme.typography.titleSmall,
                )
                Text("Choose the companion book grant for this import")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    connection.bookIds.forEach { bookId ->
                        FilterChip(
                            selected = connection.selectedBookId == bookId,
                            label = { Text(bookId) },
                            onClick = { summary = client.selectBook(bookId) },
                        )
                    }
                }
                Button(
                    enabled = connection.selectedBookId != null && !busy,
                    onClick = {
                        onSelect(
                            OffloadTarget(
                                connection.endpoint,
                                connection.certificateSha256,
                                connection.clientId,
                                connection.selectedBookId!!,
                            )
                        )
                        onDismiss()
                    },
                ) {
                    Text("Use for the next import")
                }
                TextButton(
                    onClick = {
                        client.disconnect()
                        summary = null
                        onSelect(null)
                    }
                ) {
                    Text("Disconnect companion")
                }
            }
            TextButton(
                onClick = {
                    onSelect(null)
                    onDismiss()
                }
            ) {
                Text("Keep this import on the phone")
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}
