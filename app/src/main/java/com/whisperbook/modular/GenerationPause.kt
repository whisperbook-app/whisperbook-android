package com.whisperbook.modular

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

/**
 * The listener's pause of a story's preparation (the owner, 2026-11-27: "an option to pause /
 * interrupt current generation"). Pausing stops the work at once: the chapter step (Cast, in
 * `:import`) and the narration (Voice, in `:preparation`) are both stopped, and each worker's
 * process ends with its service, so the passage being recorded is dropped and recorded again on
 * resume. Accepted recordings stay playable.
 *
 * A pause holds until the listener asks for audio again: Resume, Prepare, a chapter to start
 * from, a correction, or Play with nothing ready. Nothing restarts the work on its own while the
 * story is paused: not the chapter step handing over to the narration, not the narration's own
 * restart for the next chapter, not reopening the story. The pause is kept per story in
 * [FILE], so pausing one story and opening another leaves the first one paused.
 */
internal object GenerationPause {
    const val FILE = "paused-generation.txt"
    const val STATE = "paused"
    const val MESSAGE = "Paused. The passages already recorded stay ready to hear."

    private val ID = Regex("[A-Za-z0-9_-]+")

    /** The paused stories in [text], the marker's content: one story id a line; none when absent. */
    fun books(text: String?): Set<String> =
        text.orEmpty().lineSequence().map { it.trim() }.filter { ID.matches(it) }.toSet()

    fun encode(books: Set<String>): String = books.sorted().joinToString("\n", postfix = "\n")

    private fun file(home: File) = File(home, FILE)

    private fun read(home: File): Set<String> =
        books(runCatching { file(home).readText() }.getOrNull())

    fun paused(home: File, bookId: String?): Boolean = bookId != null && bookId in read(home)

    /** Marks [bookId] as paused. */
    @Synchronized
    fun hold(home: File, bookId: String) {
        require(ID.matches(bookId)) { "Not a book id" }
        val books = read(home)
        if (bookId !in books) NativeComposition.atomic(file(home), encode(books + bookId).toByteArray())
    }

    /** Lifts [bookId]'s pause; true when it was paused. */
    @Synchronized
    fun lift(home: File, bookId: String): Boolean {
        val books = read(home)
        if (bookId !in books) return false
        val left = books - bookId
        if (left.isEmpty()) file(home).delete()
        else NativeComposition.atomic(file(home), encode(left).toByteArray())
        return true
    }

    /**
     * The status the screens read for a paused story: [previous]'s counts of ready passages, when
     * it was this story's, with the pause's own state and words.
     */
    fun status(bookId: String, previous: JSONObject?, now: Long): JSONObject {
        val own = previous?.takeIf { it.optString("book_id", bookId) == bookId }
        return JSONObject()
            .put("state", STATE)
            .put("book_id", bookId)
            .put("worker", "preparation")
            .put("phase", own?.optString("phase")?.ifEmpty { null } ?: "voice")
            .put("message", MESSAGE)
            .put("ready", own?.optInt("ready") ?: 0)
            .put("total", own?.optInt("total") ?: 0)
            .put("updated_at", if (own?.optString("state") == STATE) own.optLong("updated_at", now) else now)
    }

    /**
     * Pauses [bookId]'s preparation: marks it paused first, so that a worker that is ending writes
     * no later status and starts nothing, then stops the chapter step (only a chapter step of this
     * story: a new book's import is not this story's work) and the narration, waits a few seconds
     * for both workers to leave, and writes the paused status. Blocking: call it off the main thread.
     */
    fun pause(host: NativeComposition, bookId: String) {
        hold(host.home, bookId)
        ChapterPipeline.cancelChapterImport(host, bookId)
        host.context.stopService(Intent(host.context, PreparationService::class.java))
        runBlocking {
            for (worker in listOf("import", "preparation"))
                runCatching { ChapterPipeline.awaitExit(host.context, worker, timeoutMs = 5_000) }
        }
        // Lifted meanwhile (the listener resumed at once): the new run writes its own status.
        if (!paused(host.home, bookId) || host.currentBookId() != bookId) return
        val file = File(host.home, "preparation.json")
        val previous = runCatching { JSONObject(file.readText()) }.getOrNull()
        NativeComposition.atomic(file, status(bookId, previous, System.currentTimeMillis()).toString().toByteArray())
    }

    /** The notice's Pause button, for a worker preparing [bookId]. */
    fun noticeAction(context: Context, requestCode: Int, bookId: String): NotificationCompat.Action =
        NotificationCompat.Action.Builder(
                android.R.drawable.ic_media_pause,
                context.getString(R.string.pause_preparation),
                PendingIntent.getBroadcast(
                    context,
                    requestCode,
                    Intent(context, GenerationPauseReceiver::class.java).putExtra("book_id", bookId),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
            .build()
}

/** The notice's Pause button: runs in the app's own process, outside the workers it stops. */
class GenerationPauseReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val bookId = intent.getStringExtra("book_id") ?: return
        if (!bookId.matches(Regex("[A-Za-z0-9_-]+"))) return
        val result = goAsync()
        val app = context.applicationContext
        Thread {
                try {
                    GenerationPause.pause(NativeComposition(app), bookId)
                } finally {
                    result.finish()
                }
            }
            .start()
    }
}
