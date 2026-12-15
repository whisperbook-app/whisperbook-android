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

/** A book's title and, when its file name gives one apart, its author. */
internal data class BookName(val title: String, val author: String?)

/**
 * What a book is called on screen. The title its own text gives is shown as written. Without one,
 * the file name is read as people name downloaded books (UX review, 2026-12-02): download clutter
 * at the end is left out ("(z-lib.org)", "(1937)", "[EPUB]"); "Title - Author" or "Author - Title"
 * is split when exactly one side looks like a person's name, so a wrong author is never guessed;
 * and a trailing article goes back in front ("Chronicles of Amber, The" → "The Chronicles of
 * Amber"). Anything else stays as the file name without its extension.
 */
internal fun bookName(name: String, title: String?): BookName {
    title?.trim()?.takeIf { it.isNotEmpty() }?.let { return BookName(it, null) }
    var base = displayTitle(name)
    if (' ' !in base && '_' in base) base = base.replace('_', ' ')
    base = base.replace(Regex("\\s+"), " ").trim()
    while (true) base = clutter.find(base)?.let { base.substring(0, it.range.first).trim() } ?: break
    val parts = base.split(separator)
    if (parts.size == 2 && parts.all { it.isNotBlank() }) {
        val (left, right) = parts.map { it.trim() }
        val people = listOf(left, right).map(::looksLikePerson)
        if (people[0] != people[1]) {
            val (book, author) = if (people[1]) left to right else right to left
            return BookName(frontArticle(book), author)
        }
    }
    return BookName(frontArticle(base), null)
}

/** The title [bookName] gives: what every screen calls the book. */
internal fun storyTitle(name: String, title: String?): String = bookName(name, title).title

/** The author [bookName] gives, when the file name gives one apart. */
internal fun storyAuthor(name: String, title: String?): String? = bookName(name, title).author

/** " - ", " – " or " — " between a title and an author; a hyphen inside a word is not one. */
private val separator = Regex("\\s[-–—]\\s")

/** One trailing group added by a download site, a copy or a format: never part of a title. */
private val clutter =
    Regex(
        "\\s*[(\\[](\\d{4}|\\d{1,2}|z-?lib(rary)?(\\.\\w+)?|libgen(\\.\\w+)?|anna'?s archive|" +
            "epub|pdf|mobi|azw3?|txt|ebook|retail)[)\\]]$",
        RegexOption.IGNORE_CASE,
    )

private val leadingArticles =
    setOf("the", "a", "an", "le", "la", "les", "l'", "un", "une", "der", "die", "das", "el", "los", "las")

/** Capitalised words that make a phrase a title, not a person's name. */
private val titleWords = leadingArticles + setOf("of", "and", "in", "on", "to", "for", "with", "at", "et")

/** Small words inside a person's name: "Antoine de Saint-Exupéry", "Ludwig van Beethoven". */
private val particles =
    setOf("de", "du", "des", "d'", "von", "van", "der", "den", "da", "di", "del", "y", "la", "le")

/**
 * Two to five words, each an initial ("J.", "J.R.R.") or a capitalised word, with small particles
 * inside but not at either end; no digits, no comma, no article or "of" anywhere.
 */
private fun looksLikePerson(phrase: String): Boolean {
    val words = phrase.split(' ').filter { it.isNotEmpty() }
    if (words.size !in 2..5 || phrase.any { it.isDigit() } || ',' in phrase) return false
    return words.withIndex().all { (index, word) ->
        val lower = word.lowercase()
        when {
            Regex("(\\p{Lu}\\.)+").matches(word) -> true
            lower in particles && word == lower -> index != 0 && index != words.lastIndex
            lower in titleWords -> false
            else -> Regex("\\p{Lu}[\\p{L}'’-]*\\.?").matches(word)
        }
    }
}

/** "Chronicles of Amber, The" → "The Chronicles of Amber"; "Étranger, L'" → "L'Étranger". */
private fun frontArticle(title: String): String {
    val match = Regex("^(.+),\\s*(\\p{L}+'?)$").find(title) ?: return title
    val (rest, article) = match.destructured
    if (article.lowercase() !in leadingArticles) return title
    return if (article.endsWith("'")) article + rest else "$article $rest"
}

/** A stable cover cloth for a book: the same id always gets the same colour. */
internal fun clothFor(bookId: String, cloths: Int = Palette.Cloth.size): Int {
    var hash = 7
    for (character in bookId) hash = (hash * 31 + character.code) and 0x7fffffff
    return hash % cloths
}
