package com.whisperbook.modular

import android.os.SystemClock
import org.json.JSONObject

/** Presentation reuse only. Actual authority reads are always fresh; commands never use this view. */
internal class UiReaderPolling(private val host: NativeComposition,
                               private val clock: () -> Long = SystemClock::elapsedRealtime) {
    private var previousKey: Key? = null
    private var lastReadAt: Long? = null
    private data class Progress(val book: String, val state: String, val ready: Int, val total: Int)
    private var previousProgress: Progress? = null
    private var previousChange = -1L
    // The reading page's window of a long book, kept while the voice moves through it.
    private var keptStart: Long? = null
    private var keptCount = 0

    fun read(bookId: String, previous: JSONObject, windowCursor: JSONObject? = null,
             windowCollection: String = "utterances", chapterCursor: JSONObject? = null,
             auxiliaryCursor: JSONObject? = null, auxiliaryCollection: String? = null,
             preparation: JSONObject? = null, sounding: Boolean = false,
             readingRef: JSONObject? = null): JSONObject {
        val progress = preparation?.let { Progress(it.optString("book_id"), it.optString("state"), it.optInt("ready"), it.optInt("total")) }
        val change = host.presentationChanges.get()
        val saved = previousKey
        if (preparation?.optString("book_id") == bookId && preparation.optString("state") == "preparing" && !sounding &&
            saved != null && saved.book == bookId && saved.copy(window = NativeComposition.canonical(windowCursor),
                collection = windowCollection, chapters = NativeComposition.canonical(chapterCursor),
                auxiliary = NativeComposition.canonical(auxiliaryCursor), auxiliaryCollection = auxiliaryCollection) == saved && saved.matches(previous) &&
            (readingRef == null || NativeComposition.canonical(readingRef) == saved.reading) &&
            !previous.optBoolean("window_refreshing") && progress == previousProgress && change == previousChange &&
            lastReadAt?.let { clock() - it in 0 until 5_000 } == true) return previous
        val head = host.windowHeadOrNull(bookId)
        val key = head?.let { Key.of(it, windowCursor, windowCollection, chapterCursor, auxiliaryCursor, auxiliaryCollection) }
        previousProgress = progress
        previousChange = change
        if (key != null && key == previousKey && !previous.optBoolean("window_refreshing") && key.matches(previous)) {
            lastReadAt = clock()
            return previous
        }
        previousKey = null
        val following = windowCursor == null && windowCollection == "utterances"
        val view = host.observeForUi(bookId, windowCursor = windowCursor, windowCollection = windowCollection,
            chapterCursor = chapterCursor, auxiliaryCursor = auxiliaryCursor,
            auxiliaryCollection = auxiliaryCollection, knownHead = head, boundedBeforeScript = true,
            readingLead = if (following) WindowReader.READING_LEAD else 0,
            keptStart = keptStart.takeIf { following }, keptCount = keptCount).getJSONObject("snapshot")
        if (following && WindowReader.isWindowView(view)) {
            keptStart = view.optLong("window_offset")
            keptCount = view.optJSONArray("window_rows")?.length() ?: 0
        }
        // A command may have raced the whole-book observe or the bounded reader's retry.
        // Reuse only if the result actually belongs to the fresh head that was queried.
        if (key != null && key.matches(view)) previousKey = key
        lastReadAt = clock()
        return view
    }

    internal data class Key(val book: String, val reading: String, val revision: Long, val mode: String,
                            val window: String, val collection: String, val chapters: String,
                            val auxiliary: String, val auxiliaryCollection: String?) {
        fun matches(view: JSONObject): Boolean {
            val authority = if (WindowReader.isWindowView(view)) view.getJSONObject("window_head") else view
            return authority.optString("book_id") == book && authority.optLong("revision", -1) == revision &&
                NativeComposition.canonical(authority.opt("reading_book")) == reading &&
                (if (WindowReader.isWindowView(view)) authority.optString("script_mode") == mode else mode == "whole")
        }

        companion object {
            fun of(head: JSONObject, windowCursor: JSONObject? = null, windowCollection: String = "utterances",
                   chapterCursor: JSONObject? = null, auxiliaryCursor: JSONObject? = null,
                   auxiliaryCollection: String? = null) = Key(head.getString("book_id"),
                NativeComposition.canonical(head.opt("reading_book")), head.getLong("revision"), head.getString("script_mode"),
                NativeComposition.canonical(windowCursor), windowCollection, NativeComposition.canonical(chapterCursor),
                NativeComposition.canonical(auxiliaryCursor), auxiliaryCollection)
        }
    }
}
