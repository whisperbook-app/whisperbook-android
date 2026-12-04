package com.whisperbook.ipc;

oneway interface IProcessorCallback {
    void onEvent(String eventJson);
}
