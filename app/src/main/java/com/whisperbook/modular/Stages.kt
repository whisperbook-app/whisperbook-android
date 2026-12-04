package com.whisperbook.modular

import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject

/** What a stage call needs besides the invocation itself. */
internal data class StageCall(
    val bookId: String?,
    val profileId: String,
    val documentObserver: NativeEventObserver?,
    val onNativeStart: ((Int) -> Unit)?,
    /** The pairing the step's route names; a server call refuses a pairing that changed since. */
    val pairingId: String? = null,
)

/**
 * Runs one stage invocation, here (in-process JNI or verified external plugin APK) or on a paired
 * server. Returns the `completed` event's `result`; throws [ProcessorFailure] on a `failed` or
 * `cancelled` event or a remote failure.
 */
internal interface Stages {
    fun execute(
        module: String,
        invocation: JSONObject,
        granted: List<JSONObject>,
        call: StageCall,
    ): JSONObject
}

/** The server could not be reached; the stage may run here instead, or wait. */
internal class ServerUnreachable(val server: String, cause: IOException) :
    IOException("Cannot reach $server", cause)

/** The stage can run only on the server, and the server cannot be reached right now. */
internal class WaitingForServer(val server: String) : IllegalStateException("Waiting for $server")

/**
 * The server no longer accepts this phone's pairing: its token was revoked or replaced (HTTP 401),
 * or its certificate is not the pinned one. Waiting cannot help; pairing again does.
 */
internal class PairAgain(val server: String, cause: Throwable? = null) :
    IllegalStateException(
        "$server no longer accepts this phone's pairing. Pair $server again in Settings, Companion server.",
        cause,
    )

/**
 * A story's stage belongs to a server that is no longer the paired one (another was paired since,
 * or none is). It never moves to this phone on its own (ADR 0021): pairing that server again as the
 * same device (its id comes back, [Offload.pairingIdFor]) or importing the story again helps.
 */
internal class RouteUnpaired :
    IllegalStateException(
        "This story was imported with a server that is no longer paired here (another server was paired since, or its certificate changed). Import the story again, or pair the original server again in Settings, Companion server, with the same device name."
    )

/**
 * Local processor execution via Contracts v2.0 uniform C ABI (`InProcessJniTransport`) or an
 * installed, trusted external plugin APK (`PluginBinderTransport`, ADR 0024).
 */
internal class LocalStages(private val composition: NativeComposition) : Stages {
    override fun execute(
        module: String,
        invocation: JSONObject,
        granted: List<JSONObject>,
        call: StageCall,
    ): JSONObject {
        val context = composition.context
        val store = composition.store
        val operation = invocation.getJSONObject("request").getString("operation_id")
        val onNativeStart = call.onNativeStart
        val observer = call.documentObserver

        // Route non-core profiles (e.g., GPL Piper French or proprietary QAIRT HTP/GPU) to a
        // verified external signed plugin APK over AIDL Binder IPC when installed (ADR 0024).
        val plugin =
            if (isExternalPluginProfile(call.profileId)) {
                PluginDiscovery(context).findUsablePluginFor(operation, call.profileId)
            } else null

        val events: List<JSONObject> =
            if (plugin != null) {
                NativeTiming.measure(context, "stage_plugin", operation = operation) {
                    onNativeStart?.invoke(granted.size)
                    PluginDiscovery(context).execute(plugin, invocation, store, granted, observer)
                }
            } else if (module == "conductor") {
                NativeTiming.measure(
                    context,
                    "conductor",
                    action = "execute",
                    operation = operation,
                ) {
                    NativeBridge.conductorRoundTrip {
                        onNativeStart?.invoke(granted.size)
                        val raw =
                            NativeTiming.measure(
                                context,
                                "conductor_native",
                                action = "execute",
                                operation = operation,
                            ) {
                                if (observer != null) {
                                    NativeBridge.callProcessorWithEvents(
                                        "conductor",
                                        store.path,
                                        invocation.toString(),
                                        observer,
                                    )
                                } else {
                                    NativeBridge.callProcessor(
                                        "conductor",
                                        store.path,
                                        invocation.toString(),
                                    )
                                }
                            }
                        parseEventArray(raw)
                    }
                }
            } else {
                val raw =
                    NativeTiming.measure(context, "stage_native", operation = operation) {
                        NativeDeadline.run(composition, module) {
                            onNativeStart?.invoke(granted.size)
                            if (observer != null) {
                                NativeBridge.callProcessorWithEvents(
                                    module,
                                    store.path,
                                    invocation.toString(),
                                    observer,
                                )
                            } else {
                                NativeBridge.callProcessor(
                                    module,
                                    store.path,
                                    invocation.toString(),
                                )
                            }
                        }
                    }
                parseEventArray(raw)
            }

        events
            .firstOrNull { it.optString("type") == "cancelled" }
            ?.let {
                throw java.util.concurrent.CancellationException(
                    it.optJSONObject("error")?.optString("message")?.takeIf { m -> m.isNotEmpty() }
                        ?: "Operation was cancelled."
                )
            }
        events
            .firstOrNull { it.optString("type") == "failed" || it.has("error") }
            ?.let {
                val error = it.optJSONObject("error")
                throw ProcessorFailure(
                    module,
                    operation,
                    call.profileId,
                    error?.optString("code") ?: "unknown",
                    error?.optString("message") ?: "Preparation failed",
                )
            }
        val completed =
            events.lastOrNull { it.optString("type") == "completed" }
                ?: error("Processor did not complete")
        return completed.getJSONObject("result")
    }

    companion object {
        private val EXTERNAL_PLUGIN_PROFILES =
            setOf(
                "piper-fr-v2",
                CastRouting.NPU_PROFILE,
                CastRouting.GPU_PROFILE,
            )

        internal fun isExternalPluginProfile(profileId: String): Boolean =
            profileId in EXTERNAL_PLUGIN_PROFILES

        /** Parses a Contracts v2.0 JSON array of `Event`s returned by the C ABI. */
        internal fun parseEventArray(raw: String): List<JSONObject> {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return emptyList()
            return if (trimmed.startsWith("[")) {
                val array = JSONArray(trimmed)
                (0 until array.length()).map { array.getJSONObject(it) }
            } else {
                trimmed
                    .lineSequence()
                    .filter { it.isNotBlank() }
                    .map { JSONObject(it) }
                    .toList()
            }
        }
    }
}

/**
 * A paired Companion v2 server: the request goes up over HTTPS + SSE/long-poll + streaming CAS,
 * and the verified result artifacts come back into the local store (ADR 0028).
 */
internal class RemoteStages(
    private val composition: NativeComposition,
    private val client: CompanionClient,
) : Stages {
    override fun execute(
        module: String,
        invocation: JSONObject,
        granted: List<JSONObject>,
        call: StageCall,
    ): JSONObject {
        val request = invocation.getJSONObject("request")
        val operation = request.getString("operation_id")
        val scope = call.bookId ?: error("A local book scope is required for companion work.")
        val summary = client.connectionSummary()
        if (summary == null)
            throw ServerUnreachable("the server", IOException("No companion is paired"))
        val server = summary.endpoint
        var localFailure: IOException? = null
        try {
            return client.executeStreaming(
                "$scope:$operation:${NativeComposition.digest(NativeComposition.canonical(request).toByteArray())}",
                request,
                inputFile = { ref ->
                    try {
                        composition.objectFile(ref)
                    } catch (e: IOException) {
                        localFailure = e
                        throw e
                    }
                },
                storeStream = { ref, input ->
                    try {
                        val actual =
                            composition.putStream(
                                input,
                                ref.getString("schema_id"),
                                ref.getString("media_type"),
                                ref.getInt("schema_version"),
                            )
                        require(
                            NativeComposition.canonical(actual) == NativeComposition.canonical(ref)
                        ) {
                            "Companion artifact identity changed."
                        }
                    } catch (e: IOException) {
                        localFailure = e
                        throw e
                    }
                },
                bookId = scope,
                expectedPairing = call.pairingId,
            )
        } catch (e: IOException) {
            throw RemoteErrors.map(module, operation, call.profileId, server, e, localFailure)
        }
    }
}

/** Which failures of a server call mean "cannot reach it", and which are its answer. */
internal object RemoteErrors {
    private val UNREACHABLE_STATUS = setOf(502, 503, 504)

    enum class Kind {
        UNREACHABLE,
        PAIR_AGAIN,
        REFUSED,
    }

    fun kind(status: Int?, e: Throwable): Kind =
        when {
            status == 401 || trustFailed(e) -> Kind.PAIR_AGAIN
            status == null || status in UNREACHABLE_STATUS -> Kind.UNREACHABLE
            else -> Kind.REFUSED
        }

    private fun trustFailed(e: Throwable): Boolean =
        generateSequence(e) { it.cause }
            .take(8)
            .any {
                it is javax.net.ssl.SSLPeerUnverifiedException ||
                    it is java.security.cert.CertificateException
            }

    fun statusOf(e: Throwable): Int? = (e as? CompanionClient.HttpException)?.status

    fun needsPairing(e: Throwable): Boolean = kind(statusOf(e), e) == Kind.PAIR_AGAIN

    fun startFailure(server: String, status: Int?, code: String?, e: Exception): Exception =
        when (kind(status, e)) {
            Kind.PAIR_AGAIN -> PairAgain(server, e)
            Kind.REFUSED ->
                IllegalStateException(
                    "$server refused this import (${code?.takeIf { it.isNotEmpty() } ?: "HTTP $status"}). Try again, or keep it on the phone.",
                    e,
                )
            Kind.UNREACHABLE ->
                IllegalStateException(
                    "Cannot reach $server to start this import. Try again, or keep it on the phone.",
                    e,
                )
        }

    fun map(
        module: String,
        operation: String,
        profileId: String,
        server: String,
        e: IOException,
        localFailure: IOException? = null,
    ): Exception =
        when {
            e === localFailure -> e
            isInterruption(e) -> {
                Thread.currentThread().interrupt()
                java.util.concurrent.CancellationException("Interrupted").apply { initCause(e) }
            }
            e is CompanionClient.RemoteExecutionException ->
                ProcessorFailure(
                    module,
                    operation,
                    profileId,
                    e.error.optString("code", "unknown"),
                    e.error.optString("message", "Remote execution failed"),
                )
            else ->
                when (kind(statusOf(e), e)) {
                    Kind.PAIR_AGAIN -> PairAgain(ServerName.of(server), e)
                    Kind.REFUSED -> {
                        val http = e as CompanionClient.HttpException
                        val error = http.response.optJSONObject("error")
                        ProcessorFailure(
                            module,
                            operation,
                            profileId,
                            error?.optString("code")?.takeIf { it.isNotEmpty() }
                                ?: "http_${http.status}",
                            e.message ?: "Companion HTTP ${http.status}",
                        )
                    }
                    Kind.UNREACHABLE -> ServerUnreachable(server, e)
                }
        }
}
