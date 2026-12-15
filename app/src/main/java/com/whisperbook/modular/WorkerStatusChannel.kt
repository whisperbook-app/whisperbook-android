package com.whisperbook.modular

import android.os.RemoteCallbackList
import com.whisperbook.ipc.IWorkerControl
import com.whisperbook.ipc.IWorkerStatusListener
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONObject

/**
 * Push-based Binder IPC status broadcaster shared by `:import`, `:preparation`, and `:modelsetup`.
 *
 * Workers publish every state transition over Binder to bound UI clients (zero filesystem polling
 * while bound) while continuing to persist atomic checkpoint JSON files for crash/restart recovery.
 */
internal class WorkerStatusChannel(
    private val workerKind: String,
    private val onPauseOrCancel: (String) -> Unit,
) {
    private val listeners = RemoteCallbackList<IWorkerStatusListener>()
    private val latest = AtomicReference("{}")

    val binder: IWorkerControl.Stub =
        object : IWorkerControl.Stub() {
            override fun currentStatus(): String = latest.get()

            override fun registerListener(listener: IWorkerStatusListener?) {
                if (listener != null) {
                    listeners.register(listener)
                    runCatching { listener.onStatus(workerKind, latest.get()) }
                }
            }

            override fun unregisterListener(listener: IWorkerStatusListener?) {
                if (listener != null) listeners.unregister(listener)
            }

            override fun requestPauseOrCancel(scopeId: String?) {
                onPauseOrCancel(scopeId.orEmpty())
            }
        }

    fun publish(status: JSONObject) {
        val json = status.toString()
        latest.set(json)
        val count = listeners.beginBroadcast()
        try {
            for (i in 0 until count) {
                runCatching { listeners.getBroadcastItem(i).onStatus(workerKind, json) }
            }
        } finally {
            listeners.finishBroadcast()
        }
    }

    fun kill() {
        listeners.kill()
    }
}
