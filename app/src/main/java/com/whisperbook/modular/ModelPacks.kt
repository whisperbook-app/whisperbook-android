package com.whisperbook.modular

import android.app.*
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.app.NotificationCompat
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

/** Host-side pinning, installation and status. Inference stays in each native processor. */
class ModelPacks(private val context: Context) {
    private val host = NativeComposition(context)
    private val home = File(host.home, "models").apply { mkdirs() }
    val statusFile = File(home, "setup.json")

    fun catalog(module: String): JSONObject {
        require(module in setOf("voice", "voice-fr", "cast"))
        return JSONObject(
            context.assets.open("models/$module.json").bufferedReader().use { it.readText() }
        )
    }

    fun refs(module: String): List<JSONObject> {
        val files = catalog(module).getJSONArray("files")
        return (0 until files.length()).map { files.getJSONObject(it).getJSONObject("artifact") }
    }

    fun total(module: String) = refs(module).sumOf { it.getLong("byte_length") }

    fun selected(module: String) =
        runCatching {
                val value = JSONObject(File(home, "selection.json").readText())
                value.optBoolean(
                    module,
                    if (module == "voice-fr") value.optBoolean("voice", true) else module == "voice",
                )
            }
            .getOrDefault(module == "voice" || module == "voice-fr")

    fun select(module: String, neural: Boolean) {
        val file = File(home, "selection.json")
        val value = runCatching { JSONObject(file.readText()) }.getOrDefault(JSONObject())
        NativeComposition.atomic(file, value.put(module, neural).toString().toByteArray())
    }

    fun installed(module: String): Boolean {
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

    fun profile(module: String, settings: JSONObject): JSONObject {
        check(installed(module)) {
            "This story needs ${catalog(module).getString("title")} first. You will find it in Settings, under Offline models."
        }
        if (module.startsWith("voice")) configureVoiceRuntime(module)
        return pinnedProfile(module, settings)
    }

    fun pinnedProfile(module: String, settings: JSONObject): JSONObject {
        val pack = catalog(module)
        val merged = JSONObject(pack.getJSONObject("settings").toString())
        // Not taken from the pack file (its digest identifies installs): decided from the loaded
        // voice.
        if (module.startsWith("voice"))
            merged.put(
                "text_normalization",
                NativeComposition.voiceTextNormalization(
                    host.store.path,
                    pack.getString("profile_id"),
                    VoiceRouting.defaultAdapterVersion(module),
                ),
            )
        settings.keys().forEach { merged.put(it, settings.get(it)) }
        return JSONObject()
            .put("profile_id", pack.getString("profile_id"))
            .put(
                "adapter_id",
                if (module.startsWith("voice")) "whisperbook-voice" else "whisperbook-$module",
            )
            .put("adapter_version", VoiceRouting.defaultAdapterVersion(module))
            .put("model_assets", JSONArray(refs(module)))
            .put("settings", merged)
    }

    private fun configureVoiceRuntime(module: String) {
        val piper = module == "voice-fr"
        val library = if (piper) "libsherpa-onnx-piper.so" else "libsherpa-onnx-c-api.so"
        val pins =
            mapOf(
                library to
                    if (piper) "c85e2382e2ca12b0513826be926eaccfea896b4cbf568182e287671ba526f80d"
                    else "0eadae93c4d595a26584d7eebde7b397b9a36d01eee3ebc7262e0d34df2fce10",
                "libonnxruntime.so" to
                    "33847ad43bffe204699fd4a27f7f3603452a8cdaf2f9a44983a0bc31ffcf2da1",
            )
        val directory = File(context.applicationInfo.nativeLibraryDir)
        val files =
            JSONArray(
                pins.map { (name, sha) ->
                    val file = File(directory, name)
                    check(file.isFile && NativeComposition.digest(file) == sha) {
                        "The neural speech runtime is missing or incompatible. Reinstall this app."
                    }
                    JSONObject().put("path", file.absolutePath).put("sha256", sha)
                }
            )
        NativeComposition.atomic(
            File(host.store, "profiles/${catalog(module).getString("profile_id")}.json"),
            JSONObject()
                .put("runtime_version", if (piper) "1.13.8" else "2.0.1")
                .put("library", File(directory, library).absolutePath)
                .put("runtime_files", files)
                .toString()
                .toByteArray(),
        )
    }

    fun setupRunning(): Boolean =
        context
            .getSystemService(android.app.ActivityManager::class.java)
            .runningAppProcesses
            .orEmpty()
            .any { it.processName == "${context.packageName}:modelsetup" }

    fun status() = runCatching { JSONObject(statusFile.readText()) }.getOrDefault(JSONObject())

    fun report(module: String, state: String, message: String, done: Long = 0) {
        NativeComposition.atomic(
            statusFile,
            JSONObject()
                .put("module", module)
                .put("state", state)
                .put("message", message)
                .put("bytes", done)
                .put("total", total(module))
                .put("updated_at", System.currentTimeMillis())
                .toString()
                .toByteArray(),
        )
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

    fun verifyAndActivate(module: String) {
        refs(module).forEach {
            check(valid(objectFile(it), it)) {
                "The model pack is incomplete. Import every file or resume the download."
            }
        }
        if (module.startsWith("voice")) configureVoiceRuntime(module)
        NativeComposition.atomic(
            File(home, "$module.installed"),
            NativeComposition.digest(NativeComposition.canonical(catalog(module)).toByteArray())
                .toByteArray(),
        )
        report(module, "ready", "Installed and verified · ready offline", total(module))
    }

    private fun copyBounded(
        input: InputStream,
        output: FileOutputStream,
        limit: Long,
        progress: (Long) -> Unit,
    ) {
        val buffer = ByteArray(256 * 1024)
        var count = 0L
        while (true) {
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
    fun download(module: String) {
        val files = catalog(module).getJSONArray("files")
        var completed = 0L
        var lastUpdate = 0L
        for (i in 0 until files.length()) {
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
            var url = URL(file.getString("url"))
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
                android.util.Log.i(
                    "ModelPacks",
                    "MODEL_DOWNLOAD module=$module file=${file.getString("filename")} start=$start response=${c.responseCode} resumed=$resumed",
                )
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
                        copyBounded(input, output, size - offset) { read ->
                            if (System.currentTimeMillis() - lastUpdate > 300) {
                                lastUpdate = System.currentTimeMillis()
                                report(
                                    module,
                                    "downloading",
                                    "Downloading ${file.getString("filename")}",
                                    completed + offset + read,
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
        verifyAndActivate(module)
    }

    /** Import exact catalog files, or a ZIP containing them. Voice owns archive extraction. */
    fun import(module: String, uri: Uri) {
        var lastProgress = 0L
        fun progress(bytes: Long) {
            if (System.currentTimeMillis() - lastProgress > 300) {
                lastProgress = System.currentTimeMillis()
                report(module, "importing", "Importing and verifying model pack", bytes)
            }
        }
        val files = catalog(module).getJSONArray("files")
        val expected =
            (0 until files.length()).associate {
                val f = files.getJSONObject(it)
                f.getString("filename") to f.getJSONObject("artifact")
            }
        val displayName =
            runCatching {
                    context.contentResolver
                        .query(
                            uri,
                            arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
                            null,
                            null,
                            null,
                        )
                        ?.use { if (it.moveToFirst()) it.getString(0) else null }
                }
                .getOrNull() ?: uri.lastPathSegment.orEmpty()
        val directFrench = module == "voice-fr" && displayName.endsWith(".tar.bz2", true)
        val frenchRef =
            if (directFrench)
                expected[displayName]
                    ?: error(
                        "Choose one of the exact Siwis or Tom archive filenames listed in Models."
                    )
            else null
        val input =
            context.contentResolver.openInputStream(uri)
                ?: error("This model pack could not be opened.")
        if (
            directFrench ||
                (module == "cast" &&
                    context.contentResolver.getType(uri) !in
                        listOf("application/zip", "application/x-zip-compressed"))
        ) {
            val ref = frenchRef ?: expected.values.single()
            val privateSource = uri.path?.let { File(it) }
            if (
                module == "cast" &&
                    uri.scheme == "file" &&
                    privateSource != null &&
                    privateSource.canonicalPath.startsWith(
                        File(context.filesDir, "model-provision").canonicalPath + "/"
                    )
            ) {
                input.close()
                publish(privateSource, ref)
                verifyAndActivate(module)
                return
            }
            val part = File(home, "${ref.getString("sha256")}.import")
            host.requireStorage(ref.getLong("byte_length"))
            input.use { source ->
                FileOutputStream(part).use {
                    copyBounded(source, it, ref.getLong("byte_length")) { n -> progress(n) }
                }
            }
            publish(part, ref)
        } else
            ZipInputStream(input).use { zip ->
                while (true) {
                    val entry = zip.nextEntry ?: break
                    val ref = expected[entry.name.substringAfterLast('/')] ?: continue
                    if (entry.isDirectory) continue
                    if (valid(objectFile(ref), ref)) continue
                    host.requireStorage(ref.getLong("byte_length"))
                    val part = File(home, "${ref.getString("sha256")}.import")
                    FileOutputStream(part).use { output ->
                        copyBounded(zip, output, ref.getLong("byte_length")) { progress(it) }
                    }
                    publish(part, ref)
                }
            }
        if (module == "voice-fr" && refs(module).any { !valid(objectFile(it), it) }) {
            report(
                module,
                "partial",
                "Archive verified. Import the remaining Siwis or Tom archive, or resume the download.",
                refs(module)
                    .filter { valid(objectFile(it), it) }
                    .sumOf { it.getLong("byte_length") },
            )
            return
        }
        verifyAndActivate(module)
    }
}

class ModelSetupService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var running = false

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (running) return START_NOT_STICKY
        val module = intent?.getStringExtra("module") ?: return START_NOT_STICKY
        if (module !in listOf("voice", "voice-fr", "cast")) return START_NOT_STICKY
        running = true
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
                packs.report(module, "downloading", "Starting model setup")
                val uri = intent.getStringExtra("uri")
                if (uri == null) packs.download(module) else packs.import(module, Uri.parse(uri))
            } catch (e: Exception) {
                packs.report(
                    module,
                    "error",
                    e.message ?: "Model setup stopped. Resume to keep verified files.",
                )
            } finally {
                running = false
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        if (running) {
            val packs = ModelPacks(this)
            val module = packs.status().optString("module")
            if (module in listOf("voice", "cast"))
                packs.report(
                    module,
                    "error",
                    "Model setup was interrupted. Resume to keep downloaded files.",
                )
        }
        super.onDestroy()
        android.os.Process.killProcess(android.os.Process.myPid())
    }
}
