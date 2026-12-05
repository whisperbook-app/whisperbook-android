package com.whisperbook.ipc;

import android.os.ParcelFileDescriptor;
import com.whisperbook.ipc.IProcessorCallback;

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
    void stageInputArtifact(String executionId, String sha256, in ParcelFileDescriptor fd);
}
