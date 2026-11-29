package com.whisperbook.modular.ui

import com.whisperbook.modular.ReaderLibrary
import com.whisperbook.modular.WindowReader
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/**
 * Reads the plain facts the screens are built from out of the plumbing's own state: the book's
 * metadata, the view the reader polls, the queue of accepted recordings and the status files.
 * Nothing here decides what a screen says; the builders in the model files do that.
 */
internal object StateReader {
    private fun text(value: JSONObject?, key: String): String? =
        value?.optString(key)?.takeIf { it.isNotEmpty() && it != "null" }

    /** The offset a page cursor really has: a cursor from another revision is ignored, as the reader does. */
    fun cursorOffset(cursor: JSONObject?, snapshot: JSONObject, collection: String): Long {
        val head = snapshot.optJSONObject("window_head") ?: return 0
        return cursor
            ?.takeIf {
                it.optString("book_id") == head.optString("book_id") &&
                    it.optLong("revision", -1) == head.optLong("revision") &&
                    it.optString("collection") == collection
            }
            ?.optLong("offset") ?: 0
    }

    /** The rows of the reading page, from the plumbing's passages. */
    fun lines(passages: JSONArray, book: JSONObject, snapshot: JSONObject): List<Line> {
        val windowed = WindowReader.isWindowView(snapshot)
        val blocksMode = windowed && snapshot.optString("window_collection") == "reading_blocks"
        val ordinals =
            if (windowed)
                ReaderLibrary.objects(snapshot.optJSONArray("window_rows")).associate {
                    it.getJSONObject("utterance").getString("logical_utterance_id") to
                        it.optLong("ordinal", -1)
                }
            else emptyMap()
        // A long book's rows are its spoken lines, which carry no role; the book's own record
        // keeps each block's role, so a title line and a heading are known for what they are.
        val roles =
            ReaderLibrary.objects(
                    (snapshot.optJSONObject("reading")?.takeUnless { windowed }
                            ?: book.optJSONObject("reading"))
                        ?.optJSONArray("blocks")
                )
                .associate { it.optString("block_id") to it.optString("role") }
        val textOffset = snapshot.optLong("window_text_offset")
        var previousChapter: String? = null
        return ReaderLibrary.objects(passages).mapIndexed { index, passage ->
            val id = text(passage, "logical_utterance_id")
            val chapter = text(passage, "chapter_id")
            val block = text(passage, "block_id")
            val changes = chapter != null && chapter != previousChapter
            val starts =
                when {
                    windowed && !blocksMode && id != null -> ordinals[id] == 0L
                    windowed -> changes && (index > 0 || textOffset == 0L)
                    else -> changes
                }
            previousChapter = chapter
            val role = text(passage, "role") ?: block?.let { roles[it] }
            Line(
                key = passage.optString("utterance_id", passage.optString("block_id")),
                id = id,
                chapterId = chapter,
                blockId = block,
                text = passage.optString("text"),
                speakerId = text(passage, "logical_character_id"),
                voiceId = text(passage, "voice_id"),
                included = !passage.has("included") || passage.optBoolean("included", true),
                recorded = passage.optJSONObject("adopted_take") != null,
                heard = passage.optBoolean("heard_complete"),
                pending = passage.optBoolean("analysis_pending"),
                heading = role == "heading",
                startsChapter = starts,
                aside = isSetAside(role),
            )
        }
    }

    /** The chapters the plumbing lists (for a long book, the page of chapters that is open). */
    fun chapters(book: JSONObject, snapshot: JSONObject, chapterCursor: JSONObject?): List<Chapter> {
        if (WindowReader.isWindowView(snapshot)) {
            val offset = cursorOffset(chapterCursor, snapshot, "chapters").toInt()
            return ReaderLibrary.objects(snapshot.optJSONArray("window_chapters")).mapIndexed {
                index,
                row ->
                val coverage = row.optJSONObject("coverage")
                Chapter(
                    name =
                        ChapterName(
                            row.getString("chapter_id"),
                            row.optString("title"),
                            offset + index,
                        ),
                    selected = row.optBoolean("selected", true),
                    begun =
                        coverage != null &&
                            (coverage.optLong("accepted_through") > 0 ||
                                coverage.optBoolean("complete")),
                    ready = row.optBoolean("ready"),
                    heard = null,
                )
            }
        }
        val reading = snapshot.optJSONObject("reading") ?: book.optJSONObject("reading")
        val selection =
            snapshot.optJSONArray("chapter_selection")?.let { values ->
                (0 until values.length()).map { values.getString(it) }.toSet()
            }
        val scripted = snapshot.optJSONObject("script_refs")
        class Count(var included: Int = 0, var recorded: Int = 0, var heard: Int = 0)
        val counts = mutableMapOf<String, Count>()
        ReaderLibrary.objects(snapshot.optJSONArray("utterances")).forEach { utterance ->
            if (!utterance.optBoolean("included", true)) return@forEach
            val count = counts.getOrPut(utterance.optString("chapter_id")) { Count() }
            count.included++
            if (utterance.optJSONObject("adopted_take") != null) count.recorded++
            if (utterance.optBoolean("heard_complete")) count.heard++
        }
        return ReaderLibrary.objects(reading?.optJSONArray("chapters")).mapIndexed { index, row ->
            val id = row.getString("chapter_id")
            val count = counts[id]
            val planned = scripted?.has(id) == true
            val ready = planned && count != null && count.recorded == count.included
            Chapter(
                name = ChapterName(id, row.optString("title", id), index),
                selected = selection == null || id in selection,
                begun = planned || (count?.recorded ?: 0) > 0,
                ready = ready,
                heard = if (ready) count?.heard == count?.included else false,
            )
        }
    }

    /**
     * The Conductor's own word on whether the story stands at its end, for [storyFinished]: the
     * head of a long book carries `playback_ended` (from Conductor 1.4.0; an older one never says
     * so). Null for a whole book, whose view has no head and lists every line instead.
     */
    fun publishedEnd(snapshot: JSONObject): Boolean? =
        snapshot.optJSONObject("window_head")?.optBoolean("playback_ended")

    /**
     * How far each chapter that is read aloud was heard, in the book's order, for [heardToTheEnd].
     * Empty for a long book open one part at a time: its view lists only the open part, so it
     * cannot say whether the last line of the book was heard.
     */
    fun hearing(book: JSONObject, snapshot: JSONObject): List<ChapterHearing> {
        if (WindowReader.isWindowView(snapshot)) return emptyList()
        val reading = snapshot.optJSONObject("reading") ?: book.optJSONObject("reading")
        val selection =
            snapshot.optJSONArray("chapter_selection")?.let { values ->
                (0 until values.length()).map { values.getString(it) }.toSet()
            }
        val scripted = snapshot.optJSONObject("script_refs")
        // The last line read aloud in each chapter: the plumbing lists lines in reading order.
        val lastHeard = mutableMapOf<String, Boolean>()
        ReaderLibrary.objects(snapshot.optJSONArray("utterances")).forEach { utterance ->
            if (utterance.optBoolean("included", true))
                lastHeard[utterance.optString("chapter_id")] = utterance.optBoolean("heard_complete")
        }
        return ReaderLibrary.objects(reading?.optJSONArray("chapters"))
            .map { it.getString("chapter_id") }
            .filter { selection == null || it in selection }
            .map { ChapterHearing(planned = scripted?.has(it) == true, lastLineHeard = lastHeard[it]) }
    }

    /** Names of the chapters the page can show an opener for, by chapter id. */
    fun chapterNames(chapters: List<Chapter>, snapshot: JSONObject): Map<String, ChapterName> {
        val names = chapters.associate { it.name.id to it.name }.toMutableMap()
        // A long book's page of chapters may not hold the chapter being read: its place is still
        // known from the rows on the page, though its title is not.
        ReaderLibrary.objects(snapshot.optJSONArray("window_visible_chapters")).forEach { row ->
            val id = row.optString("chapter_id")
            if (id.isNotEmpty() && id !in names && row.has("source_index"))
                names[id] = ChapterName(id, "", row.optInt("source_index"))
        }
        return names
    }

    /** The chapter the listener is in: the line being heard, else the place saved in the book. */
    fun currentChapterId(snapshot: JSONObject, lines: List<Line>, lineId: String?): String? =
        lines.firstOrNull { it.id != null && it.id == lineId }?.chapterId
            ?: text(snapshot.optJSONObject("window_head")?.optJSONObject("playback_locator"), "chapter_id")
            ?: text(snapshot.optJSONObject("playback"), "logical_utterance_id")?.let { saved ->
                ReaderLibrary.objects(snapshot.optJSONArray("utterances"))
                    .firstOrNull { it.optString("logical_utterance_id") == saved }
                    ?.let { text(it, "chapter_id") }
            }

    /**
     * Minutes of prepared audio ahead of the listener, for the prompt of a long book: null when
     * more is ready beyond what the view measures, or while nothing is ready but work runs.
     */
    fun minutesAhead(ready: ReadyAudio): Double? =
        when (ready) {
            is ReadyAudio.Minutes -> if (ready.atLeast) null else ready.minutes.toDouble()
            ReadyAudio.UnderAMinute -> 0.5
            ReadyAudio.None -> 0.0
            ReadyAudio.Preparing -> null
        }

    /** The place saved in the book, or null when the story was never started. */
    fun savedLineId(snapshot: JSONObject): String? =
        text(snapshot.optJSONObject("playback"), "logical_utterance_id")

    /** The unbroken run of accepted recordings the player would play. */
    fun takes(playlist: JSONArray): List<Take> =
        ReaderLibrary.objects(playlist).map {
            Take(it.optString("logical_id"), it.optLong("sample_frames"), it.optInt("sample_rate"))
        }

    /** True when more is ready than the open part of a long book can measure. */
    fun moreReadyBeyond(snapshot: JSONObject, playlist: JSONArray): Boolean =
        WindowReader.isWindowView(snapshot) &&
            snapshot.optLong("contiguous_ready_utterances") > playlist.length()

    /** Every character's name by id, as the plumbing labels it. */
    fun names(snapshot: JSONObject): Map<String, String> {
        val characters = snapshot.optJSONObject("characters") ?: return emptyMap()
        return characters.keys().asSequence().filter { it != STORYTELLER && it != SOMEONE_ELSE }
            .associateWith { ReaderLibrary.characterLabel(snapshot, it, characters.getJSONObject(it)) }
    }

    /** The people the listener may see: those met so far, unless all were asked for. */
    fun people(
        snapshot: JSONObject,
        showAll: Boolean,
        lineId: String? = null,
        /** The characters some candidate is bound to; a character outside it is not listed. */
        bound: Set<String>? = null,
    ): List<Person> =
        ReaderLibrary.visibleCharacters(snapshot, showAll, lineId)
            .filter { (id, _) -> bound == null || id in bound }
            .map { (id, character) ->
                Person(id, ReaderLibrary.characterLabel(snapshot, id, character), text(character, "voice_id"))
            }

    /** The book's own offline voices, by id, under the name the listener sees. */
    fun voices(book: JSONObject): Map<String, String> =
        ReaderLibrary.objects(book.optJSONArray("voices")).associate { voice ->
            voice.getString("name") to voiceName(voice)
        }

    fun voiceName(voice: JSONObject): String =
        named(voice)?.name
            ?: voice.optString("label", Locale.forLanguageTag(voice.optString("language")).displayName)

    /** The name and measured traits the listener sees for a book's voice ([VoiceNames]). */
    fun named(voice: JSONObject): VoiceNames.Named? =
        VoiceNames.of(text(voice, "engine"), voice.optString("name"), text(voice, "label"))

    /** The storyteller's voice: the listener's choice, else the book's main voice. */
    fun storytellerVoiceId(book: JSONObject, snapshot: JSONObject): String? =
        text(snapshot.optJSONObject("characters")?.optJSONObject(STORYTELLER), "voice_id")
            ?: text(book, "voice")

    /** The voice a person speaks in now, as the earlier voice menu worked it out. */
    fun voiceIdOf(characterId: String, book: JSONObject, snapshot: JSONObject): String? =
        text(snapshot.optJSONObject("characters")?.optJSONObject(characterId), "voice_id")
            ?: if (characterId == STORYTELLER) text(book, "voice")
            else
                ReaderLibrary.objects(snapshot.optJSONArray("utterances"))
                    .firstOrNull { it.optString("logical_character_id") == characterId }
                    ?.let { text(it, "voice_id") }

    fun voiceChoices(book: JSONObject, selectedId: String?): List<VoiceChoice> =
        ReaderLibrary.objects(book.optJSONArray("voices")).mapIndexed { index, voice ->
            VoiceChoice(
                id = voice.getString("name"),
                name = voiceName(voice),
                engine = text(voice, "engine"),
                named = named(voice),
                number = index + 1,
                selected = voice.getString("name") == selectedId,
            )
        }

    fun import(status: JSONObject, now: Long = System.currentTimeMillis()): ImportFact? =
        if (!status.has("attempt_id")) null
        else
            ImportFact(
                attemptId = status.getString("attempt_id"),
                name = status.optString("name"),
                state = status.optString("state"),
                message = status.optString("message", "Starting local import"),
                phase = status.optString("phase"),
                mediaType = status.optString("media_type"),
                done = status.optLong("done"),
                total = status.optLong("total"),
                retryAvailable = status.optBoolean("retry_available"),
                count = count(status, now),
            )

    /**
     * The import step's own count, when it writes one: pages done while extracting, then the
     * chapter being worked on, from one. `count_started_done` is in units finished.
     */
    private fun count(status: JSONObject, now: Long): ProgressFact? {
        val unit =
            when (status.optString("count_unit")) {
                "page" -> CountUnit.Page
                "chapter" -> CountUnit.Chapter
                else -> return null
            }
        val done = status.optLong("count_done") - if (unit == CountUnit.Chapter) 1 else 0
        return ProgressFact(
            unit,
            done.coerceAtLeast(0),
            status.optLong("count_total"),
            status.optLong("count_started_at", now),
            status.optLong("count_started_done", done),
            now,
        )
    }

    /**
     * How far the open story's preparation has come, by chapter, while it runs: `count_index` is
     * the chapter being worked on, from one, among the `count_total` being prepared, counted as the
     * preparation notice counts them; `count_within` is the share of it already planned, if known.
     */
    fun preparation(status: JSONObject, bookId: String?, now: Long): Progress? {
        if (status.optString("state") != "preparing") return null
        if (bookId == null || status.optString("book_id", bookId) != bookId) return null
        val index = status.optLong("count_index")
        val total = status.optLong("count_total")
        if (index < 1 || total < 1) return null
        return Progress.of(
            ProgressFact(
                CountUnit.Chapter,
                index - 1,
                total,
                status.optLong("count_started_at", now),
                status.optLong("count_started_done", index - 1),
                now,
                within = status.optDouble("count_within", 0.0).takeUnless { it.isNaN() } ?: 0.0,
            )
        )
    }
}
