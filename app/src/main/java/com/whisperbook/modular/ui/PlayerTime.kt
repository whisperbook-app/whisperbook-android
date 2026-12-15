package com.whisperbook.modular.ui

import com.whisperbook.modular.ReaderLibrary
import com.whisperbook.modular.WindowReader
import org.json.JSONObject

/** One line's place in its chapter and the length of its accepted recording. */
internal data class LineLength(
    val id: String,
    val chapterId: String,
    /** The line's place in its chapter, 0 for the first; null when the view does not say. */
    val ordinal: Long?,
    val frames: Long?,
    val rate: Int?,
    /** False when the listener left the line out: it is not heard, so it is not counted. */
    val included: Boolean = true,
)

/** How far into their chapter the listener is, in heard time (UX review, 2026-12-02). */
internal object ChapterTime {
    /**
     * Every earlier line of the current line's chapter that is read aloud, plus [playedMs] into the
     * current one. Null when [lines] do not reach back to the chapter's first line (the window of
     * a long book that starts mid-chapter), or an earlier line read aloud has no recording yet.
     */
    fun heardMs(lines: List<LineLength>, currentId: String?, playedMs: Long): Long? {
        val index = lines.indexOfFirst { it.id == currentId }
        if (index < 0) return null
        val chapter = lines[index].chapterId
        var total = playedMs.coerceAtLeast(0)
        var i = index - 1
        while (i >= 0 && lines[i].chapterId == chapter) {
            val line = lines[i]
            if (line.included) {
                val frames = line.frames ?: return null
                val rate = line.rate?.takeIf { it > 0 } ?: return null
                total += frames * 1000 / rate
            }
            i--
        }
        // Stopped at another chapter's line: the walk reached this chapter's first line. Stopped
        // at the start of the lines given: only the first line's own ordinal can say so.
        val first = lines[i + 1]
        return if (i >= 0 || first.ordinal == 0L) total else null
    }

    /**
     * The lines of [snapshot] in reading order, with their recordings' lengths. A long book's view
     * gives its window's rows and their place in the chapter; a short book's view gives every line,
     * so a line's place is counted here.
     */
    fun lines(snapshot: JSONObject): List<LineLength> {
        fun length(utterance: JSONObject, ordinal: Long?): LineLength {
            val take = utterance.optJSONObject("adopted_take")
            return LineLength(
                id = utterance.optString("logical_utterance_id"),
                chapterId = utterance.optString("chapter_id"),
                ordinal = ordinal,
                frames = take?.optLong("sample_frames")?.takeIf { take.has("sample_frames") },
                rate = take?.optInt("sample_rate")?.takeIf { take.has("sample_rate") },
                included = utterance.optBoolean("included", true),
            )
        }
        if (WindowReader.isWindowView(snapshot))
            return ReaderLibrary.objects(snapshot.optJSONArray("window_rows")).map { row ->
                length(row.getJSONObject("utterance"), row.optLong("ordinal", -1).takeIf { it >= 0 })
            }
        val seen = mutableMapOf<String, Long>()
        return ReaderLibrary.objects(snapshot.optJSONArray("utterances")).map { utterance ->
            val chapter = utterance.optString("chapter_id")
            val ordinal = seen.getOrDefault(chapter, 0L)
            seen[chapter] = ordinal + 1
            length(utterance, ordinal)
        }
    }
}

/** The player's back and forward: a line at a time, the unit the story is told in. */
internal object LineSkip {
    /** Once this much of a line was heard, "back" starts it again rather than the line before. */
    const val RESTART_AFTER_MS = 3_000L

    fun restartsLine(playedMs: Long): Boolean = playedMs > RESTART_AFTER_MS

    /** The nearest line before [currentId] that can be heard. */
    fun previous(lines: List<Line>, currentId: String?): String? {
        val index = lines.indexOfFirst { it.id == currentId }
        if (index < 0) return null
        return lines.subList(0, index).lastOrNull(::hearable)?.id
    }

    /** The nearest line after [currentId] that can be heard. */
    fun next(lines: List<Line>, currentId: String?): String? {
        val index = lines.indexOfFirst { it.id == currentId }
        if (index < 0) return null
        return lines.subList(index + 1, lines.size).firstOrNull(::hearable)?.id
    }

    private fun hearable(line: Line) =
        line.id != null && line.recorded && line.included && !line.aside && !line.pending
}
