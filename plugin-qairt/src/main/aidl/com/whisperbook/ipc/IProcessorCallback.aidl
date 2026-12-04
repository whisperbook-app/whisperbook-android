package com.whisperbook.ipc;

import android.os.ParcelFileDescriptor;

interface IProcessorCallback {
    void onOutputArtifact(String artifactRefJson, in ParcelFileDescriptor fd);
    void onEvent(String eventJson);
}
