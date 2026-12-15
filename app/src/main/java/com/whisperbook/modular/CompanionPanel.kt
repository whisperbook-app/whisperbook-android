package com.whisperbook.modular

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.whisperbook.modular.ui.ServerChoices
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** What the paired server can do for the next import, as the panel tells the listener. */
private sealed interface ServerStatus {
    data object Asking : ServerStatus

    data object Unreachable : ServerStatus

    /** The server refuses this pairing (its token revoked or replaced, or a new certificate). */
    data object PairAgain : ServerStatus

    /** The server does not list `client_books`: it cannot take this phone's books. */
    data object NoOwnBooks : ServerStatus

    /** Nothing to run there for this language: the server holds none of its models. */
    data object NothingToRun : ServerStatus

    data class Offered(val offer: RemoteImport.Offer) : ServerStatus
}

/**
 * A disconnect, or a pairing as another device, held until the listener confirms it: [count]
 * deleted stories' copies are still on [server].
 */
private class Leaving(
    val count: Int,
    val server: String,
    val replacing: Boolean,
    val proceed: () -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CompanionPanel(
    client: CompanionClient,
    language: String,
    route: StageRoute?,
    offer: (String) -> RemoteImport.Offer?,
    /**
     * Asks the paired server now to delete the copies owed to it; returns how many stay there.
     * Blocking: called on an IO worker.
     */
    sendOwed: () -> Int,
    onRoute: (StageRoute?, String) -> Unit,
    onOpenLicence: () -> Unit,
    /** Whether Supertonic 3's use restrictions are accepted for this pairing id. */
    licenceAccepted: (String) -> Boolean,
    initialPairUri: String? = null,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val panelContext = LocalContext.current
    val discovery = remember { CompanionDiscovery(panelContext) }
    val discoveredHosts by discovery.hosts.collectAsState()
    DisposableEffect(discovery) {
        discovery.start()
        onDispose { discovery.stop() }
    }
    var summary by remember {
        mutableStateOf(runCatching { client.connectionSummary() }.getOrNull())
    }
    val parsedInitial = remember(initialPairUri) { initialPairUri?.let { runCatching { PairingUri.parse(it) }.getOrNull() } }
    var pairUriInput by remember { mutableStateOf(initialPairUri.orEmpty()) }
    var endpoint by remember { mutableStateOf(parsedInitial?.endpoint ?: summary?.endpoint.orEmpty()) }
    var pin by remember { mutableStateOf(parsedInitial?.pinSha256 ?: summary?.certificateSha256.orEmpty()) }
    var token by remember { mutableStateOf(parsedInitial?.token.orEmpty()) }
    var clientId by remember { mutableStateOf(parsedInitial?.clientId ?: summary?.clientId ?: "android-reader") }
    var error by remember { mutableStateOf<String?>(null) }
    var syncConfig by remember { mutableStateOf(runCatching { client.syncConfig() }.getOrDefault(CompanionClient.SyncConfig())) }
    var syncVaultId by remember { mutableStateOf(syncConfig.vaultId.ifEmpty { "my-library" }) }
    var syncPassphrase by remember { mutableStateOf("") }
    var syncNote by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    // Successful pairings while the panel is open; the server's status is asked again after each.
    var pairings by remember { mutableIntStateOf(0) }
    var leaving by remember { mutableStateOf<Leaving?>(null) }
    // Before the pairing goes or is replaced by another device's, the copies still owed to its
    // server are asked for; when some stay there, the listener confirms first.
    fun beforeLeaving(replacing: Boolean, proceed: () -> Unit) {
        val server = summary?.endpoint?.let(ServerName::of)
        busy = true
        error = null
        scope.launch {
            val left = withContext(Dispatchers.IO) { runCatching { sendOwed() }.getOrDefault(0) }
            busy = false
            if (left > 0 && server != null) leaving = Leaving(left, server, replacing, proceed)
            else proceed()
        }
    }
    val disconnect = {
        busy = true
        scope.launch {
            runCatching { withContext(Dispatchers.IO) { client.disconnect() } }
                .onSuccess {
                    summary = null
                    onRoute(null, "")
                }
                .onFailure { error = it.message }
            busy = false
        }
        Unit
    }
    val pair = {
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
                    // Asked again even when the pairing id is kept (pairing again as the same
                    // client): the server's answer to the old token was "Pair again".
                    pairings++
                }
                .onFailure { error = it.message }
            busy = false
        }
        Unit
    }
    val status by
        produceState<ServerStatus>(ServerStatus.Asking, summary?.pairingId, pairings, language) {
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
                            .getOrElse {
                                if (RemoteErrors.needsPairing(it)) ServerStatus.PairAgain
                                else ServerStatus.Unreachable
                            }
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
            Text("Companion v2 server", style = MaterialTheme.typography.headlineSmall)
            Text(
                "Pair a Companion v2 server over Wi-Fi to run character and Opus voice models. Nothing is sent until you turn it on.",
                fontSize = 16.sp,
                lineHeight = 24.sp,
            )
            if (discoveredHosts.isNotEmpty()) {
                Text("Discovered on local Wi-Fi (_whisperbook._tcp):", style = MaterialTheme.typography.titleSmall)
                discoveredHosts.forEach { host ->
                    Surface(
                        tonalElevation = 2.dp,
                        shape = MaterialTheme.shapes.medium,
                        modifier =
                            Modifier.fillMaxWidth().clickable {
                                endpoint = host.endpoint
                                host.spkiSha256?.let { pin = it }
                                error = null
                            },
                    ) {
                        Column(Modifier.padding(12.dp)) {
                            Text(host.serviceName, style = MaterialTheme.typography.bodyLarge)
                            Text(
                                "${host.endpoint}${host.version?.let { " · v$it" }.orEmpty()}${if (host.syncEnabled) " · E2EE sync" else ""}",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }
            OutlinedTextField(
                pairUriInput,
                { raw ->
                    pairUriInput = raw
                    runCatching { PairingUri.parse(raw) }.onSuccess { parsed ->
                        endpoint = parsed.endpoint
                        pin = parsed.pinSha256
                        clientId = parsed.clientId
                        token = parsed.token
                        error = null
                    }
                },
                label = { Text("Paste whisperbook://pair URI (from QR/CLI)") },
                singleLine = true,
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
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
                label = { Text("SPKI or Certificate SHA-256 fingerprint") },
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
                        leaving == null &&
                        endpoint.startsWith("https://") &&
                        pin.length == 64 &&
                        token.length >= 16,
                onClick = {
                    // Pairing again as the same device with the same server (its certificate) keeps
                    // the pairing; as another device, or with another server, it replaces it.
                    val next = Offload.Pairing(clientId, pin.trim())
                    val current = summary?.let { Offload.Pairing(it.clientId, it.certificateSha256) }
                    if (Offload.replacesPairing(current, next))
                        beforeLeaving(replacing = true, proceed = pair)
                    else pair()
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
                    if (choice.voice) {
                        TextButton(onClick = onOpenLicence) { Text(ServerChoices.LICENCE_LINK) }
                        val pairing = offerNow?.route?.pairingId ?: route?.pairingId ?: connection.pairingId
                        val accepted = remember(pairing, route) { licenceAccepted(pairing) }
                        Text(
                            ServerChoices.licenceNote(choice.server, accepted),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    val keepsCopy by
                        produceState(true, status) {
                            value = withContext(Dispatchers.IO) { runCatching { !client.releasesJobs() }.getOrDefault(true) }
                        }
                    Text(
                        if (keepsCopy)
                            "Turning this on sends the next story's text to ${choice.server}, which keeps a copy. Deleting the story here while ${choice.server} is paired deletes that copy."
                        else
                            "Turning this on sends the next story's text to ${choice.server}, which holds it only while it prepares the story and deletes it within a day. Deleting the story here while ${choice.server} is paired deletes it at once.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                } else
                    when (status) {
                        ServerStatus.Asking -> Text("Asking $server what it can run…")
                        ServerStatus.Unreachable ->
                            Text("$server did not answer. Nothing is sent to it.")
                        ServerStatus.PairAgain ->
                            Text(
                                "$server no longer accepts this phone's pairing. Pair $server again above, with a new token from it. Nothing is sent to it until then."
                            )
                        ServerStatus.NoOwnBooks ->
                            Text(
                                "$server cannot take books from this phone (it does not offer client_books), so there is nothing to switch on. Update the companion to use it."
                            )
                        ServerStatus.NothingToRun ->
                            Text(
                                "Nothing to run on $server for this language: $server does not hold its character or voice models."
                            )
                        is ServerStatus.Offered -> Unit
                    }
                leaving?.let { left ->
                    Text(
                        ServerChoices.copiesLeft(left.count, left.server, left.replacing),
                        color = MaterialTheme.colorScheme.error,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = { leaving = null }) { Text("Keep this pairing") }
                        TextButton(
                            onClick = {
                                leaving = null
                                left.proceed()
                            }
                        ) {
                            Text(if (left.replacing) "Pair anyway" else "Disconnect anyway")
                        }
                    }
                }
                // ADR 0021 (Q14): off unless the listener turns it on, and only to this server.
                val context = LocalContext.current
                val telemetry = remember { PhoneTelemetry.store(context) }
                var sending by remember { mutableStateOf(telemetry.sending) }
                val relays by
                    produceState(false, status) {
                        value = withContext(Dispatchers.IO) { runCatching { client.relaysTelemetry() }.getOrDefault(false) }
                    }
                if (relays || sending) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Send diagnostics to $server", modifier = Modifier.weight(1f))
                        Switch(
                            checked = sending,
                            onCheckedChange = {
                                telemetry.sending = it
                                sending = it
                            },
                        )
                    }
                    Text(
                        "How long each step takes, waits for the server and restarts, never a story's text, title, names or files. Off unless you turn it on.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                val syncSupported by
                    produceState(false, status) {
                        value = withContext(Dispatchers.IO) { runCatching { client.supportsSyncPlane() }.getOrDefault(false) }
                    }
                if (syncSupported || syncConfig.enabled) {
                    HorizontalDivider()
                    Text("Encrypted Sync (Opt-in E2EE)", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Syncs reading positions and bookmarks as AES-256-GCM ciphertext. Your passphrase never leaves this phone.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    OutlinedTextField(
                        syncVaultId,
                        { syncVaultId = it },
                        label = { Text("Vault ID") },
                        singleLine = true,
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        syncPassphrase,
                        { syncPassphrase = it },
                        label = { Text("Vault passphrase (min 8 chars)") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        enabled = !busy,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    syncNote?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            enabled = !busy && syncVaultId.isNotBlank() && syncPassphrase.length >= 8,
                            onClick = {
                                busy = true
                                syncNote = null
                                scope.launch {
                                    runCatching {
                                            withContext(Dispatchers.IO) {
                                                val pulled = client.syncPullDeltas(syncVaultId, syncPassphrase, syncConfig.lastCursor)
                                                val nextCursor =
                                                    client.syncPushDelta(
                                                        syncVaultId,
                                                        syncPassphrase,
                                                        JSONObject()
                                                            .put("type", "heartbeat")
                                                            .put("at", System.currentTimeMillis()),
                                                        pulled.lastOrNull()?.cursor ?: syncConfig.lastCursor,
                                                    )
                                                val updated = CompanionClient.SyncConfig(true, syncVaultId, nextCursor)
                                                client.saveSyncConfig(updated)
                                                updated to pulled.size
                                            }
                                        }
                                        .onSuccess { (updated, pulledCount) ->
                                            syncConfig = updated
                                            syncNote = "Synced E2EE vault (${pulledCount} remote delta(s), cursor ${updated.lastCursor})."
                                        }
                                        .onFailure { syncNote = it.message ?: "Encrypted sync failed." }
                                    busy = false
                                }
                            },
                        ) {
                            Text("Sync now")
                        }
                        if (syncConfig.enabled) {
                            TextButton(
                                enabled = !busy,
                                onClick = {
                                    busy = true
                                    scope.launch {
                                        runCatching { withContext(Dispatchers.IO) { client.syncDeleteVault(syncVaultId) } }
                                            .onSuccess {
                                                syncConfig = CompanionClient.SyncConfig()
                                                syncNote = "Vault deleted from companion."
                                            }
                                            .onFailure { syncNote = it.message }
                                        busy = false
                                    }
                                },
                            ) {
                                Text("Delete vault")
                            }
                        }
                    }
                }
                TextButton(
                    enabled = !busy && leaving == null,
                    onClick = { beforeLeaving(replacing = false, proceed = disconnect) },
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
