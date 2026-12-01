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
                    .put("channels", adopted.optInt("channels", 1))
                    // The line's accepted Script, which plans the pause after it.
                    .putOpt(
                        "script",
                        snapshot.optJSONObject("script_refs")?.optJSONObject(u.optString("chapter_id")),
                    )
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

/**
 * The "not the same" answers, by (book id, cast_candidates sha256, description candidate id). They
 * live in the app, not the library: a reload keeps them, a new analysis of the book asks again.
 */
internal class SamePersonDeclines(
    private val read: () -> Set<String>,
    private val write: (Set<String>) -> Unit,
) {
    private fun key(book: String, castSha: String, description: String) =
        JSONArray(listOf(book, castSha, description)).toString()

    fun declined(book: String, castSha: String, description: String): Boolean =
        key(book, castSha, description) in read()

    fun decline(book: String, castSha: String, description: String) =
        write(read() + key(book, castSha, description))
}

/**
 * The described people the listener confirmed onto a named one, by (book id, cast_candidates
 * sha256, description candidate id), with the logical id the description had before: "Not the same
 * person" binds it back to that character. Kept in the app, like [SamePersonDeclines].
 */
internal class SamePersonConfirmed(
    private val read: () -> Set<String>,
    private val write: (Set<String>) -> Unit,
) {
    private fun entry(book: String, castSha: String, description: String, own: String) =
        JSONArray(listOf(book, castSha, description, own)).toString()

    private fun parsed(book: String, castSha: String): List<Pair<String, String>> =
        read().mapNotNull {
            runCatching {
                    val a = JSONArray(it)
                    if (a.getString(0) == book && a.getString(1) == castSha)
                        a.getString(2) to a.getString(3)
                    else null
                }
                .getOrNull()
        }

    /** Each confirmed description (candidate id) with the logical id it had before. */
    fun confirmed(book: String, castSha: String): Map<String, String> =
        parsed(book, castSha).toMap()

    fun confirm(book: String, castSha: String, description: String, own: String) =
        write(
            read().filterNot { stored(it, book, castSha, description) }.toSet() +
                entry(book, castSha, description, own)
        )

    fun forget(book: String, castSha: String, description: String) =
        write(read().filterNot { stored(it, book, castSha, description) }.toSet())

    private fun stored(raw: String, book: String, castSha: String, description: String) =
        runCatching {
                val a = JSONArray(raw)
                a.getString(0) == book && a.getString(1) == castSha && a.getString(2) == description
            }
            .getOrDefault(false)
}

/** "Same person as Mr. Losberne?": which described person is asked about, and what yes sends. */
internal object SamePerson {
    /** [description] is probably [named] (candidate ids); [namedName] is how the listener knows them. */
    data class Ask(val description: String, val named: String, val namedName: String)

    /**
     * A candidate's binding as the Conductor holds it: the character, and the id and
     * cast_candidates under which it was accepted. A later chapter's character is accepted under a
     * reconciled proposal (NativeComposition.acceptCharacterProposals), whose candidate id can
     * differ from the book's own (`reconciled` there); the Conductor requires the binding's id in
     * the proposal it is sent over (authority_windows.rs accept_cast).
     */
    class Bound(val logical: String, val candidateId: String, val castCandidates: JSONObject)

    /** A described person confirmed onto the row it sits on: "Also speaks as [label]". */
    data class Also(val description: String, val label: String)

    /** What the People page reads: the suggestions not yet answered, and the book's bindings. */
    class Facts(
        val suggestions: List<Suggestion>,
        /** By the candidate id the book and its attributions use. */
        val bound: Map<String, Bound>,
        val labels: Map<String, String>,
        /** The characters the read saw that no candidate is bound to; see [orphans]. */
        val orphans: Set<String> = emptySet(),
    ) {
        val bindings: Map<String, String> = bound.mapValues { it.value.logical }
    }

    /**
     * Re-keys [raw] (by the id each binding was accepted under) by the book's own candidate ids,
     * so a description the attributions name finds its binding. A binding accepted under another
     * proposal than the book's is matched to the book's candidate with the same evidence, as the
     * acceptance did; one that matches nothing keeps its own id.
     */
    fun resolve(
        raw: Map<String, Bound>,
        bookCandidates: JSONObject,
        bookSha: String,
        proposal: (JSONObject) -> JSONObject?,
    ): Map<String, Bound> {
        val own = ReaderLibrary.objects(bookCandidates.optJSONArray("candidates"))
        val byEvidence =
            own.associateBy { NativeComposition.canonical(it.optJSONArray("evidence")) }
        val out = linkedMapOf<String, Bound>()
        val pending = mutableListOf<Pair<String, Bound>>()
        for ((id, b) in raw)
            if (b.castCandidates.optString("sha256") == bookSha) out[id] = b
            else pending.add(id to b)
        for ((id, b) in pending) {
            val reconciled =
                runCatching {
                        proposal(b.castCandidates)?.let { doc ->
                            ReaderLibrary.objects(doc.optJSONArray("candidates"))
                                .firstOrNull { it.getString("candidate_id") == b.candidateId }
                        }
                    }
                    .getOrNull()
            val owner =
                reconciled?.let { byEvidence[NativeComposition.canonical(it.optJSONArray("evidence"))] }
                    ?.getString("candidate_id")
            out.putIfAbsent(owner ?: id, b)
        }
        return out
    }

    /**
     * Yes, for the book's candidate ids [description] and [named]: the one `accept_cast` that binds
     * the description's own binding to the named character's logical id.
     */
    fun confirm(
        send: (kind: String, payload: JSONObject) -> Unit,
        revision: () -> Long,
        bound: Map<String, Bound>,
        description: String,
        named: String,
    ) {
        val d = bound[description] ?: error("This character is not accepted yet.")
        val n = bound[named] ?: error("This character is not accepted yet.")
        rebind(send, revision, d.castCandidates, d.candidateId, n.logical)
    }

    /**
     * The questions to show, by the logical id of the described person's row. Only a description
     * and a named character that are both accepted, and not yet one character, are asked about,
     * and only when the listener has [met] the named one (a name not yet heard is not given away).
     */
    fun asks(
        suggestions: List<Suggestion>,
        bindings: Map<String, String>,
        labels: Map<String, String>,
        met: (logicalId: String) -> Boolean = { true },
        wanted: (description: String) -> Boolean,
    ): Map<String, Ask> {
        val out = linkedMapOf<String, Ask>()
        for (s in suggestions) {
            val row = bindings[s.description] ?: continue
            val named = bindings[s.named] ?: continue
            if (row == named || !met(named) || !wanted(s.description)) continue
            out.putIfAbsent(
                row,
                Ask(s.description, s.named, labels[s.named]?.takeIf { it.isNotBlank() } ?: continue),
            )
        }
        return out
    }

    /**
     * The characters the read saw that no candidate is bound to any more (the description after a
     * confirm): they are not listed. Only what the read saw can be hidden, so a character accepted
     * since is never taken for one. Empty when no bindings were read.
     */
    fun orphans(characterIds: Collection<String>, bindings: Map<String, String>): Set<String> {
        val bound = bindings.values.toSet()
        if (bound.isEmpty()) return emptySet()
        return characterIds.filter { it !in bound && it != "narrator" && it != "unknown" }.toSet()
    }

    /**
     * The confirmed descriptions still on a named character's row, by that row's logical id: a
     * confirmed description is merged while another candidate is bound to the same character.
     */
    fun alsoSpeaksAs(
        confirmed: Set<String>,
        bindings: Map<String, String>,
        labels: Map<String, String>,
    ): Map<String, List<Also>> {
        val out = linkedMapOf<String, MutableList<Also>>()
        for (d in confirmed) {
            val row = bindings[d] ?: continue
            if (bindings.any { (id, logical) -> id != d && logical == row })
                out.getOrPut(row) { mutableListOf() }
                    .add(Also(d, labels[d]?.takeIf { it.isNotBlank() } ?: continue))
        }
        return out
    }

    /** Runs [block], again after an `IllegalStateException` (a lost revision race), [times] in all. */
    fun <T> retrying(times: Int, pause: (attempt: Int) -> Unit = {}, block: () -> T): T {
        repeat(times - 1) { attempt ->
            try {
                return block()
            } catch (_: IllegalStateException) {
                pause(attempt)
            }
        }
        return block()
    }

    /**
     * Yes: one `accept_cast` binding only [description] to [namedLogicalId], over the same
     * [castCandidates] the description is bound under, without `confirmed_merge` (a window book
     * refuses it). Every line of the description then follows the named character.
     */
    fun rebind(
        send: (kind: String, payload: JSONObject) -> Unit,
        revision: () -> Long,
        castCandidates: JSONObject,
        description: String,
        namedLogicalId: String,
    ) =
        send(
            "accept_cast",
            JSONObject()
                .put("proposal", castCandidates)
                .put("base_revision", revision())
                .put(
                    "characters",
                    JSONArray()
                        .put(
                            JSONObject()
                                .put("candidate_id", description)
                                .put("logical_character_id", namedLogicalId)
                                // No aliases: they attach to the named character's own list
                                // (authority_windows.rs accept_cast), and "the doctor" is no name of
                                // Mr. Losberne's.
                                .put("aliases", JSONArray())
                        ),
                ),
        )

    /** The ranker's lines of one chapter: its candidate, and the alternatives it offered. */
    fun decisions(attribution: JSONObject): List<Decision> =
        ReaderLibrary.objects(attribution.optJSONArray("decisions")).map { d ->
            Decision(
                candidateId =
                    d.optString("candidate_id")
                        .takeIf { d.optString("speaker_kind") == "candidate" && it.isNotEmpty() },
                alternatives =
                    ReaderLibrary.objects(d.optJSONArray("alternatives")).map {
                        it.getString("candidate_id") to
                            if (it.isNull("confidence")) null else it.getDouble("confidence")
                    },
            )
        }

    /**
     * The suggestions over every chapter the book has attributed (the saved [book]'s chapter plans,
     * each holding its attribution's reference), and the first label of each candidate. [read]
     * resolves an artifact reference to its JSON.
     */
    fun facts(
        book: JSONObject,
        read: (JSONObject) -> JSONObject,
        bound: Map<String, Bound>,
        /** The characters the snapshot the bindings were read with holds. */
        seen: Collection<String> = emptyList(),
    ): Facts {
        val candidates = read(book.getJSONObject("candidates"))
        val list = ReaderLibrary.objects(candidates.optJSONArray("candidates"))
        val labels =
            list.associate {
                it.getString("candidate_id") to (it.optJSONArray("labels")?.optString(0).orEmpty())
            }
        val sets = linkedMapOf<String, JSONObject>()
        for (c in list)
            for (e in ReaderLibrary.objects(c.optJSONArray("evidence"))) {
                val ref = e.getJSONObject("mentions")
                val sha = ref.getString("sha256")
                if (sha !in sets) runCatching { read(ref) }.onSuccess { sets[sha] = it }
            }
        val descriptions = descriptionIds(candidates, sets)
        val decisions =
            ReaderLibrary.objects(book.optJSONArray("chapter_plans")).flatMap { plan ->
                val ref = plan.optJSONObject("attribution") ?: return@flatMap emptyList()
                decisions(read(ref))
            }
        return Facts(
            suggestions(decisions, descriptions, labels.keys - descriptions),
            bound,
            labels,
            orphans(seen, bound.mapValues { it.value.logical }),
        )
    }
}
