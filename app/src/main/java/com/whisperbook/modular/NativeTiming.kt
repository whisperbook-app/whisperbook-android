package com.whisperbook.modular

import android.content.Context
import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.io.File

/** Temporary, explicit debug probe. Never records DTOs, book identity, text or filesystem paths. */
internal object NativeTiming {
    private val identifier = Regex("[a-z][a-z0-9_.]{0,63}")

    fun <T> measure(context: Context, kind: String, action: String? = null, collection: String? = null,
                    operation: String? = null, block: () -> T): T {
        if (!BuildConfig.DEBUG || !File(context.filesDir, "verification/native-timing.enabled").isFile)
            return block()
        fun label(value: String?) = value?.takeIf { identifier.matches(it) } ?: "none"
        val started = SystemClock.elapsedRealtime()
        try { return block() }
        finally {
            Log.d("WhisperbookNativeTiming", "pid=${Process.myPid()} kind=${label(kind)} action=${label(action)} collection=${label(collection)} operation=${label(operation)} elapsed_ms=${SystemClock.elapsedRealtime() - started}")
        }
    }
}
