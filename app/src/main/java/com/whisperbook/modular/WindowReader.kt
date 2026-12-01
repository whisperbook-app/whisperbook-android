package com.whisperbook.modular

import org.json.JSONArray
import org.json.JSONObject

/** A bounded, private Android view. This is never a portable Conductor snapshot or CAS artifact. */
internal class WindowReader(private val host: NativeComposition) {
    class RevisionChanged : IllegalStateException("The library changed while loading this page. Try again.")
    class AnchorMissing : IllegalStateException("This playing passage is no longer current in the book.")

    fun read(initialHead: JSONObject, cursor: JSONObject? = null, collection: String = "utterances",
             chapterCursor: JSONObject? = null, auxiliaryCursor: JSONObject? = null,
             auxiliaryCollection: String? = null, anchorLogicalId: String? = null,
             continuityRows: List<JSONObject> = emptyList(),
             /** The reading page's window: lines kept above the listener's place, see [readingStart]. */
             lead: Int = 0, keptStart: Long? = null, keptCount: Int = 0): JSONObject {
        require(collection in setOf("utterances", "reading_blocks"))
        require(continuityRows.size <= 2)
        var head = initialHead
        repeat(3) { attempt ->
            if (continuityRows.isNotEmpty() && head.getLong("revision") != initialHead.getLong("revision")) throw RevisionChanged()
            fun currentOffset(value: JSONObject?, expectedCollection: String): Long? = value?.takeIf {
                it.optString("book_id") == head.getString("book_id") &&
                    it.optLong("revision", -1) == head.getLong("revision") && it.optString("collection") == expectedCollection
            }?.getLong("offset")
            val requestedOffset = (if (collection == "utterances") currentOffset(cursor, collection) else null)
                ?: head.optJSONObject("playback_locator")?.optLong("utterance_offset")
                    ?.let { readingStart(it, keptStart, keptCount, lead) } ?: 0
            val utterances = host.windowPage(head, "utterances", offset = if (anchorLogicalId == null) requestedOffset else 0, anchorLogicalId = anchorLogicalId)
            if (utterances.optString("reset_reason") == "anchor_missing") {
                if (attempt == 2) throw AnchorMissing()
                head = host.windowHead(head.getString("book_id"))
                return@repeat
            }
            val offset = if (anchorLogicalId == null || utterances.optBoolean("reset_required")) requestedOffset else {
                val resolved = utterances.getJSONObject("resolved_cursor")
                check(resolved.getString("book_id") == head.getString("book_id") && resolved.getLong("revision") == head.getLong("revision") &&
                    resolved.getString("collection") == "utterances" && resolved.isNull("chapter_id"))
                check(utterances.getJSONArray("items").optJSONObject(0)?.getJSONObject("utterance")?.getString("logical_utterance_id") == anchorLogicalId)
                resolved.getLong("offset")
            }
            val chapters = host.windowPage(head, "chapters", offset = currentOffset(chapterCursor, "chapters") ?: 0)
            val characters = if (auxiliaryCollection == "characters") {
                val ref = head.getJSONObject("cast_snapshot_ref")
                val page = CharacterSummaries.read(ref, host.objectFile(ref).bufferedReader(), auxiliaryCursor?.takeIf { it.has("cast_snapshot_ref") })
                if (page.getBoolean("reset_required")) CharacterSummaries.read(ref, host.objectFile(ref).bufferedReader())
                    .put("android_cursor_reset", true) else page
            } else null
            val corrections = if (auxiliaryCollection == "corrections")
                host.windowPage(head, "corrections", offset = currentOffset(auxiliaryCursor, "corrections") ?: 0) else null
            val blocks = if (collection == "reading_blocks") host.windowPage(head, "reading_blocks", offset = currentOffset(cursor, collection) ?: 0) else null
            val pages = listOfNotNull(utterances, chapters, corrections, blocks)
            if (pages.any { it.optBoolean("reset_required") || it.optLong("revision") != head.getLong("revision") }) {
                head = host.windowHead(head.getString("book_id"))
            } else try {
                return state(head, utterances, chapters, characters, corrections, null, blocks, offset)
                .put("window_collection", collection)
                .put("window_text_has_more", blocks?.getBoolean("has_more") ?: false)
                .put("window_text_offset", if (collection == "reading_blocks") currentOffset(cursor, collection) ?: 0 else 0)
                .put("window_text_next_cursor", blocks?.opt("next_cursor"))
                .put("window_chapters_next_cursor", chapters.opt("next_cursor"))
                .put("window_characters_next_cursor", characters?.opt("next_cursor"))
                .put("window_characters_reset", characters?.optBoolean("android_cursor_reset") == true)
                .put("window_corrections_next_cursor", corrections?.opt("next_cursor"))
                .put("window_continuity_rows", JSONArray(continuityRows))
                .put("window_visible_chapters", visibleChapterMetadata(head, JSONArray((continuityRows + ReaderLibrary.objects(utterances.getJSONArray("items")))
                    .distinctBy { it.getJSONObject("utterance").getString("logical_utterance_id") }), chapters,
                    currentOffset(chapterCursor, "chapters") ?: 0))
            } catch (_: RevisionChanged) { head = host.windowHead(head.getString("book_id")) }
        }
        throw RevisionChanged()
    }

    /** Retains only metadata for visible row chapters, never a growing collection of Script rows. */
    private fun visibleChapterMetadata(head: JSONObject, rows: JSONArray, page: JSONObject, pageOffset: Long): JSONArray {
        val wanted = ReaderLibrary.objects(rows).map { it.getJSONObject("utterance").getString("chapter_id") }.toSet().size
        if (wanted == 0) return JSONArray()
        val provided = chapterMetadata(ReaderLibrary.objects(page.getJSONArray("items")).asSequence(), rows)
        if (pageOffset == 0L && provided.length() == wanted) return provided
        val result = chapterMetadata(host.windowItems(head, "chapters"), rows)
        check(result.length() == wanted)
        return result
    }

    companion object {
        /** Lines the reading page keeps above the listener's place, so the text can scroll with the voice. */
        const val READING_LEAD = 12

        /**
         * Where the reading page's window of a long book starts (the owner, 2026-11-23: the line
         * being read sat at the top of the page and the page jumped with each line). The window
         * starts [lead] lines before the listener's place ([locator]) and stays where it is while
         * the voice moves through it ([keptStart], [keptCount] lines); it moves on only when the
         * voice nears its end, or leaves it. With no lead and nothing kept, it starts at the place,
         * as every other reader of the window has it.
         */
        fun readingStart(locator: Long, keptStart: Long?, keptCount: Int, lead: Int): Long {
            if (keptStart != null && keptCount > 0) {
                val tail = maxOf(4, keptCount / 4)
                if (locator >= keptStart && locator < keptStart + keptCount - tail) return keptStart
            }
            return maxOf(0L, locator - lead)
        }

        const val FEATURE = "conductor.script_windows.v1"
        const val ANCHOR_FEATURE = "conductor.utterance_anchor.v1"
        const val MAX_BYTES = 131072
        const val VIEW = "android.window_reader.v1"

        /** Count UTF-8 without allocating another copy of a potentially faulty native response. */
        fun requireWireBound(value: String) {
            var bytes = 0
            var index = 0
            while (index < value.length) {
                val c = value[index++]
                bytes += when {
                    c.code < 0x80 -> 1
                    c.code < 0x800 -> 2
                    c.isHighSurrogate() && index < value.length && value[index].isLowSurrogate() -> { index++; 4 }
                    else -> 3
                }
                check(bytes <= MAX_BYTES) { "The library returned an oversized bounded response. Update the app." }
            }
        }

        fun isWindowView(view: JSONObject) = view.optString("view_type") == VIEW

        internal fun chapterMetadata(chapters: Sequence<JSONObject>, rows: JSONArray): JSONArray {
            val wanted = ReaderLibrary.objects(rows).map { it.getJSONObject("utterance").getString("chapter_id") }.toSet()
            val result = JSONArray()
            var index = 0L
            var selectedGaps = 0L
            for (chapter in chapters) {
                if (chapter.getString("chapter_id") in wanted) result.put(JSONObject()
                    .put("chapter_id", chapter.getString("chapter_id")).put("selected", chapter.getBoolean("selected"))
                    .put("coverage", chapter.getJSONObject("coverage")).put("source_index", index).put("selected_gap_prefix", selectedGaps))
                if (chapter.getBoolean("selected") && !chapter.getJSONObject("coverage").getBoolean("complete")) selectedGaps++
                index++
                if (result.length() == wanted.size) break
            }
            return result
        }

        fun chapterIncluded(view: JSONObject, chapterId: String): Boolean =
            ReaderLibrary.objects(view.optJSONArray("window_visible_chapters")).firstOrNull { it.getString("chapter_id") == chapterId }?.getBoolean("selected") == true

        internal fun state(head: JSONObject, utterances: JSONObject, chapters: JSONObject,
                           characters: JSONObject?, corrections: JSONObject?, bindings: JSONObject?,
                           blocks: JSONObject?, offset: Long): JSONObject {
            val chapterRows = chapters.getJSONArray("items")
            val blockRows = ReaderLibrary.objects(blocks?.getJSONArray("items"))
            val reading = JSONObject().put("view_type", "android.window_reading.v1")
                .put("blocks", JSONArray(blockRows.map { it.getJSONObject("block") }))
                .put("chapters", JSONArray(ReaderLibrary.objects(chapterRows).map { row ->
                    JSONObject().put("chapter_id", row.getString("chapter_id")).put("title", row.getString("title"))
                        .put("block_ids", JSONArray(blockRows.filter { it.getString("chapter_id") == row.getString("chapter_id") }
                            .map { it.getJSONObject("block").getString("block_id") }))
                }))
            val result = JSONObject().put("view_type", VIEW).put("window_head", head)
                .put("revision", head.getLong("revision")).put("profile", head.getJSONObject("profile"))
                .put("playback", head.getJSONObject("playback")).put("reading_book", head.opt("reading_book"))
                .put("source_snapshot", head.opt("source_snapshot")).put("language", head.getString("language"))
                .put("cast_revision", head.getLong("cast_revision")).put("conditions", head.getJSONObject("conditions"))
                .put("contiguous_ready_utterances", head.getLong("contiguous_ready_utterances"))
                .put("window_chapters", chapterRows).put("window_rows", utterances.getJSONArray("items"))
                .put("window_visible_chapters", chapterMetadata(ReaderLibrary.objects(chapterRows).asSequence(), utterances.getJSONArray("items")))
                .put("window_offset", offset).put("window_next_cursor", utterances.opt("next_cursor"))
                .put("window_has_more", utterances.getBoolean("has_more"))
                .put("window_chapters_has_more", chapters.getBoolean("has_more"))
                .put("window_bindings", bindings?.getJSONArray("items") ?: JSONArray())
                .put("window_reading_rows", blocks?.getJSONArray("items") ?: JSONArray())
                .put("utterances", JSONArray(ReaderLibrary.objects(utterances.getJSONArray("items")).map { it.getJSONObject("utterance") }))
                .put("reading", reading).put("script_refs", JSONObject())
                .put("corrections", corrections?.getJSONArray("items") ?: JSONArray())
                .put("characters", JSONObject().apply {
                    ReaderLibrary.objects(characters?.getJSONArray("items")).forEach { row ->
                        put(row.getString("logical_character_id"), row.optJSONObject("character") ?: row)
                    }
                }).put("candidate_bindings", JSONObject().apply {
                    ReaderLibrary.objects(bindings?.getJSONArray("items")).forEach { put(it.getString("candidate_id"), it.getString("logical_character_id")) }
                })
            if (head.getString("chapter_selection_mode") == "explicit") result.put("chapter_selection",
                JSONArray(ReaderLibrary.objects(chapterRows).filter { it.getBoolean("selected") }.map { it.getString("chapter_id") }))
            return result
        }

        internal data class QueuePage(val entries: JSONArray, val continuity: JSONObject?, val reachedEnd: Boolean)

        fun playlist(bookId: String, view: JSONObject, requestedId: String?, continuityFromId: String?): JSONArray {
            val rows = ReaderLibrary.objects(view.getJSONArray("window_rows"))
            val target = requestedId ?: view.getJSONObject("playback").optString("logical_utterance_id")
            val at = rows.indexOfFirst { it.getJSONObject("utterance").getString("logical_utterance_id") == target }
            val result = JSONArray()
            if (at < 0) return result
            val priorRow = continuityFromId?.let { id -> (rows + ReaderLibrary.objects(view.optJSONArray("window_continuity_rows")))
                .firstOrNull { it.getJSONObject("utterance").getString("logical_utterance_id") == id } }
            val previous = priorRow ?: rows[at].takeIf { !chapterIncluded(view, it.getJSONObject("utterance").getString("chapter_id")) }
            if (continuityFromId != null && priorRow == null) {
                val playback = view.getJSONObject("playback")
                val locator = view.getJSONObject("window_head").optJSONObject("playback_locator")
                if (playback.optString("logical_utterance_id") != continuityFromId || locator == null) return result
                val first = rows[at]
                if (locator.getString("chapter_id") != first.getJSONObject("utterance").getString("chapter_id") ||
                    first.getLong("ordinal") != locator.getLong("ordinal") + 1) return result
            }
            val before = priorRow?.let { rows.indexOf(it) } ?: -1
            val start = if (before in 0 until at) before + 1 else at
            return scanQueue(bookId, view, start, previous, 64).entries
        }

        internal fun followingPage(bookId: String, view: JSONObject, previous: JSONObject, maximum: Int): QueuePage {
            val rows = ReaderLibrary.objects(view.getJSONArray("window_rows"))
            val id = previous.getJSONObject("utterance").getString("logical_utterance_id")
            val index = rows.indexOfFirst { it.getJSONObject("utterance").getString("logical_utterance_id") == id }
            return scanQueue(bookId, view, if (index < 0) 0 else index + 1, previous, maximum)
        }

        private fun scanQueue(bookId: String, view: JSONObject, start: Int, initial: JSONObject?, maximum: Int): QueuePage {
            val rows = ReaderLibrary.objects(view.getJSONArray("window_rows"))
            val chapters = ReaderLibrary.objects(view.getJSONArray("window_visible_chapters")).associateBy { it.getString("chapter_id") }
            val result = JSONArray()
            var previous = initial
            fun stopped() = QueuePage(result, previous, false)
            for (row in rows.drop(start)) {
                val u = row.getJSONObject("utterance")
                val chapter = chapters[u.getString("chapter_id")] ?: return stopped()
                if (!chapter.getBoolean("selected")) continue
                if (previous != null) {
                    val old = previous.getJSONObject("utterance")
                    if (old.getString("chapter_id") == u.getString("chapter_id")) {
                        if (row.getLong("ordinal") != previous.getLong("ordinal") + 1) return stopped()
                    } else {
                        val from = chapters[old.getString("chapter_id")] ?: return stopped()
                        if (chapter.getLong("source_index") <= from.getLong("source_index") || row.getLong("ordinal") != 0L ||
                            (from.getBoolean("selected") && !from.getJSONObject("coverage").getBoolean("complete")) ||
                            chapter.getLong("selected_gap_prefix") != from.getLong("selected_gap_prefix")) return stopped()
                    }
                }
                previous = row
                if (!u.optBoolean("included", true)) continue
                val sounding = view.getJSONObject("playback").takeIf { it.optString("logical_utterance_id") == u.getString("logical_utterance_id") }?.optJSONObject("active_take")
                val adopted = u.optJSONObject("adopted_take") ?: sounding ?: return stopped()
                if (adopted.optString("wanted_key") != u.optString("wanted_key") && sounding == null) return stopped()
                result.put(JSONObject().put("book_id", bookId).put("utterance_id", u.getString("script_utterance_id"))
                    .put("logical_id", u.getString("logical_utterance_id")).put("text", u.getString("text"))
                    .put("audio", adopted.getJSONObject("audio")).put("take", adopted.getJSONObject("take"))
                    .put("sample_rate", adopted.getInt("sample_rate")).put("sample_frames", adopted.getLong("sample_frames"))
                    // The row's effective Script, which plans the pause after the line.
                    .put("channels", adopted.optInt("channels", 1)).putOpt("script", row.optJSONObject("script")))
                if (result.length() >= maximum) return stopped()
            }
            return QueuePage(result, previous, true)
        }
    }
}
