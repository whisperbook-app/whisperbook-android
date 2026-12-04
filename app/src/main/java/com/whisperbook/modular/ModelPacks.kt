package com.whisperbook.modular

import android.app.*
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.IBinder
import androidx.core.app.NotificationCompat
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipInputStream
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

/**
 * Host-side model pack pinning, installation, uninstall, and status for the pure permissive Core
 * APK (ADR 0024). Inference stays in each native processor or optional external plugin APK.
 */
class ModelPacks(private val context: Context) {
    private val host = NativeComposition(context)
    private val home = File(host.home, "models").apply { mkdirs() }
    val statusFile = File(home, "setup.json")

    fun catalog(module: String): JSONObject {
        require(module in MODULES) { "Unknown core model pack: $module" }
        return JSONObject(
            context.assets.open("models/$module.json").bufferedReader().use { it.readText() }
        )
    }

    fun refs(module: String): List<JSONObject> {
        val files = catalog(module).getJSONArray("files")
        return (0 until files.length()).map { files.getJSONObject(it).getJSONObject("artifact") }
    }

    /** Whether the pair names a model file of any bundled catalog (see `assets/models/`). */
    fun catalogAsset(sha256: String, byteLength: Long): Boolean =
        MODULES.any { module ->
            refs(module).any {
                it.getString("sha256") == sha256 && it.getLong("byte_length") == byteLength
            }
        }

    fun total(module: String) = refs(module).sumOf { it.getLong("byte_length") }

    fun selected(module: String): Boolean {
        if (module !in MODULES) return false
        return runCatching {
                val value = JSONObject(File(home, "selection.json").readText())
                value.optBoolean(module, module == "voice")
            }
            .getOrDefault(module == "voice")
    }

    fun select(module: String, neural: Boolean) {
        if (module !in MODULES) return
        val file = File(home, "selection.json")
        val value = runCatching { JSONObject(file.readText()) }.getOrDefault(JSONObject())
        NativeComposition.atomic(file, value.put(module, neural).toString().toByteArray())
    }

    fun installed(module: String): Boolean {
        if (module !in MODULES) return false
        val pack = catalog(module)
        val marker = File(home, "$module.installed")
        return marker.exists() &&
            marker.readText() ==
                NativeComposition.digest(NativeComposition.canonical(pack).toByteArray()) &&
            refs(module).all {
                File(host.store, "objects/${it.getString("sha256")}").length() ==
                    it.getLong("byte_length")
            }
    }

    /** Uninstalls a downloaded model pack and frees its CAS blobs if no other pack references them. */
    fun uninstall(module: String): Long {
        if (module !in MODULES) return 0L
        File(home, "$module.installed").delete()
        val otherShas =
            MODULES.filter { it != module && installed(it) }
                .flatMap { refs(it) }
                .map { it.getString("sha256") }
                .toSet()
        var freed = 0L
        refs(module).forEach { ref ->
            val sha = ref.getString("sha256")
            File(home, "$sha.part").delete()
            File(home, "$sha.import").delete()
            if (sha !in otherShas) {
                val obj = objectFile(ref)
                if (obj.isFile) {
                    val len = obj.length()
                    if (obj.delete()) freed += len
                }
            }
        }
        report(module, "removed", "Model pack removed", 0L)
        return freed
    }

    fun profile(module: String, settings: JSONObject): JSONObject {
        check(installed(module)) {
            "This story needs ${catalog(module).getString("title")} first. You will find it in Settings, under Offline models."
        }
        if (module == "voice") configureVoiceRuntime()
        return pinnedProfile(module, settings)
    }

    /** Whether any local Cast pack is switched on for new imports. */
    fun localCastSelected() = CastRouting.MODULES.any { selected(it) }

    /** Whether every file of the pack has a download source; until then it is imported. */
    fun downloadable(module: String): Boolean {
        if (module !in MODULES) return false
        val files = catalog(module).getJSONArray("files")
        return (0 until files.length()).all {
            files.getJSONObject(it).optString("url").isNotEmpty()
        }
    }

    /**
     * Builds a Contracts v2.0 `ExecutionProfile` with strict separation between
     * `semantic_settings` (canonical identity) and advisory `runtime_hints` (`num_threads`,
     * `accelerator` governed by [PipelineGovernor]).
     */
    fun pinnedProfile(module: String, settings: JSONObject): JSONObject {
        val pack = catalog(module)
        val merged =
            JSONObject(
                (pack.optJSONObject("semantic_settings") ?: pack.optJSONObject("settings") ?: JSONObject())
                    .toString()
            )
        if (module == "voice") {
            merged.put(
                "text_normalization",
                NativeComposition.voiceTextNormalization(
                    host.store.path,
                    pack.getString("profile_id"),
                    VoiceRouting.defaultAdapterVersion(module),
                ),
            )
        }
        settings.keys().forEach { key ->
            if (key != "num_threads" && key != "accelerator") {
                merged.put(key, settings.get(key))
            }
        }
        val baseHints = pack.optJSONObject("runtime_hints")
        val baseThreads = baseHints?.optInt("num_threads", PipelineGovernor.DEFAULT_COOL_THREADS)
            ?: PipelineGovernor.DEFAULT_COOL_THREADS
        val accelerator = baseHints?.optString("accelerator")?.takeIf { it.isNotEmpty() } ?: "cpu"
        val hints = PipelineGovernor.of(context).runtimeHints(accelerator = accelerator, baseThreads = baseThreads)
        return JSONObject()
            .put("profile_id", pack.getString("profile_id"))
            .put(
                "adapter_id",
                when {
                    module == "voice" -> "whisperbook-voice"
                    module in CastRouting.MODULES -> "whisperbook-cast"
                    else -> "whisperbook-$module"
                },
            )
            .put("adapter_version", VoiceRouting.defaultAdapterVersion(module))
            .put("model_assets", JSONArray(refs(module)))
            .put("semantic_settings", merged)
            .put("runtime_hints", hints)
    }

    private fun configureVoiceRuntime() {
        val library = "libsherpa-onnx-c-api.so"
        val pins =
            mapOf(
                library to "0eadae93c4d595a26584d7eebde7b397b9a36d01eee3ebc7262e0d34df2fce10",
                "libonnxruntime.so" to
                    "33847ad43bffe204699fd4a27f7f3603452a8cdaf2f9a44983a0bc31ffcf2da1",
            )
        writeRuntime(
            catalog("voice").getString("profile_id"),
            "2.0.1",
            library,
            pins,
            "The neural speech runtime is missing or incompatible. Reinstall this app.",
        )
    }

    private fun writeRuntime(
        profileId: String,
        version: String,
        library: String,
        pins: Map<String, String>,
        missing: String,
    ) {
        val directory = File(context.applicationInfo.nativeLibraryDir)
        val files =
            JSONArray(
                pins.map { (name, sha) ->
                    val file = File(directory, name)
                    check(file.isFile && NativeComposition.digest(file) == sha) { missing }
                    JSONObject().put("path", file.absolutePath).put("sha256", sha)
                }
            )
        NativeComposition.atomic(
            File(host.store, "profiles/$profileId.json"),
            JSONObject()
                .put("runtime_version", version)
                .put("library", File(directory, library).absolutePath)
                .put("runtime_files", files)
                .toString()
                .toByteArray(),
        )
    }

    companion object {
        /** Pure MIT/Apache-2.0 Core APK model packs (ADR 0024). */
        val MODULES = listOf("voice") + CastRouting.MODULES
        private const val MAX_IMPORT_ZIP_ENTRIES = 1024
    }

    fun setupRunning(): Boolean =
        context
            .getSystemService(android.app.ActivityManager::class.java)
            .runningAppProcesses
            .orEmpty()
            .any { it.processName == "${context.packageName}:modelsetup" }

    fun status() = runCatching { JSONObject(statusFile.readText()) }.getOrDefault(JSONObject())

    fun report(
        module: String,
        state: String,
        message: String,
        done: Long = 0,
        onStatus: ((JSONObject) -> Unit)? = null,
    ) {
        val payload =
            JSONObject()
                .put("module", module)
                .put("state", state)
                .put("message", message)
                .put("bytes", done)
                .put("total", if (module in MODULES) total(module) else 0L)
                .put("updated_at", System.currentTimeMillis())
        NativeComposition.atomic(statusFile, payload.toString().toByteArray())
        onStatus?.invoke(payload)
    }

    private fun objectFile(ref: JSONObject) = File(host.store, "objects/${ref.getString("sha256")}")

    private fun valid(file: File, ref: JSONObject) =
        file.isFile &&
            file.length() == ref.getLong("byte_length") &&
            NativeComposition.digest(file) == ref.getString("sha256")

    private fun publish(file: File, ref: JSONObject) {
        check(valid(file, ref)) {
            "Model verification failed. The expected SHA-256 did not match; retry this file."
        }
        val destination = objectFile(ref).apply { parentFile?.mkdirs() }
        check(file.renameTo(destination)) { "The verified model could not be installed." }
    }

    fun verifyAndActivate(module: String, onStatus: ((JSONObject) -> Unit)? = null) {
        refs(module).forEach {
            check(valid(objectFile(it), it)) {
                "The model pack is incomplete. Import every file or resume the download."
            }
        }
        if (module == "voice") configureVoiceRuntime()
        NativeComposition.atomic(
            File(home, "$module.installed"),
            NativeComposition.digest(NativeComposition.canonical(catalog(module)).toByteArray())
                .toByteArray(),
        )
        report(module, "ready", "Installed and verified · ready offline", total(module), onStatus)
    }

    private fun copyBounded(
        input: InputStream,
        output: FileOutputStream,
        limit: Long,
        isCancelled: () -> Boolean,
        progress: (Long) -> Unit,
    ) {
        val buffer = ByteArray(256 * 1024)
        var count = 0L
        while (true) {
            if (isCancelled()) throw CancellationException("Model download cancelled.")
            val n = input.read(buffer)
            if (n < 0) break
            check(count + n <= limit) { "The model source returned more bytes than expected." }
            output.write(buffer, 0, n)
            count += n
            progress(count)
        }
        output.flush()
        output.fd.sync()
    }

    /**
     * Exact hashes pin bytes, HTTPS pins transport; partial files are retained for explicit resume.
     */
    fun download(
        module: String,
        isCancelled: () -> Boolean = { false },
        onStatus: ((JSONObject) -> Unit)? = null,
    ) {
        val files = catalog(module).getJSONArray("files")
        var completed = 0L
        var lastUpdate = 0L
        for (i in 0 until files.length()) {
            if (isCancelled()) throw CancellationException("Model download cancelled.")
            val file = files.getJSONObject(i)
            val ref = file.getJSONObject("artifact")
            val size = ref.getLong("byte_length")
            if (valid(objectFile(ref), ref)) {
                completed += size
                continue
            }
            val part = File(home, "${ref.getString("sha256")}.part")
            if (part.length() > size) part.delete()
            if (part.length() == size) {
                if (valid(part, ref)) {
                    publish(part, ref)
                    completed += size
                    continue
                } else part.delete()
            }
            val start = part.length()
            host.requireStorage(size - start)
            var url =
                URL(
                    file.optString("url").ifEmpty {
                        error("This pack is not published for download yet. Import it instead.")
                    }
                )
            var connection: HttpURLConnection? = null
            try {
                for (redirect in 0..5) {
                    check(url.protocol == "https") { "Only HTTPS model sources are accepted." }
                    connection =
                        (url.openConnection() as HttpURLConnection).apply {
                            instanceFollowRedirects = false
                            connectTimeout = 15000
                            readTimeout = 30000
                            setRequestProperty("Accept-Encoding", "identity")
                            if (start > 0) setRequestProperty("Range", "bytes=$start-")
                        }
                    val response = connection!!.responseCode
                    if (response in listOf(301, 302, 303, 307, 308)) {
                        val location =
                            connection!!.getHeaderField("Location")
                                ?: error("The model source returned an empty redirect.")
                        url = URL(url, location)
                        connection!!.disconnect()
                    } else break
                }
                val c = connection!!
                val resumed = start > 0 && c.responseCode == 206
                check(c.responseCode == 200 || resumed) {
                    "Download unavailable (${c.responseCode}). Retry when connected."
                }
                if (resumed)
                    check(c.getHeaderField("Content-Range")?.startsWith("bytes $start-") == true) {
                        "The model source returned an invalid resume range."
                    }
                val offset = if (resumed) start else 0L
                c.inputStream.use { input ->
                    FileOutputStream(part, resumed).use { output ->
                        copyBounded(input, output, size - offset, isCancelled) { read ->
                            if (System.currentTimeMillis() - lastUpdate > 300) {
                                lastUpdate = System.currentTimeMillis()
                                report(
                                    module,
                                    "downloading",
                                    "Downloading ${file.getString("filename")}",
                                    completed + offset + read,
                                    onStatus,
                                )
                            }
                        }
                    }
                }
                publish(part, ref)
                completed += size
            } finally {
                connection?.disconnect()
            }
        }
        verifyAndActivate(module, onStatus)
    }

    /** Host provisioning for tests: verifies exact catalog files under `model-provision`. */
    fun provision(module: String, directory: File) {
        check(
            directory.canonicalPath.startsWith(
                File(context.filesDir, "model-provision").canonicalPath + "/"
            )
        ) {
            "Only the app's own model-provision folder can be provisioned."
        }
        refs(module).forEach { ref ->
            if (valid(objectFile(ref), ref)) return@forEach
            val name =
                ReaderLibrary.objects(catalog(module).getJSONArray("files"))
                    .first {
                        it.getJSONObject("artifact").getString("sha256") == ref.getString("sha256")
                    }
                    .getString("filename")
            val file = File(directory, name)
            if (file.isFile) publish(file, ref)
        }
        verifyAndActivate(module)
    }

    /** Import exact catalog files, or a ZIP containing them. */
    fun import(
        module: String,
        uri: Uri,
        isCancelled: () -> Boolean = { false },
        onStatus: ((JSONObject) -> Unit)? = null,
    ) {
        var lastProgress = 0L
        fun progress(bytes: Long) {
            if (System.currentTimeMillis() - lastProgress > 300) {
                lastProgress = System.currentTimeMillis()
                report(module, "importing", "Importing and verifying model pack", bytes, onStatus)
            }
        }
        val files = catalog(module).getJSONArray("files")
        val expected =
            (0 until files.length()).associate {
                val f = files.getJSONObject(it)
                f.getString("filename") to f.getJSONObject("artifact")
            }
        val input =
            context.contentResolver.openInputStream(uri)
                ?: error("This model pack could not be opened.")
        if (
            module == "cast" &&
                context.contentResolver.getType(uri) !in
                    listOf("application/zip", "application/x-zip-compressed")
        ) {
            val ref = expected.values.single()
            val privateSource = uri.path?.let { File(it) }
            if (
                uri.scheme == "file" &&
                    privateSource != null &&
                    privateSource.canonicalPath.startsWith(
                        File(context.filesDir, "model-provision").canonicalPath + "/"
                    )
            ) {
                input.close()
                publish(privateSource, ref)
                verifyAndActivate(module, onStatus)
                return
            }
            val part = File(home, "${ref.getString("sha256")}.import")
            host.requireStorage(ref.getLong("byte_length"))
            input.use { source ->
                FileOutputStream(part).use {
                    copyBounded(source, it, ref.getLong("byte_length"), isCancelled) { n -> progress(n) }
                }
            }
            publish(part, ref)
        } else {
            ZipInputStream(input).use { zip ->
                var entries = 0
                while (true) {
                    val entry = zip.nextEntry ?: break
                    check(++entries <= MAX_IMPORT_ZIP_ENTRIES) {
                        "This model pack archive contains too many entries."
                    }
                    val ref = expected[entry.name.substringAfterLast('/')] ?: continue
                    if (entry.isDirectory) continue
                    if (valid(objectFile(ref), ref)) continue
                    host.requireStorage(ref.getLong("byte_length"))
                    val part = File(home, "${ref.getString("sha256")}.import")
                    FileOutputStream(part).use { output ->
                        copyBounded(zip, output, ref.getLong("byte_length"), isCancelled) { progress(it) }
                    }
                    publish(part, ref)
                }
            }
        }
        verifyAndActivate(module, onStatus)
    }
}

class ModelSetupService : Service() {
    private data class Request(val module: String, val uri: String?)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queue = ConcurrentLinkedQueue<Request>()
    private val running = AtomicBoolean(false)
    private val cancelled = AtomicBoolean(false)
    @Volatile private var activeModule: String? = null
    private val statusChannel by lazy {
        WorkerStatusChannel("modelsetup") { _ ->
            cancelled.set(true)
            queue.clear()
            scope.coroutineContext.cancelChildren()
        }
    }

    override fun onBind(intent: Intent?): IBinder = statusChannel.binder

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15/16 dataSync FGS timeout compliance (ADR 0027): keep partial files for resume.
        cancelled.set(true)
        queue.clear()
        activeModule?.let { mod ->
            runCatching {
                ModelPacks(this).report(
                    mod,
                    "paused",
                    "Download paused due to Android background limit. Tap Resume to continue.",
                    onStatus = statusChannel::publish,
                )
            }
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) {
            cancelled.set(true)
            queue.clear()
            scope.coroutineContext.cancelChildren()
            return START_NOT_STICKY
        }
        val module = intent?.getStringExtra("module") ?: return START_NOT_STICKY
        if (module !in ModelPacks.MODULES) return START_NOT_STICKY
        val uri = intent.getStringExtra("uri")
        if (queue.none { it.module == module } && activeModule != module) {
            queue.add(Request(module, uri))
        }
        if (!running.compareAndSet(false, true)) return START_NOT_STICKY
        cancelled.set(false)
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(
                NotificationChannel(
                    "models",
                    "Offline model setup",
                    NotificationManager.IMPORTANCE_LOW,
                )
            )
        startForeground(
            11,
            NotificationCompat.Builder(this, "models")
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("Setting up offline models")
                .setContentText("Progress is available in Whisperbook Models.")
                .setOngoing(true)
                .build(),
        )
        scope.launch {
            val packs = ModelPacks(this@ModelSetupService)
            try {
                while (true) {
                    val req = queue.poll() ?: break
                    if (cancelled.get()) break
                    activeModule = req.module
                    try {
                        packs.report(
                            req.module,
                            "downloading",
                            "Starting model setup",
                            onStatus = statusChannel::publish,
                        )
                        if (req.uri == null) {
                            packs.download(
                                req.module,
                                isCancelled = { cancelled.get() },
                                onStatus = statusChannel::publish,
                            )
                        } else {
                            packs.import(
                                req.module,
                                Uri.parse(req.uri),
                                isCancelled = { cancelled.get() },
                                onStatus = statusChannel::publish,
                            )
                        }
                    } catch (_: CancellationException) {
                        packs.report(
                            req.module,
                            "paused",
                            "Download paused. Resume to continue from saved bytes.",
                            onStatus = statusChannel::publish,
                        )
                        break
                    } catch (e: Exception) {
                        packs.report(
                            req.module,
                            "error",
                            e.message ?: "Model setup stopped. Resume to keep verified files.",
                            onStatus = statusChannel::publish,
                        )
                    } finally {
                        activeModule = null
                    }
                }
            } finally {
                running.set(false)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        cancelled.set(true)
        scope.cancel()
        statusChannel.kill()
        if (running.get()) {
            val packs = ModelPacks(this)
            val module = activeModule ?: packs.status().optString("module")
            if (module in ModelPacks.MODULES)
                packs.report(
                    module,
                    "error",
                    "Model setup was interrupted. Resume to keep downloaded files.",
                )
        }
        super.onDestroy()
        android.os.Process.killProcess(android.os.Process.myPid())
    }

    companion object {
        const val ACTION_CANCEL = "com.whisperbook.modular.ACTION_CANCEL_MODEL_SETUP"
    }
}
