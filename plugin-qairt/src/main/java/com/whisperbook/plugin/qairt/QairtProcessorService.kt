package com.whisperbook.plugin.qairt

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.ParcelFileDescriptor
import com.whisperbook.ipc.IProcessorCallback
import com.whisperbook.ipc.IWhisperbookProcessor
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject

/**
 * Exported AIDL service exposing Qualcomm QAIRT HTP NPU (`en-speaker-ranker-v2-htp`) and Adreno
 * GPU (`en-speaker-ranker-v2-gpu`) speaker attribution across an OS process/UID boundary (ADR 0024).
 *
 * Security & privacy guarantees:
 * - Zero access to Core's SQLite DB or full CAS.
 * - Transient book artifacts handed over via read-only `ParcelFileDescriptor`s are deleted in
 *   `finally` immediately after execution, leaving only resident model weights and QNN kernel cache.
 */
class QairtProcessorService : Service() {
    private val modelStore by lazy { QairtModelStore(this) }
    private val executor = Executors.newSingleThreadExecutor()
    private val activeCancellations = ConcurrentHashMap<String, AtomicBoolean>()
    private val stagedTransientFiles =
        ConcurrentHashMap<String, java.util.concurrent.CopyOnWriteArrayList<File>>()

    private val binder =
        object : IWhisperbookProcessor.Stub() {
            override fun describe(): String {
                val raw = JSONObject(QairtNativeBridge.describe())
                val qairtProfiles = setOf(QairtModelStore.NPU_PROFILE, QairtModelStore.GPU_PROFILE)
                val ops = raw.optJSONArray("operations") ?: JSONArray()
                val filteredOps = JSONArray()
                for (i in 0 until ops.length()) {
                    val op = ops.getJSONObject(i)
                    val profiles = op.optJSONArray("profiles") ?: JSONArray()
                    val kept = JSONArray()
                    for (j in 0 until profiles.length()) {
                        val p = profiles.getJSONObject(j)
                        if (p.optString("profile_id") in qairtProfiles) kept.put(p)
                    }
                    if (kept.length() > 0) {
                        val copy = JSONObject(op.toString()).put("profiles", kept)
                        filteredOps.put(copy)
                    }
                }
                raw.put("operations", filteredOps)
                raw.put("plugin_installed_profiles", JSONArray(modelStore.readyProfileIds()))
                return raw.toString()
            }

            override fun execute(
                invocationJson: String?,
                inputFds: Array<ParcelFileDescriptor>?,
                inputSha256s: Array<String>?,
                callback: IProcessorCallback?,
            ) {
                if (invocationJson.isNullOrBlank() || callback == null) return
                // Duplicate/retain FDs before returning from Binder call so async thread owns them safely.
                val fdsCopy = inputFds.orEmpty().map { it.dup() }
                val shasCopy = inputSha256s.orEmpty().toList()
                inputFds.orEmpty().forEach { runCatching { it.close() } }

                val execId =
                    runCatching { JSONObject(invocationJson).optString("execution_id") }
                        .getOrDefault("unknown")
                val cancelFlag = AtomicBoolean(false)
                activeCancellations[execId] = cancelFlag

                executor.execute {
                    val residentShas = modelStore.allResidentModelShas()
                    val transientFiles = mutableListOf<File>()
                    stagedTransientFiles.remove(execId)?.let { transientFiles.addAll(it) }
                    val emittedShas = mutableSetOf<String>()
                    try {
                        modelStore.configureRuntimes()
                        // Stage caller's read-only input FDs into store/objects/<sha> (skip resident weights).
                        for (i in shasCopy.indices) {
                            val sha = shasCopy[i]
                            val pfd = fdsCopy.getOrNull(i) ?: continue
                            pfd.use {
                                if (!sha.matches(Regex("[a-f0-9]{64}"))) return@use
                                val dest = modelStore.objectFile(sha)
                                if (sha in residentShas && dest.isFile) return@use
                                if (!dest.isFile) {
                                    ParcelFileDescriptor.AutoCloseInputStream(it).use { inp ->
                                        FileOutputStream(dest).use { out -> inp.copyTo(out) }
                                    }
                                    transientFiles += dest
                                }
                            }
                        }

                        fun forwardOutputArtifact(ref: JSONObject) {
                            val sha = ref.optString("sha256")
                            if (sha.isEmpty() || !emittedShas.add(sha)) return
                            val file = modelStore.objectFile(sha)
                            if (file.isFile) {
                                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                                    .use { pfd ->
                                        callback.onOutputArtifact(ref.toString(), pfd)
                                    }
                                if (sha !in residentShas) transientFiles += file
                            }
                        }

                        QairtNativeBridge.callWithEvents(
                            modelStore.storeDir.path,
                            invocationJson,
                            object : QairtEventObserver {
                                override fun onEventBytes(bytes: ByteArray) {
                                    val jsonStr = String(bytes, StandardCharsets.UTF_8)
                                    val ev = runCatching { JSONObject(jsonStr) }.getOrNull()
                                    if (ev != null) {
                                        when (ev.optString("type")) {
                                            "artifact" ->
                                                ev.optJSONObject("artifact")?.let { forwardOutputArtifact(it) }
                                            "completed" -> {
                                                val refs =
                                                    ev.optJSONObject("result")?.optJSONArray("output_refs")
                                                if (refs != null) {
                                                    for (k in 0 until refs.length()) {
                                                        forwardOutputArtifact(refs.getJSONObject(k))
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    runCatching { callback.onEvent(jsonStr) }
                                }

                                override fun isCancelled(): Boolean = cancelFlag.get()
                            },
                        )
                    } catch (t: Throwable) {
                        val errEvent =
                            JSONObject()
                                .put("type", "failed")
                                .put("execution_id", execId)
                                .put("attempt_id", "plugin")
                                .put("sequence", 9999)
                                .put(
                                    "error",
                                    JSONObject()
                                        .put("code", "unavailable")
                                        .put("message", t.message ?: "QAIRT plugin execution failed")
                                        .put("retryable", false),
                                )
                        runCatching { callback.onEvent(errEvent.toString()) }
                    } finally {
                        fdsCopy.forEach { runCatching { it.close() } }
                        activeCancellations.remove(execId)
                        // Zero book-data retention inside the plugin APK.
                        transientFiles.forEach { f ->
                            if (f.name !in residentShas) runCatching { f.delete() }
                        }
                    }
                }
            }

            override fun cancel(executionId: String?) {
                if (executionId != null) activeCancellations[executionId]?.set(true)
            }

            override fun releaseModels() {
                runCatching { QairtNativeBridge.unloadModel() }
            }

            override fun stageInputArtifact(
                executionId: String?,
                sha256: String?,
                fd: ParcelFileDescriptor?,
            ) {
                if (executionId.isNullOrBlank() || sha256.isNullOrBlank() || fd == null) return
                fd.use { pfd ->
                    if (!sha256.matches(Regex("[a-f0-9]{64}"))) return
                    val residentShas = modelStore.allResidentModelShas()
                    val dest = modelStore.objectFile(sha256)
                    if (sha256 in residentShas && dest.isFile) return
                    if (!dest.isFile) {
                        ParcelFileDescriptor.AutoCloseInputStream(pfd).use { inp ->
                            FileOutputStream(dest).use { out -> inp.copyTo(out) }
                        }
                        stagedTransientFiles
                            .computeIfAbsent(executionId) {
                                java.util.concurrent.CopyOnWriteArrayList()
                            }
                            .add(dest)
                    }
                }
            }
        }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        runCatching { QairtNativeBridge.unloadModel() }
        val residentShas = runCatching { modelStore.allResidentModelShas() }.getOrDefault(emptySet())
        stagedTransientFiles.values.forEach { list ->
            list.forEach { f -> if (f.name !in residentShas) runCatching { f.delete() } }
        }
        stagedTransientFiles.clear()
        executor.shutdownNow()
        super.onDestroy()
    }
}
