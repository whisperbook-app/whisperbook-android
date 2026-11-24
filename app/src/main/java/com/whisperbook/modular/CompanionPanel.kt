package com.whisperbook.modular

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.whisperbook.modular.ui.ServerChoices
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the paired server can do for the next import, as the panel tells the listener. */
private sealed interface ServerStatus {
    data object Asking : ServerStatus

    data object Unreachable : ServerStatus

    /** The server does not list `client_books`: it cannot take this phone's books. */
    data object NoOwnBooks : ServerStatus

    /**
     * Nothing to run there for this language: the phone runs the models, or the server lacks them.
     */
    data object NothingToRun : ServerStatus

    data class Offered(val offer: RemoteImport.Offer) : ServerStatus
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CompanionPanel(
    client: CompanionClient,
    language: String,
    route: StageRoute?,
    offer: (String) -> RemoteImport.Offer?,
    onRoute: (StageRoute?, String) -> Unit,
    onOpenLicence: () -> Unit,
    onDismiss: () -> Unit,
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
    val status by
        produceState<ServerStatus>(ServerStatus.Asking, summary?.pairingId, language) {
            if (summary == null) return@produceState
            value = ServerStatus.Asking
            value =
                withContext(Dispatchers.IO) {
                    // The offer asks the server afresh, so a server that came back is found.
                    val owns = runCatching { offer(language) }
                    owns.getOrNull()?.let { ServerStatus.Offered(it) }
                        ?: runCatching {
                                if (client.ownBooks()) ServerStatus.NothingToRun
                                else ServerStatus.NoOwnBooks
                            }
                            .getOrDefault(ServerStatus.Unreachable)
                }
        }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Companion server", style = MaterialTheme.typography.headlineSmall)
            Text(
                "Pair a server to run the character and voice models this phone cannot run. Nothing is sent to it until you turn it on for an import.",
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
                "Pairing sends the device name and token to the address above.",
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
                                onRoute(null, "")
                            }
                            .onFailure { error = it.message }
                        busy = false
                    }
                },
            ) {
                Text(if (busy) "Pairing…" else "Pair companion")
            }
            summary?.let { connection ->
                val server = ServerName.of(connection.endpoint)
                Text("Server: $server", style = MaterialTheme.typography.titleSmall)
                val offerNow = (status as? ServerStatus.Offered)?.offer
                // Answered: the server said something, so a chosen route it does not offer is stale.
                val asked =
                    ServerChoices.Asked(
                        settled = status != ServerStatus.Asking && status != ServerStatus.Unreachable,
                        offer = offerNow,
                    )
                LaunchedEffect(status, route) { if (ServerChoices.stale(route, asked)) onRoute(null, "") }
                val choice = ServerChoices.choice(route, offerNow, server)
                if (choice != null) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            when {
                                choice.cast && choice.voice ->
                                    "Run character and voice models on ${choice.server}"
                                choice.cast -> "Run character models on ${choice.server}"
                                else -> "Run voice models on ${choice.server}"
                            },
                            modifier = Modifier.weight(1f),
                        )
                        Switch(
                            checked = choice.chosen,
                            onCheckedChange = { onRoute(if (it) offerNow?.route else null, choice.server) },
                        )
                    }
                    if (choice.voice)
                        TextButton(onClick = onOpenLicence) { Text("Supertonic 3 licence") }
                    Text(
                        "Turning this on sends the next story's text to ${choice.server}, which keeps a copy until you delete the story here.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                } else
                    when (status) {
                        ServerStatus.Asking -> Text("Asking $server what it can run…")
                        ServerStatus.Unreachable ->
                            Text("$server did not answer. Nothing is sent to it.")
                        ServerStatus.NoOwnBooks ->
                            Text(
                                "$server cannot take books from this phone (it does not offer client_books), so there is nothing to switch on. Update the companion to use it."
                            )
                        ServerStatus.NothingToRun ->
                            Text(
                                "Nothing to run on $server for this language: this phone runs the models itself, or $server does not hold them."
                            )
                        is ServerStatus.Offered -> Unit
                    }
                TextButton(
                    onClick = {
                        client.disconnect()
                        summary = null
                        onRoute(null, "")
                    }
                ) {
                    Text("Disconnect companion")
                }
            }
            TextButton(
                onClick = {
                    onRoute(null, "")
                    onDismiss()
                }
            ) {
                Text("Keep this import on the phone")
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}
