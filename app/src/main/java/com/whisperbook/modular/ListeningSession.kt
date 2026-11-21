package com.whisperbook.modular

import kotlin.math.roundToInt

/**
 * How much of a long book is prepared at a time: about one listening session of chapters from the
 * listener's place, then the next such set when the listener asks for it.
 *
 * Every time here is an estimate from the chapter's word count at a fixed reading pace, not
 * measured audio. No processor is asked; only chapter identities the Conductor already accepted.
 */
internal object ListeningSession {
    data class Policy(
        val wordsPerMinute: Int = 150,
        /** A book estimated longer than this is prepared one session at a time. */
        val longBookMinutes: Int = 180,
        /** About how long one session of chapters lasts. */
        val sessionMinutes: Int = 60,
        /** The prompt for the next set comes back when this much or less is left to hear. */
        val nearEndMinutes: Int = 10,
    )

    data class ChapterLength(val id: String, val words: Long)

    /** The next set of chapters to prepare, its estimated minutes, and the chapter it follows. */
    data class Offer(val chapterIds: List<String>, val minutes: Int, val afterChapterId: String?)

    /** When the prompt for the next set may show. A later boundary also ends the earlier one. */
    enum class Boundary {
        /** The chosen chapters are prepared. */
        Ready,

        /** The listener is near the end of the last chosen chapter. */
        NearEnd,
    }

    /** Words as a listener hears them: tokens with at least one letter or digit. */
    fun words(text: String): Long {
        var count = 0L
        var counted = false
        for (character in text) {
            if (character.isWhitespace()) counted = false
            else if (!counted && character.isLetterOrDigit()) {
                count++
                counted = true
            }
        }
        return count
    }

    private fun totalWords(chapters: List<ChapterLength>) = chapters.sumOf { it.words.coerceAtLeast(0) }

    fun minutes(words: Long, policy: Policy): Double = words.toDouble() / policy.wordsPerMinute

    fun isLong(chapters: List<ChapterLength>, policy: Policy): Boolean =
        minutes(totalWords(chapters), policy) > policy.longBookMinutes

    /**
     * About one session of consecutive chapters from [from]: at least one chapter, then chapters
     * while the total is under the session; the chapter that crosses it is kept only when the total
     * lands closer to the session with it than without. [stop] ends the run before a chapter.
     */
    private fun sessionFrom(
        chapters: List<ChapterLength>,
        from: Int,
        policy: Policy,
        stop: (String) -> Boolean = { false },
    ): List<ChapterLength> {
        val target = policy.sessionMinutes.toLong() * policy.wordsPerMinute
        val result = mutableListOf<ChapterLength>()
        var total = 0L
        for (chapter in chapters.drop(from.coerceAtLeast(0))) {
            if (stop(chapter.id)) break
            val words = chapter.words.coerceAtLeast(0)
            if (result.isNotEmpty()) {
                if (total >= target) break
                val with = total + words
                if (with > target && with - target > target - total) break
            }
            result += chapter
            total += words
        }
        return result
    }

    /** The chapters a long book selects by default from [currentChapterId]; null for a book that is not long. */
    fun defaultSelection(chapters: List<ChapterLength>, currentChapterId: String?, policy: Policy): List<String>? {
        if (!isLong(chapters, policy)) return null
        val at = chapters.indexOfFirst { it.id == currentChapterId }.coerceAtLeast(0)
        return sessionFrom(chapters, at, policy).map { it.id }
    }

    /**
     * The set after the chosen chapters the listener is in: from the first unselected chapter past
     * the selected run that starts at [currentChapterId], up to the next chosen chapter or about
     * one session. Null when nothing is left to offer.
     */
    fun nextOffer(chapters: List<ChapterLength>, selected: Set<String>, currentChapterId: String?, policy: Policy): Offer? {
        val at = chapters.indexOfFirst { it.id == currentChapterId }.coerceAtLeast(0)
        var last = at - 1
        while (last + 1 < chapters.size && chapters[last + 1].id in selected) last++
        val next = sessionFrom(chapters, last + 1, policy) { it in selected }
        if (next.isEmpty()) return null
        val minutes = minutes(totalWords(next), policy).roundToInt().coerceAtLeast(1)
        return Offer(next.map { it.id }, minutes, chapters.getOrNull(last)?.id?.takeIf { last >= at })
    }

    /**
     * The boundary the prompt stands at, if any: near the end of the last chosen chapter (with
     * [minutesAhead] of prepared audio left; null when unmeasured), else the chosen chapters ready.
     */
    fun boundary(
        offer: Offer?,
        ready: Boolean,
        preparing: Boolean,
        currentChapterId: String?,
        minutesAhead: Double?,
        policy: Policy,
    ): Boundary? {
        if (offer == null || preparing) return null
        if (
            offer.afterChapterId != null &&
                currentChapterId == offer.afterChapterId &&
                minutesAhead != null &&
                minutesAhead <= policy.nearEndMinutes
        )
            return Boundary.NearEnd
        return if (ready) Boundary.Ready else null
    }

    fun key(bookId: String, offer: Offer, boundary: Boundary) =
        "$bookId/${offer.chapterIds.first()}/${boundary.name}"

    /** The prompt to show at [boundary] unless "Not now" was answered there or at a later boundary. */
    fun visible(bookId: String, offer: Offer?, boundary: Boundary?, dismissed: Set<String>): Boundary? {
        if (offer == null || boundary == null) return null
        val laterOrSame = Boundary.entries.filter { it.ordinal >= boundary.ordinal }
        return boundary.takeIf { laterOrSame.none { key(bookId, offer, it) in dismissed } }
    }

    /** The selection with [added], in reading order; unknown chapters are dropped. */
    fun withChapters(order: List<String>, selected: Set<String>, added: List<String>): List<String> =
        order.filter { it in selected || it in added }

    /**
     * Where [chapterId] stands, from one: among the chosen chapters when there is a selection and
     * it holds the chapter, else in the whole book. Null for an unknown chapter.
     */
    fun place(order: List<String>, selected: Set<String>?, chapterId: String): Pair<Int, Int>? {
        if (selected != null && chapterId in selected) {
            val chosen = order.filter { it in selected }
            return chosen.indexOf(chapterId) + 1 to chosen.size
        }
        val at = order.indexOf(chapterId)
        return if (at < 0) null else at + 1 to order.size
    }
}
