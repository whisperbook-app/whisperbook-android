package com.whisperbook.modular

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import java.io.File
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

/** Serial host orchestration only. Each processor still owns its stage through its C ABI. */
internal object ChapterPipeline {
    fun running(context: Context, worker: String): Boolean =
        context
            .getSystemService(android.app.ActivityManager::class.java)
            .runningAppProcesses
            .orEmpty()
            .any { it.processName == "${context.packageName}:$worker" }

    suspend fun awaitExit(context: Context, worker: String, pid: Int? = null) =
        withTimeout(15_000) {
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

    fun report(
        host: NativeComposition,
        bookId: String,
        state: String,
        message: String,
        worker: String,
    ) {
        if (host.currentBookId() != bookId) return
        val snapshot = host.observeForUi(bookId).getJSONObject("snapshot")
        val ready = ReaderLibrary.playlist(bookId, snapshot).length()
        NativeComposition.atomic(
            File(host.home, "preparation.json"),
            JSONObject()
                .put("state", state)
                .put("message", message)
                .put("book_id", bookId)
                .put("worker", worker)
                .put("phase", if (worker == "import") "cast" else "voice")
                .put("ready", ready)
                .put("total", snapshot.getJSONArray("utterances").length())
                .put("updated_at", System.currentTimeMillis())
                .toString()
                .toByteArray(),
        )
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

    fun startVoiceAfterImport(host: NativeComposition, bookId: String, attemptId: String) {
        if (host.currentBookId() != bookId || !host.importAttemptActive(attemptId))
            return
        ContextCompat.startForegroundService(
            host.context,
            Intent(host.context, PreparationService::class.java)
                .putExtra("book_id", bookId)
                .putExtra("chapter_attempt", attemptId)
                .putExtra("wait_for_import_pid", android.os.Process.myPid()),
        )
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
