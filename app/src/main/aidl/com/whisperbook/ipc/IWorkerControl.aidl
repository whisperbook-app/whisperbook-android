package com.whisperbook.ipc;

import com.whisperbook.ipc.IWorkerStatusListener;

/**
 * Bound control channel exposed by :import, :preparation, and :modelsetup services.
 */
interface IWorkerControl {
    String currentStatus();
    void registerListener(IWorkerStatusListener listener);
    void unregisterListener(IWorkerStatusListener listener);
    void requestPauseOrCancel(String scopeId);
}
