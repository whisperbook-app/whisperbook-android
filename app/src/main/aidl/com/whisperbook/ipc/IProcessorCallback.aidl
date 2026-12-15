package com.whisperbook.ipc;

import android.os.ParcelFileDescriptor;

/**
 * Synchronous callback for Contracts v2.0 Binder IPC plugin execution (ADR 0024).
 *
 * Non-oneway guarantees strict FIFO delivery so every output artifact FD is verified and
 * persisted into the caller's CAS store before the terminal `completed` event arrives.
 */
interface IProcessorCallback {
    void onOutputArtifact(String artifactRefJson, in ParcelFileDescriptor fd);
    void onEvent(String eventJson);
}
