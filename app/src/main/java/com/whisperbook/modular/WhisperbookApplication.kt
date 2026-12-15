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
        val shouldTrim =
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                level >= TRIM_MEMORY_UI_HIDDEN
            } else {
                @Suppress("DEPRECATION")
                level >= TRIM_MEMORY_RUNNING_LOW
            }
        if (shouldTrim) {
            runCatching { NativeBridge.releaseModels("voice") }
            runCatching { NativeBridge.releaseModels("cast") }
        }
    }
}
