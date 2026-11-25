package com.whisperbook.modular.ui

import kotlin.math.exp

/**
 * Where the sentence being spoken sits inside its item of the reading page, as its text was laid
 * out. The item writes it when it is drawn; the scroll that follows the voice reads it every frame.
 * Plain fields, not state: writing them must not redraw the page.
 */
internal class SpokenSpot {
    /** The line it is for; a spot left by another line is not used. */
    var lineId: String? = null
        private set

    /** Top of the sentence's first line, from the top of its item, in pixels. */
    var top: Float = 0f
        private set

    /** Top of the next sentence's first line in the same item; null when the sentence ends the item. */
    var next: Float? = null
        private set

    fun report(lineId: String, top: Float, next: Float?) {
        this.lineId = lineId
        this.top = top
        this.next = next
    }
}

/**
 * The reading page scrolls slowly with the voice instead of jumping each sentence to the top (the
 * owner, 2026-11-23). The point being spoken moves from the sentence's first line to the next
 * sentence's as the sentence plays, and the page glides to keep that point on a reading line a
 * little above the middle of the page.
 */
internal object Follow {
    /** The reading line, as a share of the page's height from its top. */
    const val ANCHOR = 0.3f

    /** How quickly the page closes the distance to the reading line: a time constant, in ms. */
    const val CATCH_UP_MS = 450f

    /** After the listener scrolls by hand, the page waits this long before it follows again. */
    const val HOLD_MS = 3000L

    /** Closer than this to the reading line, the page is at rest. */
    const val LEAST_PX = 0.5f

    /** While the page is on its reading line, it looks again after this long, not on every frame. */
    const val IDLE_MS = 50L

    /** How far through its recording the line is, from 0 to 1; 0 while the length is unknown. */
    fun progress(positionMs: Long, durationMs: Long): Float =
        if (durationMs <= 0 || positionMs < 0) 0f else (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)

    /**
     * The point being spoken, from the top of its item: from the sentence's line ([top]) towards the
     * next sentence's ([next]), or the top of the next item when the sentence ends this one.
     */
    fun point(top: Float, next: Float?, itemSize: Int, gap: Float, progress: Float): Float {
        val end = next ?: (itemSize + gap)
        return top + (end - top).coerceAtLeast(0f) * progress.coerceIn(0f, 1f)
    }

    /** The share of [distance] one frame of [frameMs] covers: an even glide whatever the frame rate. */
    fun step(distance: Float, frameMs: Float): Float =
        distance * (1f - exp(-frameMs.coerceAtLeast(0f) / CATCH_UP_MS))
}

/** What a chapter's chip on the reading page says. */
internal object ChapterChips {
    /**
     * The number and the title, or the title alone when it already says the number ("Chapter 3",
     * "3. The Ball"), or the number alone when there is no title.
     */
    fun label(number: Int?, title: String): String {
        val words = title.trim()
        if (number == null) return words
        if (words.isEmpty()) return number.toString()
        if (Regex("(^|\\D)$number(\\D|$)").containsMatchIn(words)) return words
        return "$number · $words"
    }
}
