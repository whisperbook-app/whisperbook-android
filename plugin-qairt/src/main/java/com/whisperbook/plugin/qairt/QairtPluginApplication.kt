package com.whisperbook.plugin.qairt

import android.app.Application
import android.system.Os

/**
 * Isolated OS process for the proprietary Qualcomm QAIRT NPU/GPU Whisperbook plugin (ADR 0024).
 *
 * Sets `ADSP_LIBRARY_PATH` before any DSP call so Hexagon v73 resolves `libQnnHtpV73Skel.so`
 * directly from this plugin APK's own native library directory.
 */
class QairtPluginApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        runCatching {
            Os.setenv("ADSP_LIBRARY_PATH", adspLibraryPath(applicationInfo.nativeLibraryDir), true)
        }
        runCatching { QairtModelStore(this).configureRuntimes() }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_BACKGROUND) {
            runCatching { QairtNativeBridge.unloadModel() }
        }
    }

    companion object {
        fun adspLibraryPath(nativeLibDir: String): String =
            "$nativeLibDir;/vendor/dsp/cdsp;/vendor/lib/rfsa/adsp;/system/lib/rfsa/adsp;/dsp"
    }
}
