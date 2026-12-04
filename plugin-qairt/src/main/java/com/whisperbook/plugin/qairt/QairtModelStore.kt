package com.whisperbook.plugin.qairt

import android.content.Context
import android.net.Uri
import android.os.Build
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.zip.ZipInputStream
import org.json.JSONArray
import org.json.JSONObject

/**
 * Manages the plugin's private CAS (`files/store`), pinned QAIRT 2.44/2.52 runtime descriptors,
 * resumable HTTPS downloads (Adreno GPU + open NPU assets), and SAF zip/file imports (Hexagon v73
 * context binaries).
 */
internal class QairtModelStore(private val context: Context) {
    data class AssetEntry(
        val filename: String,
        val url: String?,
        val sha256: String,
        val byteLength: Long,
        val mediaType: String,
    )

    data class PackStatus(
        val profileId: String,
        val title: String,
        val description: String,
        val hardwareSupported: Boolean,
        val runtimeVerified: Boolean,
        val assets: List<AssetEntry>,
        val installedShas: Set<String>,
    ) {
        val totalBytes: Long = assets.sumOf { it.byteLength }
        val installedBytes: Long = assets.filter { it.sha256 in installedShas }.sumOf { it.byteLength }
        val missingCount: Int = assets.count { it.sha256 !in installedShas }
        val downloadableMissingCount: Int = assets.count { it.sha256 !in installedShas && it.url != null }
        val importOnlyMissingCount: Int = assets.count { it.sha256 !in installedShas && it.url == null }
        val ready: Boolean = hardwareSupported && runtimeVerified && missingCount == 0
    }

    val storeDir: File = File(context.filesDir, "store").apply { mkdirs() }
    val objectsDir: File = File(storeDir, "objects").apply { mkdirs() }
    val profilesDir: File = File(storeDir, "profiles").apply { mkdirs() }
    private val partsDir: File = File(context.filesDir, "parts").apply { mkdirs() }

    fun objectFile(sha256: String): File = File(objectsDir, sha256)

    fun catalog(profileId: String): JSONObject {
        val assetPath =
            when (profileId) {
                NPU_PROFILE -> "models/cast-ranker-npu.json"
                GPU_PROFILE -> "models/cast-ranker-gpu.json"
                else -> error("Unknown QAIRT profile: $profileId")
            }
        return JSONObject(context.assets.open(assetPath).bufferedReader().use { it.readText() })
    }

    fun assetsFor(profileId: String): List<AssetEntry> {
        val files = catalog(profileId).getJSONArray("files")
        return (0 until files.length()).map { i ->
            val f = files.getJSONObject(i)
            val art = f.getJSONObject("artifact")
            AssetEntry(
                filename = f.getString("filename"),
                url = f.optString("url").takeIf { it.isNotBlank() },
                sha256 = art.getString("sha256"),
                byteLength = art.getLong("byte_length"),
                mediaType = art.getString("media_type"),
            )
        }
    }

    fun isAssetValid(entry: AssetEntry): Boolean {
        val f = objectFile(entry.sha256)
        return f.isFile && f.length() == entry.byteLength && sha256(f) == entry.sha256
    }

    /** Verifies pinned QAIRT libraries inside `nativeLibraryDir` and writes `<store>/profiles/<id>.json`. */
    fun configureRuntimes(): Pair<Boolean, Boolean> {
        val npuOk =
            runCatching {
                    writeRuntime(NPU_PROFILE, QAIRT_NPU_VERSION, "libQnnHtp.so", QAIRT_NPU_PINS)
                    true
                }
                .getOrDefault(false)
        val gpuOk =
            runCatching {
                    writeRuntime(GPU_PROFILE, QAIRT_GPU_VERSION, "libQnnGpu.so", QAIRT_GPU_PINS)
                    true
                }
                .getOrDefault(false)
        return npuOk to gpuOk
    }

    private fun writeRuntime(
        profileId: String,
        version: String,
        library: String,
        pins: Map<String, String>,
    ) {
        val libDir = File(context.applicationInfo.nativeLibraryDir)
        val runtimeFiles = JSONArray()
        for ((name, expectedSha) in pins) {
            val file = File(libDir, name)
            check(file.isFile && sha256(file) == expectedSha) { "Pinned QAIRT library missing or invalid: $name" }
            runtimeFiles.put(JSONObject().put("path", file.absolutePath).put("sha256", expectedSha))
        }
        val payload =
            JSONObject()
                .put("runtime_version", version)
                .put("library", File(libDir, library).absolutePath)
                .put("runtime_files", runtimeFiles)
        val target = File(profilesDir, "$profileId.json")
        val tmp = File(profilesDir, ".$profileId.tmp")
        tmp.writeText(payload.toString())
        if (!tmp.renameTo(target)) {
            tmp.copyTo(target, overwrite = true)
            tmp.delete()
        }
    }

    fun status(profileId: String): PackStatus {
        val (npuRuntimeOk, gpuRuntimeOk) = configureRuntimes()
        val cat = catalog(profileId)
        val assets = assetsFor(profileId)
        val installed = assets.filter { isAssetValid(it) }.map { it.sha256 }.toSet()
        return PackStatus(
            profileId = profileId,
            title = cat.getString("title"),
            description = cat.getString("description"),
            hardwareSupported =
                if (profileId == NPU_PROFILE) isNpuDevice() else isQualcommGpuDevice(),
            runtimeVerified = if (profileId == NPU_PROFILE) npuRuntimeOk else gpuRuntimeOk,
            assets = assets,
            installedShas = installed,
        )
    }

    fun readyProfileIds(): List<String> =
        listOf(NPU_PROFILE, GPU_PROFILE).filter { status(it).ready }

    fun allResidentModelShas(): Set<String> =
        (assetsFor(NPU_PROFILE) + assetsFor(GPU_PROFILE)).map { it.sha256 }.toSet()

    /** Resumable HTTPS download of every downloadable asset for [profileId]. */
    fun download(
        profileId: String,
        isCancelled: () -> Boolean,
        onProgress: (message: String, doneBytes: Long, totalBytes: Long) -> Unit,
    ) {
        val assets = assetsFor(profileId).filter { it.url != null }
        val total = assets.sumOf { it.byteLength }
        var completed = 0L
        for (asset in assets) {
            if (isCancelled()) error("Download cancelled.")
            if (isAssetValid(asset)) {
                completed += asset.byteLength
                onProgress("Verified ${asset.filename}", completed, total)
                continue
            }
            val part = File(partsDir, "${asset.sha256}.part")
            if (part.length() > asset.byteLength) part.delete()
            if (part.length() == asset.byteLength && sha256(part) == asset.sha256) {
                publishPart(part, asset)
                completed += asset.byteLength
                continue
            }
            val start = part.length()
            var url = URL(asset.url!!)
            var conn: HttpURLConnection? = null
            try {
                for (i in 0..5) {
                    check(url.protocol == "https") { "Only HTTPS URLs are accepted." }
                    conn =
                        (url.openConnection() as HttpURLConnection).apply {
                            instanceFollowRedirects = false
                            connectTimeout = 15_000
                            readTimeout = 30_000
                            setRequestProperty("Accept-Encoding", "identity")
                            if (start > 0) setRequestProperty("Range", "bytes=$start-")
                        }
                    val code = conn!!.responseCode
                    if (code in setOf(301, 302, 303, 307, 308)) {
                        val loc = conn!!.getHeaderField("Location") ?: error("Empty redirect.")
                        url = URL(url, loc)
                        conn!!.disconnect()
                    } else break
                }
                val c = conn!!
                val resumed = start > 0 && c.responseCode == 206
                check(c.responseCode == 200 || resumed) { "HTTP ${c.responseCode} fetching ${asset.filename}" }
                val offset = if (resumed) start else 0L
                var lastReport = 0L
                var written = 0L
                c.inputStream.use { inp ->
                    FileOutputStream(part, resumed).use { out ->
                        val buf = ByteArray(32 * 1024)
                        while (true) {
                            if (isCancelled()) error("Download paused (partial bytes saved for resume).")
                            val n = inp.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            written += n
                            val now = System.currentTimeMillis()
                            if (now - lastReport > 250) {
                                lastReport = now
                                onProgress("Downloading ${asset.filename}…", completed + offset + written, total)
                            }
                        }
                    }
                }
                check(part.length() == asset.byteLength && sha256(part) == asset.sha256) {
                    "SHA-256 verification failed for ${asset.filename}."
                }
                publishPart(part, asset)
                completed += asset.byteLength
                onProgress("Verified ${asset.filename}", completed, total)
            } finally {
                conn?.disconnect()
            }
        }
        configureRuntimes()
    }

    /** Imports a zip archive or individual pinned model file(s) from SAF URIs by exact SHA-256 match. */
    fun importUris(uris: List<Uri>, onProgress: (String) -> Unit): Int {
        val known = (assetsFor(NPU_PROFILE) + assetsFor(GPU_PROFILE)).associateBy { it.sha256 }
        var matched = 0
        for (uri in uris) {
            val mime = context.contentResolver.getType(uri).orEmpty()
            val pathStr = uri.toString().lowercase()
            if (mime == "application/zip" || pathStr.endsWith(".zip")) {
                context.contentResolver.openInputStream(uri)?.use { raw ->
                    ZipInputStream(raw).use { zip ->
                        var entry = zip.nextEntry
                        while (entry != null) {
                            if (!entry.isDirectory) {
                                onProgress("Scanning ${entry.name}…")
                                if (ingestStreamIfPinned(zip, known)) matched++
                            }
                            zip.closeEntry()
                            entry = zip.nextEntry
                        }
                    }
                }
            } else {
                onProgress("Verifying selected file…")
                context.contentResolver.openInputStream(uri)?.use { inp ->
                    if (ingestStreamIfPinned(inp, known)) matched++
                }
            }
        }
        configureRuntimes()
        return matched
    }

    private fun ingestStreamIfPinned(input: InputStream, known: Map<String, AssetEntry>): Boolean {
        val tmp = File(partsDir, "import-${System.nanoTime()}.tmp")
        try {
            val md = MessageDigest.getInstance("SHA-256")
            var len = 0L
            FileOutputStream(tmp).use { out ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                    out.write(buf, 0, n)
                    len += n
                }
            }
            val digest = md.digest().joinToString("") { "%02x".format(it) }
            val expected = known[digest]
            if (expected != null && expected.byteLength == len) {
                publishPart(tmp, expected)
                return true
            }
            tmp.delete()
            return false
        } catch (t: Throwable) {
            tmp.delete()
            throw t
        }
    }

    fun uninstall(profileId: String) {
        val other = if (profileId == NPU_PROFILE) GPU_PROFILE else NPU_PROFILE
        val keep = assetsFor(other).map { it.sha256 }.toSet()
        for (asset in assetsFor(profileId)) {
            if (asset.sha256 !in keep) objectFile(asset.sha256).delete()
            File(partsDir, "${asset.sha256}.part").delete()
        }
        File(storeDir, "cache/$profileId").deleteRecursively()
        runCatching { QairtNativeBridge.unloadModel() }
    }

    private fun publishPart(part: File, asset: AssetEntry) {
        val dest = objectFile(asset.sha256)
        if (!part.renameTo(dest)) {
            part.copyTo(dest, overwrite = true)
            part.delete()
        }
    }

    fun readNotice(filename: String): String =
        runCatching { context.assets.open("licences/$filename").bufferedReader().use { it.readText() } }
            .getOrElse { "Qualcomm QAIRT notice ($filename) not staged." }

    companion object {
        const val NPU_PROFILE = "en-speaker-ranker-v2-htp"
        const val GPU_PROFILE = "en-speaker-ranker-v2-gpu"
        const val QAIRT_NPU_VERSION = "2.44.0.260225"
        const val QAIRT_GPU_VERSION = "2.52.0.261104"

        val QAIRT_NPU_PINS =
            mapOf(
                "libQnnHtp.so" to "090e993822564851eab1405aff171643b21e644e3f696c95c96f2732aaed813a",
                "libQnnSystem.so" to "a727710c45e3c8d92e555475c2476a7d68c5470a06103a2a32971632c2b88dff",
                "libQnnHtpV73Stub.so" to "ef0d0cbbdd423a81c19fb0f60d1451b602bcd60c08b3564f1c82e632fb59f157",
                "libQnnHtpV73Skel.so" to "11c76e1d9bcc8a3168e47f73e48baba0da8e1ca03b7c429e4a5777eab5d20c5a",
            )

        val QAIRT_GPU_PINS =
            mapOf(
                "libQnnGpu.so" to "9fa4e72580d73f5c4a46d8f021f68b752d784524c335832edcece6439e22903c",
                "libQnnSystem.so" to "a727710c45e3c8d92e555475c2476a7d68c5470a06103a2a32971632c2b88dff",
            )

        val NPU_SOCS = setOf("SM8735")

        fun deviceSoc(): String? =
            if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL.takeIf { it.isNotBlank() }
            else Build.BOARD.takeIf { it.isNotBlank() && it != "unknown" }?.uppercase()

        fun deviceMaker(): String? =
            if (Build.VERSION.SDK_INT >= 31) Build.SOC_MANUFACTURER.takeIf { it.isNotBlank() }
            else if (Build.HARDWARE == "qcom") "QTI" else null

        fun isNpuDevice(): Boolean = deviceSoc() in NPU_SOCS

        fun isQualcommGpuDevice(): Boolean = deviceMaker() == "QTI"

        fun sha256(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { inp ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = inp.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
