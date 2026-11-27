package com.whisperbook.modular

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import java.io.File
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

/**
 * The count the reader shows while a book gets ready ("Getting ready · chapter 3 of 8"): the
 * chapter being worked on, from one, among the [total] being prepared, counted like the notices
 * (the chosen chapters of a long book, else the whole book), with the share of it already planned
 * ([within]) when known; and when this count began, with how many chapters were finished then, for
 * the time left.
 */
internal data class PreparationCount(
    val index: Int,
    val total: Int,
    val within: Double?,
    val startedAt: Long,
    val startedDone: Int,
) {
    companion object {
        /**
         * The count after a step that names [place] (and [within]), or none: a step that names no
         * chapter keeps the one [previous] named. A count that goes on, through the same number of
         * chapters, keeps its start; another begins [now].
         */
        fun next(
            previous: PreparationCount?,
            place: Pair<Int, Int>?,
            within: Double?,
            now: Long,
        ): PreparationCount? {
            val (index, total) = place ?: return previous
            if (index < 1 || total < 1) return previous
            return if (previous != null && previous.total == total)
                PreparationCount(index, total, within, previous.startedAt, previous.startedDone)
            else PreparationCount(index, total, within, now, index - 1)
        }

        fun read(status: JSONObject): PreparationCount? {
            val index = status.optInt("count_index")
            val total = status.optInt("count_total")
            if (index < 1 || total < 1 || !status.has("count_started_at")) return null
            return PreparationCount(
                index,
                total,
                status.optDouble("count_within").takeUnless { it.isNaN() },
                status.getLong("count_started_at"),
                status.optInt("count_started_done", index - 1),
            )
        }
    }
}

/** Serial host orchestration only. Each processor still owns its stage through its C ABI. */
internal object ChapterPipeline {
    fun running(context: Context, worker: String): Boolean =
        context
            .getSystemService(android.app.ActivityManager::class.java)
            .runningAppProcesses
            .orEmpty()
            .any { it.processName == "${context.packageName}:$worker" }

    suspend fun awaitExit(context: Context, worker: String, pid: Int? = null, timeoutMs: Long = 15_000) =
        withTimeout(timeoutMs) {
            while (
                context
                    .getSystemService(android.app.ActivityManager::class.java)
                    .runningAppProcesses
                    .orEmpty()
                    .any {
                        it.processName == "${context.packageName}:$worker" &&
                            (pid == null || it.pid == pid)
                    }
            ) delay(25)
        }

    /**
     * Writes the open book's preparation status for a worker. [place] is the chapter being worked
     * on and how many there are, counted as the notices count them, for the reader's count.
     */
    fun report(
        host: NativeComposition,
        bookId: String,
        state: String,
        message: String,
        worker: String,
        place: Pair<Int, Int>? = null,
    ) {
        if (host.currentBookId() != bookId) return
        // A paused story's status is the pause's; a step that is ending says nothing after it.
        if (GenerationPause.paused(host.home, bookId)) return
        val snapshot = host.observeForUi(bookId).getJSONObject("snapshot")
        val ready = ReaderLibrary.playlist(bookId, snapshot).length()
        val file = File(host.home, "preparation.json")
        NativeComposition.atomic(
            file,
            JSONObject()
                .put("state", state)
                .put("message", message)
                .put("book_id", bookId)
                .put("worker", worker)
                .put("phase", if (worker == "import") "cast" else "voice")
                .put("ready", ready)
                .put("total", snapshot.getJSONArray("utterances").length())
                .apply {
                    if (state == "preparing") putCount(this, previousCount(file, bookId), place)
                }
                .put("updated_at", System.currentTimeMillis())
                .toString()
                .toByteArray(),
        )
    }

    /** The count in [bookId]'s last preparation status in [file], while it still gets ready. */
    fun previousCount(file: File, bookId: String?): PreparationCount? =
        runCatching { JSONObject(file.readText()) }
            .getOrNull()
            ?.takeIf { it.optString("state") == "preparing" && it.optString("book_id") == bookId }
            ?.let { PreparationCount.read(it) }

    /** Puts on a preparation [status] the reader's count: see [PreparationCount.next]. */
    fun putCount(
        status: JSONObject,
        previous: PreparationCount?,
        place: Pair<Int, Int>?,
        within: Double? = null,
    ) {
        val count =
            PreparationCount.next(previous, place, within, System.currentTimeMillis()) ?: return
        status
            .put("count_index", count.index)
            .put("count_total", count.total)
            .put("count_within", count.within)
            .put("count_started_at", count.startedAt)
            .put("count_started_done", count.startedDone)
    }

    /**
     * Where [chapterId] stands for the notices: among the chosen chapters of a book with a
     * selection, else in the whole book. One pass over a long book's chapter rows.
     */
    fun place(host: NativeComposition, bookId: String, chapterId: String): Pair<Int, Int>? {
        val book = host.current()?.takeIf { it.optString("id") == bookId } ?: return null
        val selection = SessionPlanner.selection(host, bookId)
        return ListeningSession.place(SessionPlanner.order(book), selection.selected, chapterId)
    }

    fun startNext(host: NativeComposition, bookId: String): Boolean {
        if (GenerationPause.paused(host.home, bookId)) return false
        val book = host.current()?.takeIf { it.optString("id") == bookId } ?: return false
        host.pendingChapter(book, host.observeForUi(bookId).getJSONObject("snapshot")) ?: return false
        if (running(host.context, "import")) return true
        return attemptNext(host, bookId, preparationStays = false) != null
    }

    /**
     * Starts the import worker on the next chosen chapter and returns its attempt, or null when no chapter
     * waits or an import is already running. With [preparationStays] the preparation worker that asks stays
     * alive and waits for the chapter's plan: the import neither waits for it to exit nor starts it again.
     */
    fun attemptNext(host: NativeComposition, bookId: String, preparationStays: Boolean): String? {
        if (GenerationPause.paused(host.home, bookId)) return null
        val book = host.current()?.takeIf { it.optString("id") == bookId } ?: return null
        val chapter =
            host.pendingChapter(book, host.observeForUi(bookId).getJSONObject("snapshot"))
                ?: return null
        if (running(host.context, "import")) return null
        val id = UUID.randomUUID().toString()
        val directory = File(host.home, "imports/$id").apply { mkdirs() }
        NativeComposition.atomic(
            File(directory, "request.json"),
            JSONObject()
                .put("mode", "chapter")
                .put("book_id", bookId)
                .put("chapter_id", chapter)
                .put("name", "Chapter preparation")
                .put("preparation_stays", preparationStays)
                .toString()
                .toByteArray(),
        )
        host.beginImportAttempt(id)
        report(
            host,
            bookId,
            "preparing",
            "Ready audio is saved. Understanding the next selected chapter…",
            "import",
        )
        ContextCompat.startForegroundService(
            host.context,
            Intent(host.context, ImportService::class.java).putExtra("id", id),
        )
        return id
    }

    /** What the chapter step says while it works; also what it returns to when a server answers again. */
    const val UNDERSTANDING = "Understanding the next selected chapter… Ready recordings remain playable."

    /**
     * The wait of a chapter step (Cast for the next selected chapter) on a server that cannot be
     * reached: the status the screens read says "Waiting for SERVER", quietly, and goes back to the
     * step's own message when the stage resumes.
     */
    fun chapterWait(
        host: NativeComposition,
        bookId: String,
        chapterId: String,
        active: () -> Boolean,
        waitingText: (String) -> String,
        sleep: ((Long) -> Unit)? = null,
        onWaiting: (String) -> Unit = {},
        onResumed: () -> Unit = {},
    ): ServerWait {
        val waiting: (String) -> Unit = { server ->
            runCatching { report(host, bookId, "waiting", waitingText(server), "import") }
            onWaiting(server)
        }
        val refresh: () -> Unit = { host.refreshServerCapabilities() }
        val resumed: () -> Unit = {
            runCatching {
                report(host, bookId, "preparing", UNDERSTANDING, "import", runCatching { place(host, bookId, chapterId) }.getOrNull())
            }
            onResumed()
        }
        return if (sleep == null) ServerWait(active, waiting, refresh, resumed)
        else ServerWait(active, waiting, refresh, resumed, sleep)
    }

    fun startVoiceAfterImport(host: NativeComposition, bookId: String, attemptId: String) {
        if (host.currentBookId() != bookId || !host.importAttemptActive(attemptId))
            return
        if (GenerationPause.paused(host.home, bookId)) return
        ContextCompat.startForegroundService(
            host.context,
            Intent(host.context, PreparationService::class.java)
                .putExtra("book_id", bookId)
                .putExtra("chapter_attempt", attemptId)
                .putExtra("wait_for_import_pid", android.os.Process.myPid()),
        )
    }

    /**
     * Stops the import worker when what it runs is a chapter step of [bookId], and only then: a
     * document import is a new book arriving, which a story's pause does not stop.
     */
    fun cancelChapterImport(host: NativeComposition, bookId: String) {
        val id =
            runCatching {
                    JSONObject(File(host.home, "requested-import.json").readText()).getString("id")
                }
                .getOrNull() ?: return
        val request =
            runCatching { JSONObject(File(host.home, "imports/$id/request.json").readText()) }
                .getOrNull() ?: return
        if (request.optString("mode") != "chapter" || request.optString("book_id") != bookId) return
        if (host.importAttemptActive(id)) host.terminateImportAttempt(id)
        host.context.stopService(Intent(host.context, ImportService::class.java))
    }

    fun cancelImport(host: NativeComposition) {
        val id =
            runCatching {
                    JSONObject(File(host.home, "requested-import.json").readText()).getString("id")
                }
                .getOrNull()
        val state =
            id?.let {
                runCatching {
                        JSONObject(File(host.home, "imports/$it/status.json").readText())
                            .optString("state")
                    }
                    .getOrNull()
            }
        if (
            id != null &&
                host.importAttemptActive(id) &&
                (running(host.context, "import") || state != "ready")
        )
            host.terminateImportAttempt(id)
        host.context.stopService(Intent(host.context, ImportService::class.java))
    }
}
