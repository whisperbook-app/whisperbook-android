package com.whisperbook.modular

import java.io.IOException
import org.json.JSONObject

/** What a stage call needs besides the invocation itself. */
internal data class StageCall(
    val bookId: String?,
    val profileId: String,
    val documentObserver: NativeDocumentObserver?,
    val onNativeStart: ((Int) -> Unit)?,
    /** The pairing the step's route names; a server call refuses a pairing that changed since. */
    val pairingId: String? = null,
)

/**
 * Runs one stage invocation, here or on a paired server. Returns the `completed` event's `result`;
 * throws [ProcessorFailure] on a `failed` event or a remote failure.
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
 * or none is), and this phone cannot run it: pairing that server again as the same device (its id
 * comes back, [Offload.pairingIdFor]) or importing the story again helps.
 */
internal class RouteUnpaired :
    IllegalStateException(
        "This story was imported with a server that is no longer paired here (another server was paired since, or its certificate changed). Import the story again, or pair the original server again in Settings, Companion server, with the same device name."
    )

/** This phone's own processors, as every stage ran before servers. */
internal class LocalStages(private val composition: NativeComposition) : Stages {
    override fun execute(
        module: String,
        invocation: JSONObject,
        granted: List<JSONObject>,
        call: StageCall,
    ): JSONObject {
        val context = composition.context
        val store = composition.store
        val database = composition.database
        val operation = invocation.getJSONObject("request").getString("operation_id")
        val onNativeStart = call.onNativeStart
        val documentObserver = call.documentObserver
        val events =
            if (module == "conductor") {
                val wrapper =
                    JSONObject()
                        .put("schema_version", 1)
                        .put("action", "execute")
                        .put("store_path", store.path)
                        .put("invocation", invocation)
                NativeTiming.measure(
                    context,
                    "conductor",
                    action = "execute",
                    operation = operation,
                ) {
                    NativeBridge.conductorRoundTrip {
                        onNativeStart?.invoke(granted.size)
                        val response =
                            JSONObject(
                                NativeTiming.measure(
                                    context,
                                    "conductor_native",
                                    action = "execute",
                                    operation = operation,
                                ) {
                                    NativeBridge.call(module, database, wrapper.toString())
                                }
                            )
                        check(response.optBoolean("ok")) {
                            response.optJSONObject("error")?.optString("message")
                                ?: "Planning failed"
                        }
                        val array = response.getJSONArray("result")
                        (0 until array.length()).map { array.getJSONObject(it) }
                    }
                }
            } else {
                val response =
                    NativeTiming.measure(context, "stage_native", operation = operation) {
                        NativeDeadline.run(composition, module) {
                            onNativeStart?.invoke(granted.size)
                            if (module == "document" && documentObserver != null)
                                NativeBridge.callDocument(
                                    store.path,
                                    invocation.toString(),
                                    documentObserver,
                                )
                            else NativeBridge.call(module, store.path, invocation.toString())
                        }
                    }
                val parsed =
                    response
                        .lineSequence()
                        .filter { it.isNotBlank() }
                        .map { JSONObject(it) }
                        .toList()
                parsed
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
}

/**
 * A paired Companion server: the request goes up, the result's artifacts come back into the store.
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
        // An unpaired phone has no server to reach.
        val summary = client.connectionSummary()
        if (summary == null)
            throw ServerUnreachable("the server", IOException("No companion is paired"))
        // Read before the call: a credential read failing in the catch must not hide the failure.
        val server = summary.endpoint
        // Failures of this phone's own files and store are not the server's: they propagate as they
        // would locally.
        var localFailure: IOException? = null
        try {
            return client.execute(
                "$scope:$operation:${NativeComposition.digest(NativeComposition.canonical(request).toByteArray())}",
                request,
                inputBytes = {
                    try {
                        composition.objectFile(it).readBytes()
                    } catch (e: IOException) {
                        localFailure = e
                        throw e
                    }
                },
                storeBytes = { ref, bytes ->
                    try {
                        val actual =
                            composition.put(
                                bytes,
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
            throw RemoteErrors.map(
                module,
                operation,
                call.profileId,
                server,
                e,
                localFailure,
            )
        }
    }
}

/** Which failures of a server call mean "cannot reach it", and which are its answer. */
internal object RemoteErrors {
    private val UNREACHABLE_STATUS = setOf(502, 503, 504)

    /** What a failure of a server call means to the listener. */
    enum class Kind {
        /** The server is away (or a connection dropped): waited for, or run here. */
        UNREACHABLE,
        /** The server no longer accepts this pairing: only pairing again helps. */
        PAIR_AGAIN,
        /** The server answered and refused: its answer, with its code. */
        REFUSED,
    }

    /**
     * [status] is the HTTP status the server answered with, null when it did not answer. A 401 is a
     * token revoked or replaced; a certificate the pinned trust refused (the pin's check, the
     * hostname's, the validity) is a server that changed: both need a new pairing.
     */
    fun kind(status: Int?, e: Throwable): Kind =
        when {
            status == 401 || trustFailed(e) -> Kind.PAIR_AGAIN
            status == null || status in UNREACHABLE_STATUS -> Kind.UNREACHABLE
            else -> Kind.REFUSED
        }

    private fun trustFailed(e: Throwable): Boolean =
        generateSequence(e) { it.cause }.take(8).any {
            it is javax.net.ssl.SSLPeerUnverifiedException ||
                it is java.security.cert.CertificateException
        }

    /** The HTTP status of a failure the server answered, else null. */
    fun statusOf(e: Throwable): Int? = (e as? CompanionClient.HttpException)?.status

    fun needsPairing(e: Throwable): Boolean = kind(statusOf(e), e) == Kind.PAIR_AGAIN

    /**
     * Why an import could not start on [server] ([status] and [code] of its answer, if any): a new
     * pairing, the server's refusal named by its code, or a server that cannot be reached.
     */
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
        /** The failure of this phone's own file or store, if [e] is it: it propagates as it is. */
        localFailure: IOException? = null,
    ): Exception =
        when {
            e === localFailure -> e
            // A stop is not the server being away: the work ends, and the interrupt stays set.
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
                    // Never waited for: the pairing is what must change.
                    Kind.PAIR_AGAIN -> PairAgain(ServerName.of(server), e)
                    Kind.REFUSED -> {
                        val http = e as CompanionClient.HttpException
                        val error = http.response.optJSONObject("error")
                        ProcessorFailure(
                            module,
                            operation,
                            profileId,
                            error?.optString("code")?.takeIf { it.isNotEmpty() } ?: "http_${http.status}",
                            e.message ?: "Companion HTTP ${http.status}",
                        )
                    }
                    // Any other transport failure is a connection that dropped (a stopped server
                    // ends a request with "unexpected end of stream", an EOFException): the server
                    // is waited for.
                    Kind.UNREACHABLE -> ServerUnreachable(server, e)
                }
        }
}
