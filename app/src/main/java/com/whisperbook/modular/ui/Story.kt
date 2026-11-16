package com.whisperbook.modular.ui

/*
 * Plain facts about the open story, read from the plumbing by StateReader. Every screen's model is
 * built from these by a pure function, so the screens can be tested without Android.
 */

/** Ids the Conductor gives the two speakers that are not people of the story. */
internal const val STORYTELLER = "narrator"
internal const val SOMEONE_ELSE = "unknown"

/** One passage as the plumbing lists it: a sentence with a narration span, or text not yet planned. */
internal data class Line(
    /** Stable key of the row (utterance id, or block id for text that is not planned yet). */
    val key: String,
    /** The Conductor's id for the sentence; null when the text has no narration span. */
    val id: String?,
    val chapterId: String?,
    val blockId: String?,
    val text: String,
    val speakerId: String? = null,
    val voiceId: String? = null,
    /** False when the listener left this line out. */
    val included: Boolean = true,
    /** True when an accepted recording exists for the line. */
    val recorded: Boolean = false,
    val heard: Boolean = false,
    /** True when the chapter this text belongs to has not been planned yet. */
    val pending: Boolean = false,
    val heading: Boolean = false,
    /** True when this row is known to be the first of its chapter. */
    val startsChapter: Boolean = false,
    /** True for text the book keeps but never reads aloud: a title line, a title page, a note. */
    val aside: Boolean = false,
)

/** Whether a reading block of this role is kept in the book but never read aloud. */
internal fun isSetAside(role: String?): Boolean =
    !role.isNullOrEmpty() && role !in setOf("narration", "dialogue", "heading")

/** A chapter's name and its place in the book (zero-based), when the place is known. */
internal data class ChapterName(val id: String, val title: String, val index: Int?)

/** What the plumbing knows about one chapter's narration. */
internal data class Chapter(
    val name: ChapterName,
    /** False when the listener left the chapter out. */
    val selected: Boolean,
    /** Some of the chapter is planned or recorded. */
    val begun: Boolean,
    /** Every included line has its accepted recording. */
    val ready: Boolean,
    /** Every included line was heard; null when the plumbing cannot say for this chapter. */
    val heard: Boolean?,
)

/** How far one chapter that is read aloud has been heard, as the plumbing tells it. */
internal data class ChapterHearing(
    /** The chapter has its script, so its lines are known. */
    val planned: Boolean,
    /** Whether its last line read aloud was heard through; null when none of it is read aloud. */
    val lastLineHeard: Boolean?,
)

/**
 * True when the listener heard the story to its end. [chapters] are those read aloud, in the
 * book's order.
 *
 * The Conductor keeps no place in a book whose last line was heard through, exactly as in one
 * never opened, so the saved place cannot tell the two apart: what was heard does. Lines skipped on
 * the way do not count against the end; a chapter still waiting for its script after the last
 * heard line does, because the story then goes on.
 */
internal fun heardToTheEnd(savedLineId: String?, chapters: List<ChapterHearing>): Boolean {
    if (savedLineId != null) return false
    val closing = chapters.indexOfLast { it.lastLineHeard != null }
    return closing >= 0 &&
        chapters[closing].lastLineHeard == true &&
        chapters.drop(closing + 1).all { it.planned }
}

/**
 * Whether the open story is finished. [published] is the Conductor's own word (`playback_ended` in
 * the book's head): true or false when the view carries a head, null when it does not. A long
 * book, open one part at a time, has only that word; a whole book's view lists every line, and
 * [heardToTheEnd] reads it.
 */
internal fun storyFinished(
    published: Boolean?,
    savedLineId: String?,
    chapters: List<ChapterHearing>,
): Boolean = published ?: heardToTheEnd(savedLineId, chapters)

/** A person of the story the listener may see. */
internal data class Person(val id: String, val name: String, val voiceId: String?)

/** One accepted recording waiting ahead of the listener. */
internal data class Take(val lineId: String, val frames: Long, val rate: Int)

/** How much audio is ready from where the listener is. */
internal sealed interface ReadyAudio {
    /** Nothing is ready and nothing is being prepared. */
    data object None : ReadyAudio

    /** Nothing is ready yet, and preparation is running. */
    data object Preparing : ReadyAudio

    data object UnderAMinute : ReadyAudio

    /** [atLeast] is true when more is ready beyond the part of the book this view can measure. */
    data class Minutes(val minutes: Int, val atLeast: Boolean) : ReadyAudio

    companion object {
        /**
         * Sums the accepted recordings from the line being heard onwards. [takes] is the unbroken
         * run the player would play; [playedMs] is how far into [currentLineId] the listener is.
         */
        fun of(
            takes: List<Take>,
            currentLineId: String?,
            playedMs: Long,
            preparing: Boolean,
            moreBeyond: Boolean,
        ): ReadyAudio {
            val from = takes.indexOfFirst { it.lineId == currentLineId }
            val ahead = if (from >= 0) takes.drop(from) else takes
            var milliseconds = 0L
            for (take in ahead) if (take.rate > 0) milliseconds += take.frames * 1000 / take.rate
            if (from >= 0) milliseconds -= playedMs.coerceAtLeast(0)
            val seconds = milliseconds.coerceAtLeast(0) / 1000
            return when {
                seconds >= 60 -> Minutes((seconds / 60).toInt(), moreBeyond)
                seconds > 0 -> UnderAMinute
                preparing -> Preparing
                else -> None
            }
        }
    }
}

/** A book title as shown: the file name without its extension. */
internal fun displayTitle(name: String): String {
    val trimmed = name.trim()
    val dot = trimmed.lastIndexOf('.')
    val extension = if (dot > 0) trimmed.substring(dot + 1).lowercase() else ""
    return if (extension in setOf("txt", "epub", "pdf", "html", "htm")) trimmed.substring(0, dot)
    else trimmed
}

/**
 * What a book is called on screen: the title its own text gives when it gives one, else the
 * file name without its extension.
 */
internal fun storyTitle(name: String, title: String?): String =
    title?.trim()?.takeIf { it.isNotEmpty() } ?: displayTitle(name)

/** A stable cover cloth for a book: the same id always gets the same colour. */
internal fun clothFor(bookId: String, cloths: Int = Palette.Cloth.size): Int {
    var hash = 7
    for (character in bookId) hash = (hash * 31 + character.code) and 0x7fffffff
    return hash % cloths
}
