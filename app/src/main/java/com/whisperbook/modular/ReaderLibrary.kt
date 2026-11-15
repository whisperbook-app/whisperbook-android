package com.whisperbook.modular

import org.json.JSONArray
import org.json.JSONObject

/** Host presentation of public Conductor state; never infers or changes accepted state. */
internal object ReaderLibrary {
    fun objects(array: JSONArray?): List<JSONObject> =
        if (array == null) emptyList() else (0 until array.length()).map { array.getJSONObject(it) }

    /** A queue starts at the requested/saved passage and ends at the first audio gap. */
    fun playlist(
        bookId: String,
        snapshot: JSONObject,
        requestedId: String? = null,
        continuityFromId: String? = null,
    ): JSONArray {
        if (WindowReader.isWindowView(snapshot))
            return WindowReader.playlist(bookId, snapshot, requestedId, continuityFromId)
        val ordered = objects(snapshot.optJSONArray("utterances"))
        val target =
            requestedId ?: snapshot.optJSONObject("playback")?.optString("logical_utterance_id")
        val start =
            ordered.indexOfFirst { it.optString("logical_utterance_id") == target }.coerceAtLeast(0)
        val result = JSONArray()
        val chapters =
            objects(snapshot.optJSONObject("reading")?.optJSONArray("chapters")).map {
                it.getString("chapter_id")
            }
        val selectedChapters = snapshot.optJSONArray("chapter_selection")
        val selectedIds =
            selectedChapters?.let { values ->
                (0 until values.length()).map { values.getString(it) }.toSet()
            }
        val scripted =
            snapshot.optJSONObject("script_refs")?.keys()?.asSequence()?.toSet() ?: emptySet()
        fun chapterIncluded(id: String) =
            selectedChapters == null ||
                (0 until selectedChapters.length()).any { selectedChapters.getString(it) == id }
        val playbackId = snapshot.optJSONObject("playback")?.optString("logical_utterance_id")
        if (
            requestedId == null &&
                (playbackId.isNullOrEmpty() || playbackId == "null") &&
                chapters.any {
                    chapterIncluded(it) && snapshot.optJSONObject("script_refs")?.has(it) != true
                }
        )
            return result
        var previousChapter =
            (ordered.firstOrNull { it.optString("logical_utterance_id") == continuityFromId }
                    ?: ordered.getOrNull(start))
                ?.optString("chapter_id")
                ?.let { chapters.indexOf(it) } ?: -1
        for (u in ordered.drop(start)) {
            if (!u.optBoolean("included", true)) continue
            val chapter = chapters.indexOf(u.optString("chapter_id"))
            if (
                ChapterOrder.crossesUnprepared(
                    chapters,
                    scripted,
                    selectedIds,
                    previousChapter,
                    chapter,
                )
            )
                break
            previousChapter = chapter
            val sounding =
                snapshot
                    .optJSONObject("playback")
                    ?.takeIf {
                        it.optString("logical_utterance_id") == u.optString("logical_utterance_id")
                    }
                    ?.optJSONObject("active_take")
            val adopted = u.optJSONObject("adopted_take") ?: sounding ?: break
            if (adopted.optString("wanted_key") != u.optString("wanted_key") && sounding == null)
                break
            result.put(
                JSONObject()
                    .put("book_id", bookId)
                    .put("utterance_id", u.getString("script_utterance_id"))
                    .put("logical_id", u.getString("logical_utterance_id"))
                    .put("text", u.getString("text"))
                    .put("audio", adopted.getJSONObject("audio"))
                    .put("take", adopted.getJSONObject("take"))
                    .put("sample_rate", adopted.getInt("sample_rate"))
                    .put("sample_frames", adopted.getLong("sample_frames"))
            )
        }
        return result
    }

    fun readingPassages(book: JSONObject, snapshot: JSONObject): JSONArray {
        fun shallow(value: JSONObject) = JSONObject().apply {
            value.keys().forEach { key -> put(key, value.get(key)) }
        }
        if (WindowReader.isWindowView(snapshot) && snapshot.optString("window_collection") != "reading_blocks" && snapshot.getJSONArray("utterances").length() > 0)
            return JSONArray(objects(snapshot.getJSONArray("utterances")).map {
                shallow(it).put("utterance_id", it.getString("script_utterance_id"))
            })
        if (WindowReader.isWindowView(snapshot)) return JSONArray(objects(snapshot.getJSONArray("window_reading_rows")).map { row ->
            shallow(row.getJSONObject("block")).put("chapter_id", row.getString("chapter_id"))
                .put("analysis_pending", true).put("range", JSONObject().put("start", 0)
                    .put("end", row.getJSONObject("block").getString("text").toByteArray().size))
        })
        val accepted =
            objects(snapshot.optJSONArray("utterances")).groupBy { it.getString("block_id") }
        val reading = snapshot.optJSONObject("reading") ?: book.getJSONObject("reading")
        val chapterFor =
            objects(reading.getJSONArray("chapters"))
                .flatMap { chapter ->
                    val ids = chapter.getJSONArray("block_ids")
                    (0 until ids.length()).map {
                        ids.getString(it) to chapter.getString("chapter_id")
                    }
                }
                .toMap()
        return JSONArray(
            objects(reading.getJSONArray("blocks")).flatMap { block ->
                accepted[block.getString("block_id")]?.map {
                    shallow(it)
                        .put("utterance_id", it.getString("script_utterance_id"))
                }
                    ?: listOf(
                        shallow(block)
                            .put("chapter_id", chapterFor[block.getString("block_id")])
                            .put(
                                "analysis_pending",
                                chapterFor[block.getString("block_id")]?.let {
                                    snapshot.optJSONObject("script_refs")?.has(it) != true
                                } ?: false,
                            )
                            .put(
                                "range",
                                JSONObject()
                                    .put("start", 0)
                                    .put("end", block.getString("text").toByteArray().size),
                            )
                    )
            }
        )
    }

    /** Only names already heard or at/before the requested listening passage are disclosed. */
    fun visibleCharacters(
        snapshot: JSONObject,
        showAll: Boolean,
        requestedId: String? = null,
    ): List<Pair<String, JSONObject>> {
        val ordered = objects(snapshot.optJSONArray("utterances"))
        val current =
            requestedId ?: snapshot.optJSONObject("playback")?.optString("logical_utterance_id")
        val through = ordered.indexOfFirst { it.optString("logical_utterance_id") == current }
        val visible =
            ordered
                .filterIndexed { i, u -> i <= through || u.optBoolean("heard_complete") }
                .map { it.optString("logical_character_id") }
                .toSet()
        val characters = snapshot.optJSONObject("characters") ?: JSONObject()
        return characters
            .keys()
            .asSequence()
            .filter { it !in setOf("narrator", "unknown") }
            .filter { showAll || it in visible }
            .map { it to characters.getJSONObject(it) }
            .toList()
    }

    fun characterLabel(snapshot: JSONObject, id: String, character: JSONObject): String {
        val name = character.optJSONArray("aliases")?.optString(0, id) ?: id
        val characters = snapshot.optJSONObject("characters") ?: JSONObject()
        val duplicate =
            characters.keys().asSequence().count {
                characters.getJSONObject(it).optJSONArray("aliases")?.optString(0, it) == name
            } > 1
        if (!duplicate) return name
        val chapterId =
            objects(snapshot.optJSONArray("utterances"))
                .firstOrNull { it.optString("logical_character_id") == id }
                ?.optString("chapter_id")
        val title =
            objects(snapshot.optJSONObject("reading")?.optJSONArray("chapters"))
                .firstOrNull { it.optString("chapter_id") == chapterId }
                ?.optString("title") ?: "separate proposal"
        return "$name · $title · ${id.takeLast(6)}"
    }

    data class CharacterProposal(
        val candidateId: String,
        val label: String,
        val chapter: String,
        val evidence: String,
    )

    fun characterProposals(
        host: NativeComposition,
        book: JSONObject,
        snapshot: JSONObject,
        requestedId: String?,
        showAll: Boolean,
    ): List<CharacterProposal> {
        if (WindowReader.isWindowView(snapshot)) {
            val utterances = objects(snapshot.optJSONArray("utterances"))
            val wanted = requestedId ?: snapshot.getJSONObject("playback").optString("logical_utterance_id")
            val through = utterances.indexOfFirst { it.optString("logical_utterance_id") == wanted }
            val visible = utterances.filterIndexed { index, u -> showAll || index <= through || u.optBoolean("heard_complete") }
                .map { it.getString("logical_utterance_id") }.toSet()
            val used = linkedMapOf<String, JSONObject>()
            for (row in objects(snapshot.getJSONArray("window_rows"))) {
                val u = row.getJSONObject("utterance")
                if (u.getString("logical_utterance_id") !in visible) continue
                val planned = WindowPlanningInputs.scriptUtterance(host.objectFile(row.getJSONObject("script")).bufferedReader(), u.getString("script_utterance_id")) ?: continue
                if (planned.optString("speaker_kind") == "candidate") used.putIfAbsent(planned.getString("candidate_id"), u)
            }
            if (used.isEmpty()) return emptyList()
            for (binding in host.windowItems(snapshot.getJSONObject("window_head"), "candidate_bindings")) used.remove(binding.getString("candidate_id"))
            return WindowPlanningInputs.candidateLabels(host.objectFile(book.getJSONObject("candidates")).bufferedReader(), used.keys).map { candidate ->
                val u = used.getValue(candidate.candidateId)
                val title = objects(snapshot.getJSONArray("window_chapters")).firstOrNull { it.getString("chapter_id") == u.getString("chapter_id") }?.getString("title")
                    ?: u.getString("chapter_id")
                CharacterProposal(candidate.candidateId, candidate.labels.firstOrNull() ?: candidate.candidateId, title,
                    u.getString("text").take(160).let { if (it.lastOrNull()?.isHighSurrogate() == true) it.dropLast(1) else it })
            }
        }
        val reading = snapshot.optJSONObject("reading") ?: book.getJSONObject("reading")
        val blocks = objects(reading.getJSONArray("blocks"))
        val order =
            blocks.mapIndexed { index, block -> block.getString("block_id") to index }.toMap()
        val utterances = objects(snapshot.optJSONArray("utterances"))
        val requested =
            requestedId ?: snapshot.optJSONObject("playback")?.optString("logical_utterance_id")
        val current = utterances.firstOrNull { it.optString("logical_utterance_id") == requested }
        val through = current?.optString("block_id")?.let { order[it] } ?: -1
        val heard =
            utterances
                .filter { it.optBoolean("heard_complete") }
                .map { it.optString("block_id") }
                .toSet()
        val bindings = snapshot.optJSONObject("candidate_bindings") ?: JSONObject()
        val characters = snapshot.optJSONObject("characters") ?: JSONObject()
        return objects(host.artifact(book.getJSONObject("candidates")).getJSONArray("candidates"))
            .mapNotNull candidate@{ candidate ->
                val id = candidate.getString("candidate_id")
                if (bindings.has(id) || characters.has("character-$id")) return@candidate null
                val evidence =
                    objects(candidate.getJSONArray("evidence"))
                        .mapNotNull citation@{ citation ->
                            val mentions = host.artifact(citation.getJSONObject("mentions"))
                            val mention =
                                objects(mentions.getJSONArray("mentions")).firstOrNull {
                                    it.getString("mention_id") == citation.getString("mention_id")
                                } ?: return@citation null
                            val blockId = mention.getString("block_id")
                            val index = order[blockId] ?: return@citation null
                            val visible =
                                showAll ||
                                    blockId in heard ||
                                    index < through ||
                                    (index == through &&
                                        mention.getJSONObject("range").getLong("start") <=
                                            (current?.optJSONObject("range")?.optLong("end") ?: 0))
                            if (!visible) return@citation null
                            val title =
                                objects(reading.getJSONArray("chapters"))
                                    .firstOrNull {
                                        it.getString("chapter_id") ==
                                            mentions.getString("chapter_id")
                                    }
                                    ?.optString("title") ?: mentions.getString("chapter_id")
                            val bytes = blocks[index].getString("text").toByteArray(Charsets.UTF_8)
                            val mentionRange = mention.getJSONObject("range")
                            val end =
                                (if (!showAll && index == through)
                                        current?.optJSONObject("range")?.optLong("end")
                                            ?: mentionRange.getLong("end")
                                    else mentionRange.getLong("end"))
                                    .toInt()
                                    .coerceIn(0, bytes.size)
                            val excerpt =
                                String(bytes, 0, end, Charsets.UTF_8).takeLast(160).let {
                                    if (it.isNotEmpty() && it.first().isLowSurrogate()) it.drop(1)
                                    else it
                                }
                            Triple(index, title, excerpt)
                        }
                        .minByOrNull { it.first } ?: return@candidate null
                CharacterProposal(
                    id,
                    candidate.getJSONArray("labels").getString(0),
                    evidence.second,
                    evidence.third,
                )
            }
    }

    fun playbackStart(
        playlist: JSONArray,
        snapshot: JSONObject,
        explicitIndex: Int? = null,
    ): Pair<Int, Long> {
        require(playlist.length() > 0)
        val selected = (explicitIndex ?: 0).coerceIn(0, playlist.length() - 1)
        val entry = playlist.getJSONObject(selected)
        val playback = snapshot.optJSONObject("playback")
        val frame =
            if (
                explicitIndex == null &&
                    playback?.optString("logical_utterance_id") == entry.getString("logical_id")
            )
                playback.optLong("sample_frame")
            else 0
        return selected to
            (frame.coerceIn(0, entry.getLong("sample_frames")) * 1000 / entry.getInt("sample_rate"))
    }

    /** Invert exact source-map endpoints into the immutable extracted source byte coordinates. */
    fun anchor(
        host: NativeComposition,
        book: JSONObject,
        snapshot: JSONObject,
        passage: JSONObject,
    ): JSONObject {
        val reading = snapshot.optJSONObject("reading") ?: book.getJSONObject("reading")
        val blockId = passage.getString("block_id")
        val range = passage.getJSONObject("range")
        val provenance =
            if (reading.has("source_map")) reading
            else {
                val ref = snapshot.optJSONObject("reading_book") ?: book.getJSONObject("reading_ref")
                ReadingViews.select(host.objectFile(ref).bufferedReader(), "source_map", "block_id", setOf(blockId))
            }
        val maps =
            objects(provenance.getJSONArray("source_map")).filter {
                it.getString("block_id") == blockId
            }
        val raw = ReadingViews.select(
            host.objectFile(provenance.getJSONObject("raw_book")).bufferedReader(),
            "blocks", "block_id", maps.map { it.getString("raw_block_id") }.toSet(),
        )
        val sourceBytes = host.objectFile(raw.getJSONObject("source_text")).readBytes()
        val rawBlocks = objects(raw.getJSONArray("blocks")).associateBy { it.getString("block_id") }
        fun endpoint(offset: Long, ending: Boolean): Long {
            val exact =
                maps
                    .filter {
                        val r = it.getJSONObject("reading_range")
                        offset >= r.getLong("start") && offset <= r.getLong("end")
                    }
                    .sortedBy { it.getJSONObject("reading_range").getLong("start") }
            val m =
                (if (ending) exact.firstOrNull() else exact.lastOrNull())
                    ?: error(
                        "This edited span has no exact original source boundary. Undo its earlier text correction before editing it again."
                    )
            val rawBlock =
                rawBlocks[m.getString("raw_block_id")] ?: error("Original source block is missing.")
            return rawBlock.getJSONObject("source_range").getLong("start") +
                m.getJSONObject("raw_range").getLong("start") +
                offset - m.getJSONObject("reading_range").getLong("start")
        }
        val start = endpoint(range.getLong("start"), false).toInt()
        val end = endpoint(range.getLong("end"), true).toInt()
        check(start in 0..sourceBytes.size && end in start..sourceBytes.size) {
            "The original source range is unavailable."
        }
        var prefixStart = (start - 96).coerceAtLeast(0)
        while (prefixStart < start && (sourceBytes[prefixStart].toInt() and 0xc0) == 0x80) prefixStart++
        var suffixEnd = (end + 96).coerceAtMost(sourceBytes.size)
        while (suffixEnd > end && suffixEnd < sourceBytes.size && (sourceBytes[suffixEnd].toInt() and 0xc0) == 0x80) suffixEnd--
        val before =
            String(sourceBytes, prefixStart, start - prefixStart, Charsets.UTF_8)
                .codePoints()
                .toArray()
                .takeLast(24)
                .toIntArray()
        val after =
            String(sourceBytes, end, suffixEnd - end, Charsets.UTF_8)
                .codePoints()
                .toArray()
                .take(24)
                .toIntArray()
        return JSONObject()
            .put("source_snapshot", book.getJSONObject("source"))
            .put("range", JSONObject().put("start", start).put("end", end))
            .put("quote", String(sourceBytes, start, end - start, Charsets.UTF_8))
            .put("prefix", String(before, 0, before.size))
            .put("suffix", String(after, 0, after.size))
    }
}
