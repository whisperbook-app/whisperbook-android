package com.whisperbook.modular

import java.io.IOException
import org.json.JSONObject

/** What a stage call needs besides the invocation itself. */
internal data class StageCall(
    val bookId: String?,
    val profileId: String,
    val documentObserver: NativeDocumentObserver?,
    val onNativeStart: ((Int) -> Unit)?,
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
        try {
            return client.execute(
                "$scope:$operation:${NativeComposition.digest(NativeComposition.canonical(request).toByteArray())}",
                request,
                inputBytes = { composition.objectFile(it).readBytes() },
                storeBytes = { ref, bytes ->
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
                },
            )
        } catch (e: CompanionClient.RemoteExecutionException) {
            throw ProcessorFailure(
                module,
                operation,
                call.profileId,
                e.error.optString("code", "unknown"),
                e.error.optString("message", "Remote execution failed"),
            )
        } catch (e: CompanionClient.HttpException) {
            throw e
        } catch (e: IOException) {
            throw ServerUnreachable(client.connectionSummary()?.endpoint ?: "the server", e)
        }
    }
}
