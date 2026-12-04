package com.whisperbook.modular

import android.app.Application

/**
 * Process-wide Whisperbook Application hosting [WhisperbookAppGraph] so imports, plugin discovery,
 * companion discovery, and playback state survive Activity rotation and configuration changes
 * (ADR 0027).
 */
class WhisperbookApplication : Application() {
    lateinit var appGraph: WhisperbookAppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        appGraph = WhisperbookAppGraph(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW) {
            runCatching { NativeBridge.releaseModels("voice") }
            runCatching { NativeBridge.releaseModels("cast") }
        }
    }
}
