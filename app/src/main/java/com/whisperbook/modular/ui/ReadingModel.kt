package com.whisperbook.modular.ui

/** What the reading page shows: the chapter's text in order, and the floating player. */
internal data class ReadingModel(
    val items: List<ReadingItem>,
    /** The line being spoken (or where the listener stopped), when it is on this page: one speaker's passage. */
    val spokenLineId: String?,
    val player: PlayerModel,
) {
    /** Position of the item holding [lineId], for scrolling; -1 when it is not on this page. */
    fun indexOf(lineId: String?): Int =
        if (lineId == null) -1
        else
            items.indexOfFirst { item ->
                when (item) {
                    is ChapterOpener -> item.lineId == lineId
                    is Paragraph -> item.sentences.any { it.id == lineId }
                }
            }

    fun sentence(lineId: String?): Sentence? =
        if (lineId == null) null
        else
            items.asSequence().filterIsInstance<Paragraph>().flatMap { it.sentences }.firstOrNull {
                it.id == lineId
            }
}

internal sealed interface ReadingItem {
    val key: String
}

/** The head of a chapter: its number in words, and its title. */
internal data class ChapterOpener(
    override val key: String,
    /** One-based chapter number, or null when it is unknown or the title already says it. */
    val number: Int?,
    val title: String,
    /** The heading's own sentence, when the heading is narrated. */
    val lineId: String?,
) : ReadingItem

/** One paragraph of plain book text, as the lines the story is spoken in: each one speaker's passage. */
internal data class Paragraph(
    override val key: String,
    val sentences: List<Sentence>,
    /** A heading inside a chapter. */
    val heading: Boolean,
) : ReadingItem {
    val text: String
        get() = sentences.joinToString(" ") { it.text }
}

internal data class Sentence(
    /** Null when this text has no narration span yet: it can be read but not picked. */
    val id: String?,
    val text: String,
    val leftOut: Boolean,
    /** The chapter to start, when this text belongs to a chapter that is not planned yet. */
    val pendingChapterId: String?,
)

internal data class PlayerModel(
    val button: PlayerButton,
    val enabled: Boolean,
    val voice: PlayerVoice,
    val ready: ReadyAudio,
    val pace: Float,
    /** The line the speaker sheet opens for when the listener taps the speaker's name. */
    val lineId: String?,
    /** While narration is being prepared: which chapter, of how many. */
    val progress: Progress? = null,
    /** How much of the current chapter was heard; null when it cannot be known (ChapterTime). */
    val heardMs: Long? = null,
    /** A line to go back to, or the held line to start again. */
    val canBack: Boolean = false,
    /** A recorded line follows the current one. */
    val canForward: Boolean = false,
    /** Minutes until the sleep timer stops the reading; null when it is off. */
    val sleepMinutes: Int? = null,
    /** The same, in milliseconds, for the small dial's wedge. */
    val sleepMs: Long? = null,
)

internal enum class PlayerButton { Pause, Play, Prepare }

internal sealed interface PlayerVoice {
    data class Speaking(val who: Speaker) : PlayerVoice

    /** Paused on a line: this speaker goes on when the listener presses play. */
    data class Next(val who: Speaker) : PlayerVoice

    /** The listener asked to play and the next line is still being prepared. */
    data object Waiting : PlayerVoice

    data object ReadyToListen : PlayerVoice

    /** The story was heard to its end; pressing play reads it again from the beginning. */
    data object Finished : PlayerVoice

    data object Quiet : PlayerVoice
}

/** Who says a line, as the listener is told. */
internal sealed interface Speaker {
    data object Storyteller : Speaker

    data object SomeoneElse : Speaker

    data class Named(val name: String) : Speaker

    companion object {
        fun of(speakerId: String?, names: Map<String, String>): Speaker =
            when {
                speakerId == null || speakerId == SOMEONE_ELSE -> SomeoneElse
                speakerId == STORYTELLER -> Storyteller
                else -> names[speakerId]?.let { Named(it) } ?: SomeoneElse
            }
    }
}

/** What the player can see of playback. */
internal data class PlaybackFacts(
    val playing: Boolean,
    /** The listener asked for playback, whether or not sound is coming yet. */
    val wantsToPlay: Boolean,
    /** The player holds the line it stopped on, and that line is still in the book's page. */
    val holdsLine: Boolean,
    val ended: Boolean,
    /** Accepted recordings are queued from the listener's place. */
    val queueReady: Boolean,
    val preparing: Boolean,
    /** The page is being reloaded after the book changed. */
    val refreshing: Boolean,
    val pace: Float,
    /** The story was heard to its end, from [heardToTheEnd]. */
    val finished: Boolean = false,
)

internal object Reading {
    private val numberOnly =
        Regex("""^(chapter|chapitre|part|partie|book|livre)?\s*([0-9]+|[ivxlcdm]+)\.?$""")

    /** True when a title such as "Chapter 3" already gives the number the opener would add. */
    fun titleGivesNumber(title: String): Boolean = numberOnly.matches(title.trim().lowercase())

    /**
     * Turns the plumbing's rows into the page: an opener where a chapter is known to begin, then
     * one paragraph per reading block, each made of the sentences it is spoken in.
     */
    fun items(lines: List<Line>, chapters: Map<String, ChapterName>): List<ReadingItem> {
        val items = mutableListOf<ReadingItem>()
        var index = 0
        while (index < lines.size) {
            val first = lines[index]
            val chapter = first.chapterId?.let { chapters[it] }
            val title =
                chapter?.title?.ifBlank { if (first.heading) first.text.trim() else "" }.orEmpty()
            if (first.startsChapter && chapter != null && title.isNotBlank()) {
                val heading = openingHeading(lines, index)
                // What stands before the heading in the book stands before the opener here.
                if (heading != null)
                    while (index < heading) index = paragraph(lines, index, items, setAside = true)
                items +=
                    ChapterOpener(
                        key = "chapter:${chapter.id}",
                        number = chapter.index?.plus(1)?.takeUnless { titleGivesNumber(title) },
                        title = title,
                        lineId = heading?.let { lines[it].id },
                    )
                if (heading != null) {
                    // The heading's block is shown as the opener's title, not again as text.
                    index = endOfBlock(lines, heading)
                    continue
                }
            }
            index = paragraph(lines, index, items)
        }
        return items
    }

    /**
     * Where the heading that opens a chapter stands: on the chapter's first row, or after rows
     * the book sets aside (a title line, a title page). Null when the chapter begins with story
     * text or has no heading; its opener then folds nothing. "Left out" cannot tell these rows
     * apart: before a chapter is planned every row counts as included.
     */
    private fun openingHeading(lines: List<Line>, start: Int): Int? {
        var at = start
        while (
            at < lines.size &&
                lines[at].chapterId == lines[start].chapterId &&
                (at == start || !lines[at].startsChapter)
        ) {
            if (lines[at].heading) return at
            if (!lines[at].aside) return null
            at++
        }
        return null
    }

    /** The row after the last row of the block that begins at [start]. */
    private fun endOfBlock(lines: List<Line>, start: Int): Int {
        val first = lines[start]
        var end = start + 1
        while (
            first.blockId != null &&
                end < lines.size &&
                lines[end].blockId == first.blockId &&
                lines[end].chapterId == first.chapterId &&
                !lines[end].startsChapter
        ) end++
        return end
    }

    /**
     * Adds the block that begins at [start] as one paragraph; returns the row after it. Text the
     * book [setAside] before a chapter's heading was never the listener's to leave out, so it is
     * not marked left out, although the plumbing reports it as not included once the chapter is
     * planned.
     */
    private fun paragraph(
        lines: List<Line>,
        start: Int,
        items: MutableList<ReadingItem>,
        setAside: Boolean = false,
    ): Int {
        val end = endOfBlock(lines, start)
        items +=
            Paragraph(
                key = "text:${lines[start].key}",
                sentences =
                    lines.subList(start, end).map { line ->
                        Sentence(
                            id = line.id?.takeIf { it.isNotEmpty() },
                            text = tidyText(line.text),
                            leftOut = !line.included && !setAside,
                            pendingChapterId = line.chapterId.takeIf { line.pending },
                        )
                    },
                heading = lines[start].heading,
            )
        return end
    }

    fun player(
        facts: PlaybackFacts,
        ready: ReadyAudio,
        /** The line the player holds, else the place saved in the book, when it is on the page. */
        line: Line?,
        names: Map<String, String>,
        progress: Progress? = null,
        heardMs: Long? = null,
        canBack: Boolean = false,
        canForward: Boolean = false,
        sleepMinutes: Int? = null,
        sleepMs: Long? = null,
    ): PlayerModel {
        val who = line?.let { Speaker.of(it.speakerId, names) }
        return PlayerModel(
            button =
                when {
                    facts.playing -> PlayerButton.Pause
                    // A finished story is played again, never prepared again: its audio exists.
                    facts.queueReady || facts.holdsLine || facts.finished -> PlayerButton.Play
                    else -> PlayerButton.Prepare
                },
            enabled =
                facts.playing ||
                    (!facts.refreshing &&
                        (!facts.preparing || facts.queueReady || facts.holdsLine || facts.finished)),
            voice =
                when {
                    facts.playing && who != null -> PlayerVoice.Speaking(who)
                    facts.wantsToPlay && facts.preparing && !facts.playing -> PlayerVoice.Waiting
                    facts.finished && !facts.playing -> PlayerVoice.Finished
                    who != null && (facts.holdsLine || facts.queueReady) -> PlayerVoice.Next(who)
                    facts.queueReady || facts.playing -> PlayerVoice.ReadyToListen
                    else -> PlayerVoice.Quiet
                },
            ready = ready,
            pace = facts.pace,
            lineId = line?.id.takeUnless { facts.finished && !facts.playing },
            progress = progress.takeIf { facts.preparing },
            heardMs = heardMs.takeUnless { facts.finished && !facts.playing },
            canBack = canBack && !facts.finished,
            canForward = canForward && !facts.finished,
            sleepMinutes = sleepMinutes,
            sleepMs = sleepMs,
        )
    }

    /** Where hearing a story again starts: the first line of [lines] that has a recording to play. */
    fun firstToHear(lines: List<Line>): String? =
        lines.firstOrNull { it.id != null && it.included && it.recorded }?.id

    /** The line with this id, when it is on the page. */
    fun line(lines: List<Line>, lineId: String?): Line? =
        if (lineId.isNullOrEmpty()) null else lines.firstOrNull { it.id == lineId }

    fun build(
        lines: List<Line>,
        chapters: Map<String, ChapterName>,
        names: Map<String, String>,
        facts: PlaybackFacts,
        ready: ReadyAudio,
        lineId: String?,
        progress: Progress? = null,
    ): ReadingModel {
        val line = line(lines, lineId)
        return ReadingModel(
            items = items(lines, chapters),
            spokenLineId = line?.id,
            player = player(facts, ready, line, names, progress),
        )
    }
}
