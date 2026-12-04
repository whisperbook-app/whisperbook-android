package com.whisperbook.modular

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import com.whisperbook.ipc.IProcessorCallback
import com.whisperbook.ipc.IWhisperbookProcessor
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONArray
import org.json.JSONObject

/**
 * Discovers, verifies, and invokes optional signed external Whisperbook processor plugin APKs
 * over `IWhisperbookProcessor` AIDL Binder IPC (ADR 0024).
 *
 * Examples:
 * - `com.whisperbook.plugin.piper` (GPL-3.0 Piper French VITS voice plugin)
 * - `com.whisperbook.plugin.qairt` (Proprietary Qualcomm QAIRT HTP/GPU Cast ranker plugin)
 */
internal class PluginDiscovery(private val context: Context) {
    data class PluginLicence(
        val id: String,
        val name: String,
        val spdx: String,
        val commercialUse: String,
        val acceptanceRequired: Boolean,
        val url: String?,
        val text: String?,
    )

    data class DiscoveredPlugin(
        val packageName: String,
        val serviceName: String,
        val label: String,
        val signingSha256: String,
        val signatureTrusted: Boolean,
        val wireVersion: String,
        val adapterId: String,
        val adapterVersion: String,
        val operations: List<String>,
        val profileIds: List<String>,
        val licences: List<PluginLicence>,
        val accepted: Boolean,
    ) {
        val component: ComponentName
            get() = ComponentName(packageName, serviceName)

        val needsLicenceAcceptance: Boolean
            get() = licences.any { it.acceptanceRequired } && !accepted

        val usable: Boolean
            get() = signatureTrusted && wireVersion == EXPECTED_WIRE_VERSION && !needsLicenceAcceptance
    }

    private val prefsFile: File
        get() = File(File(context.filesDir, "library"), "plugin-trust.json")

    fun acceptedPlugins(): Map<String, String> =
        runCatching {
                val obj = JSONObject(prefsFile.readText())
                val out = mutableMapOf<String, String>()
                obj.keys().forEach { k -> out[k] = obj.optString(k) }
                out
            }
            .getOrDefault(emptyMap())

    fun acceptPluginLicence(packageName: String, signingSha256: String) {
        val obj = runCatching { JSONObject(prefsFile.readText()) }.getOrDefault(JSONObject())
        obj.put(packageName, signingSha256)
        NativeComposition.atomic(prefsFile, obj.toString().toByteArray())
    }

    fun revokePluginAcceptance(packageName: String) {
        val obj = runCatching { JSONObject(prefsFile.readText()) }.getOrDefault(JSONObject())
        obj.remove(packageName)
        NativeComposition.atomic(prefsFile, obj.toString().toByteArray())
    }

    /** Discovers installed plugin APKs advertising [ACTION_PROCESSOR_PLUGIN] and queries `describe()`. */
    fun discover(): List<DiscoveredPlugin> {
        val pm = context.packageManager
        val hostSigners = signingDigests(pm, context.packageName)
        val accepted = acceptedPlugins()
        val intent = Intent(ACTION_PROCESSOR_PLUGIN)
        val resolved =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentServices(intent, PackageManager.ResolveInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentServices(intent, 0)
            }

        return resolved.mapNotNull { info ->
            val svc = info.serviceInfo ?: return@mapNotNull null
            val pkg = svc.packageName
            if (pkg == context.packageName) return@mapNotNull null
            val signers = signingDigests(pm, pkg)
            val primarySha = signers.firstOrNull() ?: return@mapNotNull null
            val trusted =
                signers.any { it in hostSigners } || accepted[pkg]?.equals(primarySha, ignoreCase = true) == true
            val label = info.loadLabel(pm)?.toString()?.takeIf { it.isNotBlank() } ?: pkg
            val described =
                if (trusted) runCatching { queryDescribe(ComponentName(pkg, svc.name)) }.getOrNull()
                else null
            parsePlugin(
                packageName = pkg,
                serviceName = svc.name,
                label = label,
                signingSha256 = primarySha,
                signatureTrusted = trusted,
                capabilities = described,
                accepted = accepted[pkg]?.equals(primarySha, ignoreCase = true) == true,
            )
        }
    }

    fun findUsablePluginFor(operationId: String, profileId: String): DiscoveredPlugin? =
        discover().firstOrNull {
            it.usable && operationId in it.operations && profileId in it.profileIds
        }

    private fun queryDescribe(component: ComponentName): JSONObject? {
        val latch = CountDownLatch(1)
        val result = AtomicReference<JSONObject?>(null)
        val connection =
            object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                    try {
                        val proxy = IWhisperbookProcessor.Stub.asInterface(service)
                        val json = proxy?.describe()
                        if (!json.isNullOrBlank()) result.set(JSONObject(json))
                    } catch (_: Exception) {
                    } finally {
                        latch.countDown()
                    }
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    latch.countDown()
                }
            }
        val intent = Intent(ACTION_PROCESSOR_PLUGIN).setComponent(component)
        if (!context.bindService(intent, connection, Context.BIND_AUTO_CREATE)) return null
        try {
            latch.await(5, TimeUnit.SECONDS)
            return result.get()
        } finally {
            runCatching { context.unbindService(connection) }
        }
    }

    /**
     * Executes a Contracts v2.0 invocation against a verified external plugin APK over Binder IPC,
     * streaming events via [IProcessorCallback] and passing read-only [ParcelFileDescriptor] handles
     * for granted CAS artifacts.
     */
    fun execute(
        plugin: DiscoveredPlugin,
        invocation: JSONObject,
        store: File,
        granted: List<JSONObject>,
        observer: NativeEventObserver? = null,
    ): List<JSONObject> {
        check(plugin.usable) {
            "Plugin ${plugin.label} requires signature trust and licence acceptance before use."
        }
        val connectLatch = CountDownLatch(1)
        val binderRef = AtomicReference<IWhisperbookProcessor?>(null)
        val connection =
            object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                    binderRef.set(IWhisperbookProcessor.Stub.asInterface(service))
                    connectLatch.countDown()
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    binderRef.set(null)
                    connectLatch.countDown()
                }
            }
        val intent = Intent(ACTION_PROCESSOR_PLUGIN).setComponent(plugin.component)
        check(context.bindService(intent, connection, Context.BIND_AUTO_CREATE)) {
            "Could not bind external processor plugin ${plugin.label}."
        }
        val fds = mutableListOf<ParcelFileDescriptor>()
        try {
            check(connectLatch.await(10, TimeUnit.SECONDS)) {
                "Timed out connecting to plugin ${plugin.label}."
            }
            val proxy = binderRef.get() ?: error("Plugin ${plugin.label} disconnected before execution.")
            val shas = mutableListOf<String>()
            for (ref in granted) {
                val sha = ref.getString("sha256")
                val file = File(store, "objects/$sha")
                if (file.isFile) {
                    fds += ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                    shas += sha
                }
            }
            val events = java.util.Collections.synchronizedList(mutableListOf<JSONObject>())
            val doneLatch = CountDownLatch(1)
            val callback =
                object : IProcessorCallback.Stub() {
                    override fun onEvent(eventJson: String?) {
                        if (eventJson.isNullOrBlank()) return
                        val ev = runCatching { JSONObject(eventJson) }.getOrNull() ?: return
                        events.add(ev)
                        observer?.onEvent(eventJson)
                        val type = ev.optString("type")
                        if (type == "completed" || type == "failed" || type == "cancelled") {
                            doneLatch.countDown()
                        }
                    }
                }
            proxy.execute(invocation.toString(), fds.toTypedArray(), shas.toTypedArray(), callback)
            val execId = invocation.optString("execution_id")
            while (!doneLatch.await(150, TimeUnit.MILLISECONDS)) {
                if (observer?.isCancelled() == true) {
                    runCatching { proxy.cancel(execId) }
                    break
                }
            }
            return events.toList()
        } finally {
            fds.forEach { runCatching { it.close() } }
            runCatching { context.unbindService(connection) }
        }
    }

    companion object {
        const val ACTION_PROCESSOR_PLUGIN = "com.whisperbook.action.PROCESSOR_PLUGIN"
        const val EXPECTED_WIRE_VERSION = "2.0.0"

        internal fun parsePlugin(
            packageName: String,
            serviceName: String,
            label: String,
            signingSha256: String,
            signatureTrusted: Boolean,
            capabilities: JSONObject?,
            accepted: Boolean,
        ): DiscoveredPlugin {
            val wireVersion = capabilities?.optString("wire_version").orEmpty()
            val adapterId = capabilities?.optString("adapter_id").orEmpty()
            val adapterVersion = capabilities?.optString("adapter_version").orEmpty()
            val ops = mutableListOf<String>()
            val profiles = linkedSetOf<String>()
            val licences = mutableListOf<PluginLicence>()
            val seenLicenceIds = mutableSetOf<String>()

            val opsArr = capabilities?.optJSONArray("operations") ?: JSONArray()
            for (i in 0 until opsArr.length()) {
                val op = opsArr.optJSONObject(i) ?: continue
                val opId = op.optString("operation_id")
                if (opId.isNotEmpty()) ops += opId
                val profArr = op.optJSONArray("profiles") ?: JSONArray()
                for (j in 0 until profArr.length()) {
                    val prof = profArr.optJSONObject(j) ?: continue
                    val pid = prof.optString("profile_id")
                    if (pid.isNotEmpty()) profiles += pid
                    val licArr = prof.optJSONArray("licences") ?: JSONArray()
                    for (k in 0 until licArr.length()) {
                        val lic = licArr.optJSONObject(k) ?: continue
                        val lid = lic.optString("id")
                        if (lid.isNotEmpty() && seenLicenceIds.add(lid)) {
                            licences +=
                                PluginLicence(
                                    id = lid,
                                    name = lic.optString("name", lid),
                                    spdx = lic.optString("spdx", "UNKNOWN"),
                                    commercialUse = lic.optString("commercial_use", "unknown"),
                                    acceptanceRequired = lic.optBoolean("acceptance_required", false),
                                    url = lic.optString("url").takeIf { it.isNotEmpty() },
                                    text = lic.optString("text").takeIf { it.isNotEmpty() },
                                )
                        }
                    }
                }
            }
            return DiscoveredPlugin(
                packageName = packageName,
                serviceName = serviceName,
                label = label,
                signingSha256 = signingSha256,
                signatureTrusted = signatureTrusted,
                wireVersion = wireVersion,
                adapterId = adapterId,
                adapterVersion = adapterVersion,
                operations = ops,
                profileIds = profiles.toList(),
                licences = licences,
                accepted = accepted,
            )
        }

        private fun signingDigests(pm: PackageManager, packageName: String): Set<String> =
            runCatching {
                    val info =
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                            pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                        } else {
                            @Suppress("DEPRECATION")
                            pm.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
                        }
                    val sigs =
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                            info.signingInfo?.apkContentsSigners
                                ?: info.signingInfo?.signingCertificateHistory
                                ?: emptyArray()
                        } else {
                            @Suppress("DEPRECATION")
                            info.signatures ?: emptyArray()
                        }
                    sigs.map { sig ->
                            MessageDigest.getInstance("SHA-256")
                                .digest(sig.toByteArray())
                                .joinToString("") { "%02x".format(it) }
                        }
                        .toSet()
                }
                .getOrDefault(emptySet())
    }
}
