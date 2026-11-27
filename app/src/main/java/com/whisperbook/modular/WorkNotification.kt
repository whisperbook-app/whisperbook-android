package com.whisperbook.modular

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.core.app.NotificationCompat

/** What a worker's notice says, and how far its bar is filled; no total means no count is known yet. */
internal data class WorkProgress(val text: String, val done: Int = 0, val total: Int = 0) {
    val determinate: Boolean
        get() = total > 0

    companion object {
        fun step(text: String) = WorkProgress(text)

        private val bookChapter = Regex("""\b[Cc]hapter \d+( of \d+)?\b""")

        /**
         * "Chapter 3 of 8 · …": the chapter being worked on, from one; the bar counts the ones
         * before it, plus [within], the share of this chapter already planned, when it is known.
         * A step that names its chapter by its place in the book says "this chapter".
         */
        fun chapter(index: Int, count: Int, text: String, within: Double? = null): WorkProgress {
            if (count <= 0) return step(text)
            val at = index.coerceIn(1, count)
            val line = "Chapter $at of $count · ${text.replace(bookChapter, "this chapter")}"
            return if (within == null) WorkProgress(line, (index - 1).coerceIn(0, count), count)
            else WorkProgress(line, (at - 1) * 100 + (within.coerceIn(0.0, 1.0) * 100).toInt(), count * 100)
        }

        fun passagesReady(count: Int) = if (count == 1) "1 passage ready" else "$count passages ready"

        fun pages(done: Long, total: Long, text: String) =
            if (total <= 0) step(text)
            else {
                val shown = done.coerceIn(0, total)
                WorkProgress("Page $shown of $total · $text", shown.toInt(), total.toInt())
            }
    }
}

/** At most one post per [intervalMs]; the caller posts the latest content once the wait is over. */
internal class NotificationPace(private val intervalMs: Long = 1000) {
    private var lastPostedAt: Long? = null

    fun delayFor(now: Long): Long = lastPostedAt?.let { (it + intervalMs - now).coerceAtLeast(0) } ?: 0

    fun posted(now: Long) {
        lastPostedAt = now
    }
}

/**
 * The ongoing notice of a worker (import or preparation): what it is doing, with a bar that is
 * determinate once the total is known and indeterminate before. Updates are posted only when what
 * they say changes, at most once a second; the latest one is posted when the second is over.
 * Tapping it opens the book ([bookId]), or the app when no book is known yet.
 */
internal class WorkNotification(
    private val context: Context,
    private val id: Int,
    private val channel: String,
    private val icon: Int,
    private val title: String,
) {
    private val handler = Handler(Looper.getMainLooper())
    private val pace = NotificationPace()
    private var shown: WorkProgress? = null
    private var latest: WorkProgress? = null
    private var waiting = false
    @Volatile private var stopped = false

    @Volatile var bookId: String? = null

    /** A button on the notice (Pause, for a story being prepared); none when null. */
    @Volatile var action: NotificationCompat.Action? = null

    private fun openIntent(): PendingIntent =
        PendingIntent.getActivity(
            context,
            id,
            Intent(context, MainActivity::class.java)
                .setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .apply { bookId?.let { putExtra(MainActivity.EXTRA_BOOK_ID, it) } },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    fun build(progress: WorkProgress): Notification =
        NotificationCompat.Builder(context, channel)
            .setSmallIcon(icon)
            .setContentTitle(title)
            .setContentText(progress.text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(progress.text))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(openIntent())
            .setProgress(progress.total.coerceAtLeast(0), progress.done, !progress.determinate)
            .apply { action?.let { addAction(it) } }
            .build()

    /** Marks [progress] as on screen: the notice [build] made for `startForeground`. */
    fun started(progress: WorkProgress) {
        synchronized(this) {
            stopped = false
            shown = progress
            pace.posted(SystemClock.elapsedRealtime())
        }
    }

    fun update(progress: WorkProgress) {
        if (stopped) return
        val delay: Long
        synchronized(this) {
            if (progress == shown && !waiting) return
            latest = progress
            if (waiting) return
            delay = pace.delayFor(SystemClock.elapsedRealtime())
            if (delay > 0) waiting = true
        }
        if (delay == 0L) post() else handler.postDelayed(::post, delay)
    }

    /** No more updates: the worker is leaving the foreground. */
    fun stop() {
        stopped = true
        handler.removeCallbacksAndMessages(null)
    }

    private fun post() {
        val progress: WorkProgress
        synchronized(this) {
            waiting = false
            progress = latest ?: return
            if (stopped || progress == shown) return
            shown = progress
            pace.posted(SystemClock.elapsedRealtime())
        }
        if (!allowed(context)) return
        runCatching {
            context.getSystemService(NotificationManager::class.java).notify(id, build(progress))
        }
    }

    companion object {
        /** From Android 13 a notice is shown only with the listener's permission. */
        fun allowed(context: Context): Boolean =
            Build.VERSION.SDK_INT < 33 ||
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                    PackageManager.PERMISSION_GRANTED
    }
}
