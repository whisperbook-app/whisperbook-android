package com.whisperbook.modular

import com.whisperbook.modular.ListeningSession.ChapterLength
import com.whisperbook.modular.ListeningSession.Offer
import com.whisperbook.modular.ListeningSession.Policy
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * Android glue for [ListeningSession]: a book's chapter lengths from its reading view, the
 * Conductor's chapter selection, and the offer of the next set, kept in a small private file the
 * reader reads. The Conductor remains the authority for which chapters are selected.
 */
internal object SessionPlanner {
    const val FEATURE = "conductor.chapter_selection.v1"

    /**
     * The policy: [Policy]'s defaults. A debug build may read shorter sessions from
     * `library/debug-listening-session.json`, so the prompt can be checked on an emulator without
     * an hour of audio; a release build never reads it.
     */
    fun policy(host: NativeComposition): Policy {
        val defaults = Policy()
        if (!BuildConfig.DEBUG) return defaults
        val file = File(host.home, "debug-listening-session.json")
        if (!file.isFile) return defaults
        return runCatching {
                val value = JSONObject(file.readText())
                Policy(
                    wordsPerMinute = value.optInt("words_per_minute", defaults.wordsPerMinute),
                    longBookMinutes = value.optInt("long_book_minutes", defaults.longBookMinutes),
                    sessionMinutes = value.optInt("session_minutes", defaults.sessionMinutes),
                    nearEndMinutes = value.optInt("near_end_minutes", defaults.nearEndMinutes),
                )
            }
            .getOrDefault(defaults)
    }

    /** Each chapter's spoken words, in reading order, from the book's private reading view. */
    fun chapterLengths(reading: JSONObject?): List<ChapterLength> {
        val words = HashMap<String, Long>()
        ReaderLibrary.objects(reading?.optJSONArray("blocks")).forEach {
            words[it.optString("block_id")] = ListeningSession.words(it.optString("text"))
        }
        return ReaderLibrary.objects(reading?.optJSONArray("chapters")).map { chapter ->
            val ids = chapter.optJSONArray("block_ids")
            ChapterLength(
                chapter.getString("chapter_id"),
                (0 until (ids?.length() ?: 0)).sumOf { words[ids!!.getString(it)] ?: 0L },
            )
        }
    }

    fun order(book: JSONObject): List<String> =
        ReaderLibrary.objects(book.optJSONObject("reading")?.optJSONArray("chapters")).map {
            it.getString("chapter_id")
        }

    /** The chosen chapters and where the listener is, as the Conductor holds them. */
    class Selection(val selected: Set<String>?, val currentChapterId: String?)

    /** One pass over the chapter rows of a long book; null selection when every chapter is read. */
    fun selection(host: NativeComposition, bookId: String): Selection {
        val head = host.windowHeadOrNull(bookId)
        if (head != null) {
            val current =
                (head.optJSONObject("playback_locator") ?: head.optJSONObject("planning_locator"))
                    ?.optString("chapter_id")
                    ?.takeIf { it.isNotEmpty() }
            if (head.optString("chapter_selection_mode") != "explicit") return Selection(null, current)
            repeat(3) {
                try {
                    val selected =
                        host.windowItems(host.windowHead(bookId), "chapters")
                            .filter { it.getBoolean("selected") }
                            .map { it.getString("chapter_id") }
                            .toSet()
                    return Selection(selected, current)
                } catch (_: WindowReader.RevisionChanged) {}
            }
            throw WindowReader.RevisionChanged()
        }
        val snapshot = host.observeForUi(bookId).getJSONObject("snapshot")
        val selection = snapshot.optJSONArray("chapter_selection")
        val current =
            ReaderLibrary.objects(snapshot.optJSONArray("utterances"))
                .firstOrNull {
                    it.optString("logical_utterance_id") ==
                        snapshot.optJSONObject("playback")?.optString("logical_utterance_id")
                }
                ?.optString("chapter_id")
        return Selection(selection?.let { (0 until it.length()).map { i -> it.getString(i) }.toSet() }, current)
    }

    /** Selects exactly [chapterIds] through the Conductor's own chapter selection. */
    fun select(host: NativeComposition, bookId: String, chapterIds: List<String>) {
        host.commandForUi(
            bookId,
            "set_chapter_selection",
            JSONObject().put("chapter_ids", JSONArray(chapterIds)),
        )
    }

    /**
     * A long book that has no listening session yet gets one: about an hour of chapters from the
     * listener's place, selected through the Conductor and recorded in the book's metadata so it is
     * applied once; after that the listener's own choices in Contents are kept. Returns the
     * chapters selected, or null when nothing changed.
     */
    fun applyDefault(host: NativeComposition, book: JSONObject): List<String>? {
        if (book.has("listening_session") || !host.supportsFeature(FEATURE)) return null
        val bookId = book.getString("id")
        val selection = selection(host, bookId)
        val chosen =
            if (selection.selected != null) null
            else ListeningSession.defaultSelection(chapterLengths(book.optJSONObject("reading")), selection.currentChapterId, policy(host))
        if (chosen != null) select(host, bookId, chosen)
        book.put("listening_session", record(chosen, selection.selected != null))
        return chosen
    }

    /** What the metadata keeps: when the default was decided, and what it selected. */
    fun record(chosen: List<String>?, listenerChose: Boolean = false): JSONObject =
        JSONObject()
            .put("decided_at", System.currentTimeMillis())
            .put("default_chapter_ids", chosen?.let { JSONArray(it) } ?: JSONObject.NULL)
            .put("kept_listener_selection", listenerChose)

    private fun offerFile(host: NativeComposition, bookId: String): File {
        require(bookId.matches(Regex("[A-Za-z0-9_-]+")))
        return File(File(host.home, "sessions").apply { mkdirs() }, "$bookId.json")
    }

    /**
     * Writes the next set the reader may offer, once the chosen chapters are prepared. A book that
     * is not long, or has no selection, gets no offer.
     */
    fun writeOffer(host: NativeComposition, book: JSONObject): Offer? {
        val bookId = book.getString("id")
        val file = offerFile(host, bookId)
        val lengths = chapterLengths(book.optJSONObject("reading"))
        val policy = policy(host)
        val selection = selection(host, bookId)
        val offer =
            selection.selected
                ?.takeIf { ListeningSession.isLong(lengths, policy) }
                ?.let { ListeningSession.nextOffer(lengths, it, selection.currentChapterId, policy) }
        if (offer == null) file.delete()
        else
            NativeComposition.atomic(
                file,
                JSONObject()
                    .put("book_id", bookId)
                    .put("chapter_ids", JSONArray(offer.chapterIds))
                    .put("minutes", offer.minutes)
                    .put("after_chapter_id", offer.afterChapterId ?: JSONObject.NULL)
                    .put("written_at", System.currentTimeMillis())
                    .toString()
                    .toByteArray(),
            )
        return offer
    }

    fun readOffer(host: NativeComposition, bookId: String): Offer? =
        runCatching {
                val value = JSONObject(offerFile(host, bookId).readText())
                check(value.getString("book_id") == bookId)
                val ids = value.getJSONArray("chapter_ids")
                Offer(
                    (0 until ids.length()).map { ids.getString(it) }.also { require(it.isNotEmpty()) },
                    value.getInt("minutes"),
                    value.optString("after_chapter_id").takeIf { it.isNotEmpty() && it != "null" },
                )
            }
            .getOrNull()

    fun clearOffer(host: NativeComposition, bookId: String) {
        runCatching { offerFile(host, bookId).delete() }
    }

    /** Adds [offer]'s chapters to the selection, keeping the chapters already chosen. */
    fun include(host: NativeComposition, book: JSONObject, offer: Offer) {
        val bookId = book.getString("id")
        val selection = selection(host, bookId)
        val order = order(book)
        val chosen =
            ListeningSession.withChapters(order, selection.selected ?: order.toSet(), offer.chapterIds)
        clearOffer(host, bookId)
        select(host, bookId, chosen)
    }
}
