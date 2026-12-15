package com.whisperbook.modular

import android.app.*
import android.content.Intent
import android.net.Uri
import android.os.IBinder
import android.os.Process
import androidx.core.content.ContextCompat
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

private val importRequests = Mutex()

/** A blocked native graph can be terminated without stopping the reader or playback. */
object NativeDeadline {
    private val clock =
        Executors.newSingleThreadScheduledExecutor { task ->
            Thread(task, "native-deadline").apply { isDaemon = true }
        }

    fun <T> run(host: NativeComposition, module: String, block: () -> T): T {
        val worker =
            when (host.context) {
                is ImportService -> "import"
                is PreparationService -> "preparation"
                else -> null
            }
        if (worker == null) return block()
        val seconds = if (module == "cast") 660L else 120L
        val deadline =
            clock.schedule(
                {
                    val message =
                        "$module preparation exceeded $seconds seconds. The isolated worker stopped; accepted passages are saved. Try a shorter passage."
                    if (worker == "preparation")
                        NativeComposition.atomic(
                            File(host.home, "preparation.json"),
                            JSONObject()
                                .put("state", "error")
                                .put("message", message)
                                .put("updated_at", System.currentTimeMillis())
                                .toString()
                                .toByteArray(),
                        )
                    else {
                        val active = File(host.home, "active-import.json")
                        runCatching {
                            val state = JSONObject(active.readText())
                            NativeComposition.atomic(
                                File(host.home, "imports/${state.getString("id")}/status.json"),
                                JSONObject()
                                    .put("state", "error")
                                    .put("message", message)
                                    .toString()
                                    .toByteArray(),
                            )
                        }
                    }
                    (host.context as Service).stopSelf()
                    Process.killProcess(Process.myPid())
                },
                seconds,
                TimeUnit.SECONDS,
            )
        try {
            return block()
        } finally {
            deadline.cancel(false)
        }
    }
}

suspend fun NativeComposition.importOnWorker(
    name: String,
    bytes: ByteArray,
    mediaType: String,
    language: String,
    route: StageRoute? = null,
    restartOf: String? = null,
): JSONObject =
    importRequests.withLock {
        importStreamOnWorkerLocked(
            name = name,
            expectedBytes = bytes.size.toLong(),
            writeSource = { dest -> NativeComposition.atomic(dest, bytes) },
            mediaType = mediaType,
            language = language,
            route = route,
            restartOf = restartOf,
        )
    }

/**
 * Streams a book directly from a SAF/share [Uri] into the staged import file without holding the
 * entire EPUB/PDF in heap memory (eliminates the v1 20 MB heap cap).
 */
suspend fun NativeComposition.importUriOnWorker(
    name: String,
    uri: Uri,
    expectedBytes: Long,
    mediaType: String,
    language: String,
    route: StageRoute? = null,
    restartOf: String? = null,
): JSONObject =
    importRequests.withLock {
        importStreamOnWorkerLocked(
            name = name,
            expectedBytes = expectedBytes.coerceAtLeast(1L),
            writeSource = { dest ->
                val input: InputStream =
                    context.contentResolver.openInputStream(uri)
                        ?: error("Could not read the selected file.")
                dest.parentFile?.mkdirs()
                val tmp = File(dest.parentFile, ".source.${UUID.randomUUID()}.tmp")
                try {
                    input.use { src ->
                        FileOutputStream(tmp).use { out ->
                            val buf = ByteArray(256 * 1024)
                            var total = 0L
                            while (true) {
                                val n = src.read(buf)
                                if (n < 0) break
                                total += n
                                check(total <= MAX_STREAMED_BOOK_BYTES) {
                                    "Books larger than 250 MB are not supported."
                                }
                                out.write(buf, 0, n)
                            }
                            out.flush()
                            out.fd.sync()
                        }
                    }
                    check(tmp.renameTo(dest)) { "Could not stage book source file." }
                } finally {
                    tmp.delete()
                }
            },
            mediaType = mediaType,
            language = language,
            route = route,
            restartOf = restartOf,
        )
    }

private const val MAX_STREAMED_BOOK_BYTES = 250L * 1024 * 1024

internal suspend fun NativeComposition.probeOnWorker(
    requests: List<JSONObject>,
    timeoutMs: Long = 120_000,
): List<JSONObject> = importRequests.withLock {
    fun alive() =
        context
            .getSystemService(android.app.ActivityManager::class.java)
            .runningAppProcesses
            .orEmpty()
            .any { it.processName == "${context.packageName}:import" }
    check(!alive()) { "The import worker is busy." }
    val id = UUID.randomUUID().toString()
    val dir = File(context.filesDir, "${ProbeFiles.RUNS}/$id")
    val marker = File(context.filesDir, ProbeFiles.MARKER)
    val answers = File(dir, "answers.json")
    NativeComposition.atomic(File(dir, "request.json"), org.json.JSONArray(requests).toString().toByteArray())
    NativeComposition.atomic(
        marker,
        JSONObject().put("id", id).put("started_at", System.currentTimeMillis()).toString().toByteArray(),
    )
    fun read(): JSONObject? = runCatching { JSONObject(answers.readText()) }.getOrNull()
    var ending: String? = null
    try {
        context.startService(Intent(context, ProbeService::class.java).putExtra("id", id))
        val started = System.currentTimeMillis()
        var seen = false
        while (true) {
            if (read()?.optBoolean("done") == true) break
            val up = alive()
            seen = seen || up || answers.exists()
            val elapsed = System.currentTimeMillis() - started
            if (seen && !up) {
                ending = if (read()?.optBoolean("done") == true) null else "crashed"
                break
            }
            if (!seen && elapsed > 10_000) {
                ending = "crashed"
                break
            }
            if (elapsed > timeoutMs) {
                ending = "timeout"
                break
            }
            delay(50)
        }
        val got = read()?.optJSONArray("answers") ?: org.json.JSONArray()
        val message = if (ending == "timeout") "The probe ran too long." else "Stopped unexpectedly"
        requests.indices.map { i ->
            if (i < got.length()) got.getJSONObject(i)
            else
                JSONObject()
                    .put("ok", false)
                    .put("error", JSONObject().put("code", ending ?: "crashed").put("message", message))
        }
    } finally {
        withContext(NonCancellable) {
            context.stopService(Intent(context, ProbeService::class.java))
            withTimeoutOrNull(5000) { while (alive()) delay(25) }
            dir.deleteRecursively()
            marker.delete()
        }
    }
}

/** Explicit retry reuses the staged local source; no picker or model download is required. */
suspend fun NativeComposition.retryDocumentImport(attemptId: String): JSONObject {
    require(attemptId.matches(Regex("[a-f0-9-]{36}")))
    val directory = File(home, "imports/$attemptId")
    val request = JSONObject(File(directory, "request.json").readText())
    require(request.optString("mode") != "chapter")
    val route = request.optJSONObject("route")?.let { StageRoute.parse(it) }
    val sourceFile = File(directory, "source")
    return importRequests.withLock {
        importStreamOnWorkerLocked(
            name = request.getString("name"),
            expectedBytes = sourceFile.length().coerceAtLeast(1L),
            writeSource = { dest -> sourceFile.copyTo(dest, overwrite = true) },
            mediaType = request.getString("media_type"),
            language = request.getString("language"),
            route = route,
            restartOf = request.optString("restart_of").takeIf { it.isNotEmpty() },
        )
    }
}

private suspend fun NativeComposition.importStreamOnWorkerLocked(
    name: String,
    expectedBytes: Long,
    writeSource: (File) -> Unit,
    mediaType: String,
    language: String,
    route: StageRoute?,
    restartOf: String? = null,
): JSONObject {
    requireStorage(expectedBytes * 2)
    ChapterPipeline.cancelImport(this)
    context.stopService(Intent(context, PreparationService::class.java))
    ChapterPipeline.awaitExit(context, "import")
    ChapterPipeline.awaitExit(context, "preparation")
    val id = UUID.randomUUID().toString()
    val directory = File(home, "imports/$id").apply { mkdirs() }
    writeSource(File(directory, "source"))
    NativeComposition.atomic(
        File(directory, "request.json"),
        JSONObject()
            .put("name", name)
            .put("media_type", mediaType)
            .put("language", language)
            .put("route", route?.takeIf { it != StageRoute.LOCAL }?.json() ?: JSONObject.NULL)
            .apply { restartOf?.let { put("restart_of", it) } }
            .toString()
            .toByteArray(),
    )
    beginImportAttempt(id)
    val started = System.currentTimeMillis()
    var succeeded = false
    var workerPid: Int? = null
    try {
        ContextCompat.startForegroundService(
            context,
            Intent(context, ImportService::class.java).putExtra("id", id),
        )
        return withTimeout(30 * 60_000L) {
            while (true) {
                runCatching { JSONObject(File(home, "active-import.json").readText()) }
                    .getOrNull()
                    ?.takeIf { it.optString("id") == id }
                    ?.optInt("pid")
                    ?.takeIf { it > 0 }
                    ?.let { workerPid = it }
                val status =
                    runCatching { JSONObject(File(directory, "status.json").readText()) }
                        .getOrDefault(JSONObject())
                if (status.optString("state") == "error") {
                    if (status.has("error_code"))
                        throw ProcessorFailure(
                            status.getString("failed_module"),
                            status.getString("failed_operation"),
                            status.getString("profile_id"),
                            status.getString("error_code"),
                            status.getString("error_detail"),
                        )
                    error(status.optString("message"))
                }
                if (status.optString("state") == "cancelled") error(status.optString("message"))
                if (status.optString("state") == "ready") {
                    context.stopService(Intent(context, ImportService::class.java))
                    withTimeout(5000) {
                        while (
                            context
                                .getSystemService(android.app.ActivityManager::class.java)
                                .runningAppProcesses
                                .orEmpty()
                                .any { it.processName == "${context.packageName}:import" }
                        ) delay(25)
                    }
                    val bookId = status.getString("book_id")
                    val book = savedBook(bookId)
                    check(currentBookId() == bookId) {
                        "A newer import replaced this request."
                    }
                    succeeded = true
                    return@withTimeout book
                }
                if (System.currentTimeMillis() - started > 5000) {
                    val alive =
                        context
                            .getSystemService(android.app.ActivityManager::class.java)
                            .runningAppProcesses
                            .orEmpty()
                            .any { it.processName == "${context.packageName}:import" }
                    check(alive) {
                        "Book preparation was interrupted. Import again to resume from verified local artifacts."
                    }
                }
                delay(200)
            }
            @Suppress("UNREACHABLE_CODE") error("Import stopped")
        }
    } finally {
        withContext(NonCancellable) {
            val stopOwnWorker =
                if (!succeeded) terminateImportAttempt(id) else importAttemptActive(id)
            if (stopOwnWorker) context.stopService(Intent(context, ImportService::class.java))
            withTimeoutOrNull(5000) {
                while (
                    context
                        .getSystemService(android.app.ActivityManager::class.java)
                        .runningAppProcesses
                        .orEmpty()
                        .any {
                            it.processName == "${context.packageName}:import" &&
                                (workerPid == null || it.pid == workerPid)
                        }
                ) delay(25)
            }
            if (!succeeded && RemoteImport.owesServer(route)) runCatching { deletion.endAttempt(id) }
        }
    }
}

class ImportService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var notice: WorkNotification? = null
    private var directory: File? = null
    private var activeAttemptId: String? = null
    @Volatile private var completed = false
    private val keepAwake by lazy { KeepAwake.of(this, "whisperbook:import") }
    private val statusChannel by lazy {
        WorkerStatusChannel("import") { _ ->
            activeAttemptId?.let { id -> runCatching { NativeComposition(this).terminateImportAttempt(id) } }
            scope.cancel()
            stopSelf()
        }
    }

    override fun onBind(intent: Intent?): IBinder = statusChannel.binder

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15/16 dataSync FGS time limit compliance (ADR 0027): checkpoint and exit cleanly.
        report("error", "Import paused due to Android background limit. Tap Retry to resume from saved artifacts.")
        completed = true
        scope.cancel()
        runCatching { NativeBridge.releaseModels("cast") }
        keepAwake.release()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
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
            runCatching { NativeBridge.releaseModels("cast") }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (directory != null) return START_NOT_STICKY
        val id = intent?.getStringExtra("id") ?: return START_NOT_STICKY
        if (!id.matches(Regex("[a-f0-9-]{36}"))) return START_NOT_STICKY
        val host = NativeComposition(this)
        if (!host.importAttemptActive(id)) {
            completed = true
            stopSelf(startId)
            return START_NOT_STICKY
        }
        activeAttemptId = id
        directory = File(host.home, "imports/$id")
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(
                NotificationChannel("import", "Book import", NotificationManager.IMPORTANCE_LOW)
            )
        val notice = WorkNotification(this, 12, "import", android.R.drawable.stat_notify_sync, "Understanding your book")
        runCatching { JSONObject(File(directory, "request.json").readText()) }
            .getOrNull()
            ?.takeIf { it.optString("mode") == "chapter" }
            ?.optString("book_id")
            ?.takeIf { it.isNotEmpty() }
            ?.let { notice.action = GenerationPause.noticeAction(this, 12, it) }
        val first = WorkProgress.step("Text and character preparation runs in its own worker.")
        startForeground(12, notice.build(first))
        notice.started(first)
        this.notice = notice
        keepAwake.hold()
        host.onImportStatus = { status ->
            keepAwake.renew()
            statusChannel.publish(status)
            val message = status.optString("message")
            val done = status.optLong("count_done")
            val total = status.optLong("count_total")
            notice.update(
                when (status.optString("count_unit")) {
                    "page" -> WorkProgress.pages(done, total, message)
                    "chapter" -> WorkProgress.chapter(done.toInt(), total.toInt(), message)
                    else -> WorkProgress.step(message)
                }
            )
        }
        val chapterRequest =
            runCatching { JSONObject(File(directory, "request.json").readText()) }
                .getOrNull()
                ?.takeIf { it.optString("mode") == "chapter" }
        val active = { scope.isActive && !completed }
        host.serverWait =
            if (chapterRequest != null)
                ChapterPipeline.chapterWait(
                    host,
                    chapterRequest.getString("book_id"),
                    chapterRequest.getString("chapter_id"),
                    active,
                    { server -> getString(R.string.waiting_for_server, server) },
                    onWaiting = { server ->
                        report("waiting", getString(R.string.waiting_for_server, server), server = server)
                        notice.update(WorkProgress.step(getString(R.string.waiting_for_server, server)))
                    },
                    onResumed = { report("preparing", "Preparing source text and character proposals") },
                )
            else
                ServerWait(
                    active = active,
                    waiting = { server ->
                        report("waiting", getString(R.string.waiting_for_server, server), server = server)
                        notice.update(WorkProgress.step(getString(R.string.waiting_for_server, server)))
                    },
                    refresh = { host.refreshServerCapabilities() },
                    resumed = { report("preparing", "Preparing source text and character proposals") },
                )
        scope.launch {
            try {
                check(host.importAttemptActive(id)) { "This import request has ended." }
                host.markImportStarted(id)
                report("preparing", "Preparing source text and character proposals")
                val request = JSONObject(File(directory, "request.json").readText())
                val governor = PipelineGovernor.of(this@ImportService)
                val preparationStays = request.optBoolean("preparation_stays") && governor.allowParallelLocal()
                if (!preparationStays) ChapterPipeline.awaitExit(this@ImportService, "preparation")
                if (request.optString("mode") == "chapter") {
                    val bookId = request.getString("book_id")
                    notice.bookId = bookId
                    val understanding = "Understanding who speaks in the next chosen chapter"
                    val place =
                        runCatching {
                                ChapterPipeline.place(host, bookId, request.getString("chapter_id"))
                            }
                            .getOrNull()
                    notice.update(
                        place?.let { WorkProgress.chapter(it.first, it.second, understanding) }
                            ?: WorkProgress.step(understanding)
                    )
                    ChapterPipeline.report(
                        host,
                        bookId,
                        "preparing",
                        ChapterPipeline.UNDERSTANDING,
                        "import",
                        place,
                    )
                    host.preparePendingChapter(bookId, id)
                    if (!preparationStays) ChapterPipeline.startVoiceAfterImport(host, bookId, id)
                    return@launch
                }
                val restartOf = request.optString("restart_of").takeIf { it.isNotEmpty() }
                if (restartOf != null)
                    StoryRestart(host)
                        .restart(restartOf, StageRoute.parse(request.optJSONObject("route")), id)
                else
                    host.importDocumentFile(
                        request.getString("name"),
                        File(directory, "source"),
                        request.getString("media_type"),
                        request.getString("language"),
                        importAttempt = id,
                        chosenRoute = StageRoute.parse(request.optJSONObject("route")),
                    )
            } catch (e: Exception) {
                val request =
                    runCatching { JSONObject(File(directory, "request.json").readText()) }
                        .getOrNull()
                val message =
                    if (e is ProcessorFailure) e.userMessage(request?.optString("mode") == "chapter")
                    else e.message ?: "Book preparation stopped."
                request
                    ?.optString("book_id")
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { bookId ->
                        ChapterPipeline.report(
                            host,
                            bookId,
                            "error",
                            message,
                            "import",
                        )
                    }
                report("error", message, e as? ProcessorFailure)
            } finally {
                completed = true
                runCatching { NativeBridge.releaseModels("cast") }
                val ready =
                    runCatching {
                            JSONObject(File(directory, "status.json").readText()).optString("state") ==
                                "ready"
                        }
                        .getOrDefault(false)
                if (ready) File(directory, "source").delete()
                this@ImportService.notice?.stop()
                keepAwake.release()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    private fun report(state: String, message: String, failure: ProcessorFailure? = null, server: String? = null) {
        directory?.let {
            if (!NativeComposition(this).importAttemptActive(it.name)) return
            val payload =
                JSONObject().put("state", state).put("message", message).put("server", server).apply {
                    failure?.let {
                        put("error_code", it.code).put("error_detail", it.detail)
                            .put("failed_module", it.module).put("failed_operation", it.operation)
                            .put("profile_id", it.profileId)
                    }
                }
            NativeComposition.atomic(File(it, "status.json"), payload.toString().toByteArray())
            statusChannel.publish(payload)
        }
    }

    override fun onDestroy() {
        scope.cancel()
        keepAwake.release()
        statusChannel.kill()
        if (!completed)
            report(
                "error",
                "Book preparation was interrupted. Import again to resume from verified local artifacts.",
            )
        super.onDestroy()
        Process.killProcess(Process.myPid())
    }
}
