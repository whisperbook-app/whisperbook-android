package com.whisperbook.ipc;

/**
 * Push-based worker status listener delivered over Binder IPC from :import, :preparation,
 * and :modelsetup to the main UI process (replacing 500ms/700ms filesystem polling).
 */
oneway interface IWorkerStatusListener {
    void onStatus(String workerKind, String statusJson);
}
