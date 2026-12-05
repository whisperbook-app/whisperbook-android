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
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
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
 * - `com.whisperbook.plugin.qairt` (Proprietary Qualcomm QAIRT HTP/GPU Cast ranker plugin)
 * - `com.whisperbook.plugin.piper.fr` (GPL-3.0 Piper French VITS voice plugin)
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
        /** Profiles whose resident model weights and runtime pins are verified ready inside the plugin. */
        val readyProfileIds: List<String> = emptyList(),
        /** Full Contracts v2.0 execution profile descriptors keyed by `profile_id`. */
        val profileEntries: Map<String, JSONObject> = emptyMap(),
    ) {
        val component: ComponentName
            get() = ComponentName(packageName, serviceName)

        val needsLicenceAcceptance: Boolean
            get() = licences.any { it.acceptanceRequired } && !accepted

        val usable: Boolean
            get() =
                signatureTrusted &&
                    DereferencedGrants.isCompatibleWireVersion(wireVersion) &&
                    !needsLicenceAcceptance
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

    /**
     * Returns the highest-priority ready Contracts v2.0 `execution_profile` JSON offered by an
     * enabled, trusted plugin whose model weights are installed locally in that plugin.
     */
    fun findReadyProfile(operationId: String, preferredProfileIds: List<String>): JSONObject? {
        if (preferredProfileIds.isEmpty()) return null
        val plugins = discover().filter { it.usable && operationId in it.operations }
        for (pid in preferredProfileIds) {
            val match = plugins.firstOrNull { pid in it.readyProfileIds && it.profileEntries.containsKey(pid) }
            if (match != null) {
                val entry = match.profileEntries.getValue(pid)
                return JSONObject()
                    .put("profile_id", entry.getString("profile_id"))
                    .put("adapter_id", entry.getString("adapter_id"))
                    .put("adapter_version", entry.getString("adapter_version"))
                    .put("model_assets", entry.optJSONArray("model_assets") ?: JSONArray())
                    .put(
                        "semantic_settings",
                        entry.optJSONObject("semantic_settings") ?: JSONObject(),
                    )
                    .apply {
                        entry.optJSONObject("default_runtime_hints")?.let { put("runtime_hints", it) }
                    }
            }
        }
        return null
    }

    fun manageModelsIntent(packageName: String): Intent =
        Intent(ACTION_MANAGE_PLUGIN_MODELS)
            .setPackage(packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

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
     * passing read-only [ParcelFileDescriptor] handles for local CAS inputs and receiving verified
     * output artifacts back via [IProcessorCallback.onOutputArtifact] before terminal events.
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
            val execId = invocation.optString("execution_id")
            val coreFiles = mutableListOf<Pair<String, File>>()
            for (ref in granted) {
                val sha = ref.getString("sha256")
                val file = File(store, "objects/$sha")
                // Model assets live inside the plugin's own CAS; only core-held artifacts are handed over.
                if (file.isFile) {
                    coreFiles += sha to file
                }
            }
            val shas = mutableListOf<String>()
            val useStagedInputs = coreFiles.size > MAX_INLINE_BINDER_FDS
            if (useStagedInputs) {
                for ((sha, file) in coreFiles) {
                    ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                        proxy.stageInputArtifact(execId, sha, pfd)
                    }
                }
            } else {
                for ((sha, file) in coreFiles) {
                    fds += ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                    shas += sha
                }
            }
            val events = java.util.Collections.synchronizedList(mutableListOf<JSONObject>())
            val artifactError = AtomicReference<Throwable?>(null)
            val doneLatch = CountDownLatch(1)
            val callback =
                object : IProcessorCallback.Stub() {
                    override fun onOutputArtifact(artifactRefJson: String?, fd: ParcelFileDescriptor?) {
                        if (fd == null || artifactRefJson.isNullOrBlank()) return
                        try {
                            fd.use { pfd ->
                                val ref = JSONObject(artifactRefJson)
                                val expectedSha = ref.getString("sha256")
                                val expectedLen = ref.getLong("byte_length")
                                require(expectedSha.matches(Regex("[a-f0-9]{64}"))) {
                                    "Plugin returned invalid artifact digest."
                                }
                                val objectsDir = File(store, "objects").apply { mkdirs() }
                                val dest = File(objectsDir, expectedSha)
                                if (dest.isFile && dest.length() == expectedLen) return
                                val tmp = File(objectsDir, ".plugin-${UUID.randomUUID()}.tmp")
                                val md = MessageDigest.getInstance("SHA-256")
                                var copied = 0L
                                ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
                                    FileOutputStream(tmp).use { output ->
                                        val buf = ByteArray(16 * 1024)
                                        while (true) {
                                            val n = input.read(buf)
                                            if (n < 0) break
                                            md.update(buf, 0, n)
                                            output.write(buf, 0, n)
                                            copied += n
                                        }
                                    }
                                }
                                val actualSha = md.digest().joinToString("") { "%02x".format(it) }
                                if (copied != expectedLen || actualSha != expectedSha) {
                                    tmp.delete()
                                    error("Plugin output artifact integrity mismatch ($expectedSha).")
                                }
                                if (!tmp.renameTo(dest)) {
                                    tmp.copyTo(dest, overwrite = true)
                                    tmp.delete()
                                }
                            }
                        } catch (t: Throwable) {
                            artifactError.compareAndSet(null, t)
                        }
                    }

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
            while (!doneLatch.await(150, TimeUnit.MILLISECONDS)) {
                if (observer?.isCancelled() == true) {
                    runCatching { proxy.cancel(execId) }
                    break
                }
            }
            artifactError.get()?.let { throw IllegalStateException(it.message, it) }
            return events.toList()
        } finally {
            fds.forEach { runCatching { it.close() } }
            runCatching { context.unbindService(connection) }
        }
    }

    companion object {
        const val ACTION_PROCESSOR_PLUGIN = "com.whisperbook.action.PROCESSOR_PLUGIN"
        const val ACTION_MANAGE_PLUGIN_MODELS = "com.whisperbook.action.MANAGE_PLUGIN_MODELS"
        const val EXPECTED_WIRE_VERSION = "2.1.0"
        private const val MAX_INLINE_BINDER_FDS = 32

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
            val profileEntries = linkedMapOf<String, JSONObject>()
            val licences = mutableListOf<PluginLicence>()
            val seenLicenceIds = mutableSetOf<String>()
            val readyProfiles = mutableListOf<String>()

            capabilities?.optJSONArray("plugin_installed_profiles")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optString(i).takeIf { it.isNotEmpty() }?.let { readyProfiles += it }
                }
            }

            val opsArr = capabilities?.optJSONArray("operations") ?: JSONArray()
            for (i in 0 until opsArr.length()) {
                val op = opsArr.optJSONObject(i) ?: continue
                val opId = op.optString("operation_id")
                if (opId.isNotEmpty()) ops += opId
                val profArr = op.optJSONArray("profiles") ?: JSONArray()
                for (j in 0 until profArr.length()) {
                    val prof = profArr.optJSONObject(j) ?: continue
                    val pid = prof.optString("profile_id")
                    if (pid.isNotEmpty()) {
                        profiles += pid
                        profileEntries.putIfAbsent(pid, prof)
                    }
                    val licArr = prof.optJSONArray("licences") ?: JSONArray()
                    for (k in 0 until licArr.length()) {
                        val lic = licArr.optJSONObject(k) ?: continue
                        val name = lic.optString("name")
                        val lid = lic.optString("id").ifEmpty { name }
                        if (lid.isNotEmpty() && seenLicenceIds.add(lid)) {
                            val spdx =
                                if (lic.isNull("spdx")) "Proprietary"
                                else lic.optString("spdx").ifEmpty { "Proprietary" }
                            licences +=
                                PluginLicence(
                                    id = lid,
                                    name = name.ifEmpty { lid },
                                    spdx = spdx,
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
                readyProfileIds = readyProfiles,
                profileEntries = profileEntries,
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
