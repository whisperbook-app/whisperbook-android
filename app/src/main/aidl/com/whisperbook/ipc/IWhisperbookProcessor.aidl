package com.whisperbook.ipc;

import android.os.ParcelFileDescriptor;
import com.whisperbook.ipc.IProcessorCallback;

/**
 * Shared Contracts v2.1 Binder IPC interface implemented both by internal worker processes
 * and optional external Whisperbook plugin APKs (ADR 0024, ADR 0027, ADR 0029).
 */
interface IWhisperbookProcessor {
    String describe();
    void execute(
        String invocationJson,
        in ParcelFileDescriptor[] inputFds,
        in String[] inputSha256s,
        IProcessorCallback callback
    );
    void cancel(String executionId);
    void releaseModels();
    /** Stage one read-only input artifact for large (>32 FD) omnibus invocations (v2.1+). */
    void stageInputArtifact(String executionId, String sha256, in ParcelFileDescriptor fd);
}
