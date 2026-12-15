package com.whisperbook.modular

import java.nio.charset.StandardCharsets

/**
 * Live streaming + cooperative cancellation observer for Contracts v2.0 native processor calls
 * (`wb_<mod>_call_with_events`).
 */
interface NativeEventObserver {
    fun onEvent(event: String)

    fun isCancelled(): Boolean
}

/** Compatibility typealias for existing document import observers. */
typealias NativeDocumentObserver = NativeEventObserver

/**
 * Fast JNI gateway to `libwhisperbook_bridge.so` (Contracts v2.0 + ADR 0027).
 *
 * Uses UTF-8 `ByteArray` payloads across the JNI boundary (backed by `JNI_OnLoad` cached
 * class/method handles in `bridge.cpp`) to avoid repeated reflection and intermediate string copies.
 */
object NativeBridge {
    init {
        System.loadLibrary("whisperbook_bridge")
    }

    private external fun describeBytes(module: String): ByteArray

    private external fun conductorCallBytes(dbPath: String, requestBytes: ByteArray): ByteArray

    private external fun callProcessorBytes(
        module: String,
        storePath: String,
        invocationBytes: ByteArray,
    ): ByteArray

    private external fun callProcessorWithEventsBytes(
        module: String,
        storePath: String,
        invocationBytes: ByteArray,
        observer: NativeEventObserver,
    ): ByteArray

    /** Canonical Contracts v2.0 `Capabilities` JSON for `document`, `cast`, `voice`, or `conductor`. */
    fun describe(module: String): String =
        String(describeBytes(module), StandardCharsets.UTF_8)

    /** Local authority Conductor SQLite call (`wb_conductor_call(db_path, request_json)`). */
    fun conductorCall(dbPath: String, requestJson: String): String =
        String(
            conductorCallBytes(dbPath, requestJson.toByteArray(StandardCharsets.UTF_8)),
            StandardCharsets.UTF_8,
        )

    /** Uniform Contracts v2.0 synchronous processor call returning a JSON array of `Event`s. */
    fun callProcessor(module: String, storePath: String, invocationJson: String): String =
        String(
            callProcessorBytes(module, storePath, invocationJson.toByteArray(StandardCharsets.UTF_8)),
            StandardCharsets.UTF_8,
        )

    /** Uniform Contracts v2.0 streaming + cancellable processor call for any of the 4 processors. */
    fun callProcessorWithEvents(
        module: String,
        storePath: String,
        invocationJson: String,
        observer: NativeEventObserver,
    ): String =
        String(
            callProcessorWithEventsBytes(
                module,
                storePath,
                invocationJson.toByteArray(StandardCharsets.UTF_8),
                observer,
            ),
            StandardCharsets.UTF_8,
        )

    /** A processor's warm-up for a coming call (Cast's `wb_cast_warm`); writes nothing. */
    external fun warm(module: String, storePath: String, request: String): String

    /** Times one of the quick estimate's probes (Cast's `wb_cast_probe`); reads no store, writes nothing. */
    external fun probe(request: String): String

    /** Releases process-local warm neural models (`wb_cast_unload_model` / `wb_voice_release_models`). */
    external fun releaseModels(module: String)

    private val conductorRoundTripLock = Any()

    fun <T> conductorRoundTrip(action: () -> T): T =
        synchronized(conductorRoundTripLock) { action() }
}
