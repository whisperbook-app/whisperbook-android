package com.whisperbook.plugin.qairt

import java.nio.charset.StandardCharsets

internal interface QairtEventObserver {
    fun onEventBytes(bytes: ByteArray)

    fun isCancelled(): Boolean
}

internal object QairtNativeBridge {
    init {
        System.loadLibrary("whisperbook_qairt_bridge")
    }

    private external fun describeBytes(): ByteArray

    private external fun callWithEventsBytes(
        storeBytes: ByteArray,
        invocationBytes: ByteArray,
        observer: QairtEventObserver,
    ): ByteArray

    external fun unloadModel()

    fun describe(): String = String(describeBytes(), StandardCharsets.UTF_8)

    fun callWithEvents(
        storePath: String,
        invocationJson: String,
        observer: QairtEventObserver,
    ): String =
        String(
            callWithEventsBytes(
                storePath.toByteArray(StandardCharsets.UTF_8),
                invocationJson.toByteArray(StandardCharsets.UTF_8),
                observer,
            ),
            StandardCharsets.UTF_8,
        )
}
