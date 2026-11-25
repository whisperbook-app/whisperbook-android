package com.whisperbook.modular

import android.util.Log
import java.io.File
import java.time.Instant
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/**
 * Restarting a story where it is prepared (ADR 0021, Q2/Q6/Q7). A book's route is fixed for its
 * life; to move it (to this phone, or to a server) the listener restarts it. The book is rebuilt
 * from its own source under the same id, with the new route, and the listener's own decisions are
 * replayed onto it. All its audio is made again, so one story never mixes audio from two machines.
 *
 * Kept: text, inclusion, speaker and voice corrections the listener made (anchored to the source,
 * ADR 0004/0005), chapter selection, the voice of every person and of the narrator, and the
 * listening position. Not kept: audio, heard ranges, and what the app decided by itself (regenerate
 * requests, left-out unspeakable passages, which it decides again).
 *
 * The decisions are written to `restarts/<id>.json` before anything is removed, so a restart cut
 * short is finished from that journal, never from a half-built book. Replay has two phases:
 * corrections, chapter selection and the narrator's voice right after the rebuild
 * ([replayAfterRebuild]); people's voices and the position once preparation has planned the book
 * ([afterPlanning]), since both need what planning makes.
 */
internal class StoryRestart(private val host: NativeComposition) {
    private val journals = File(host.home, "restarts")

    private fun journalFile(bookId: String) = File(journals, "$bookId.json")

    /** The journal of a restart not finished yet, if any. */
    fun pending(bookId: String): JSONObject? =
        journalFile(bookId)
            .takeIf { it.isFile }
            ?.let { runCatching { JSONObject(it.readText()) }.getOrNull() }

    private fun save(journal: JSONObject) {
        journals.mkdirs()
        NativeComposition.atomic(
            journalFile(journal.getString("book_id")),
            journal.toString().toByteArray(),
        )
    }

    /** What the replay achieved, for the listener and the log. */
    data class Outcome(
        val bookId: String,
        val correctionsKept: Int,
        val correctionsNotPlaced: Int,
        val voicesKept: Int,
        val voicesNotKept: Int,
        val positionKept: Boolean?,
    )

    /**
     * Restarts [bookId] with [route]: records the decisions, rebuilds the book, and replays what
     * can be replayed now. Runs in the import worker, under [importAttempt] when there is one.
     */
    fun restart(bookId: String, route: StageRoute, importAttempt: String? = null): JSONObject {
        val journal = begin(bookId, route)
        val book = rebuild(journal, importAttempt)
        replayAfterRebuild(bookId)
        return book
    }

    /**
     * Records the decisions (or keeps those of a restart cut short), releases the old server copy,
     * clears the book's Conductor rows and working files, and writes its new record. Returns the
     * journal.
     */
    fun begin(bookId: String, route: StageRoute): JSONObject {
        val unfinished = pending(bookId)
        val journal =
            if (unfinished != null && unfinished.getString("phase") == REBUILDING) unfinished
            else {
                val book = host.savedBook(bookId)
                val snapshotRef = book.getJSONObject("source")
                val snapshot = host.artifact(snapshotRef)
                JSONObject()
                    .put("book_id", bookId)
                    .put("name", book.getString("name"))
                    // Only a title the record had: the page derives one from the reading otherwise.
                    .put("title", book.opt("title") ?: JSONObject.NULL)
                    .put("language", book.getString("language"))
                    .put("source", snapshotRef)
                    .put("content", snapshot.getJSONObject("content"))
                    .put("media_type", snapshot.getString("media_type"))
                    .put("old_route", book.optJSONObject("route") ?: JSONObject.NULL)
                    .put("decisions", decisions(bookId))
                    .put("phase", REBUILDING)
            }
        journal.put("route", route.json()).put("started_at", Instant.now().toString())
        save(journal)
        PhoneTelemetry.record(host.context, TelemetryName.BOOK_RESTARTED) {
            it.copy(bookHash = PhoneTelemetry.bookHash(host.context, bookId))
        }
        if (unfinished == null || unfinished.getString("phase") != REBUILDING) {
            // The old server copy goes first. A restart back to that same server stops when the
            // server cannot be told, so a late deletion never removes the new copy.
            val oldPairing = StageRoute.parse(journal.optJSONObject("old_route")).pairingId
            val samePairing = oldPairing != null && oldPairing == route.pairingId
            if (!host.deletion.releaseForRestart(bookId, owe = !samePairing)) {
                if (samePairing) {
                    journalFile(bookId).delete()
                    error(
                        "The server could not be told to delete this story's copy. Try again when it can be reached."
                    )
                }
            }
            host.deletion.clearForRestart(bookId)
        }
        host.replaceRecordForRestart(
            JSONObject()
                .put("id", bookId)
                .put("name", journal.getString("name"))
                .apply {
                    journal
                        .optString("title")
                        .takeIf { it.isNotEmpty() && it != "null" }
                        ?.let { put("title", it) }
                }
                .put("language", journal.getString("language"))
                .put("source", journal.getJSONObject("source"))
                .put(
                    "grants",
                    JSONArray()
                        .put(journal.getJSONObject("source"))
                        .put(journal.getJSONObject("content")),
                )
                .apply { if (route.remote.isNotEmpty()) put("route", route.json()) }
        )
        return journal
    }

    /** Rebuilds the book from its source, under its own id, with the journal's route. */
    fun rebuild(journal: JSONObject, importAttempt: String?): JSONObject {
        val bookId = journal.getString("book_id")
        val bytes = host.objectFile(journal.getJSONObject("content")).readBytes()
        val book =
            host.importDocument(
                journal.getString("name"),
                bytes,
                journal.getString("media_type"),
                journal.getString("language"),
                importAttempt,
                StageRoute.parse(journal.getJSONObject("route")),
                restartOf = bookId,
            )
        save(journal.put("phase", REPLAYING))
        return book
    }

    /**
     * Replays what needs no planning: the listener's corrections (each with a new id), the chapter
     * selection (the chapters the new reading still has), and the narrator's voice.
     */
    fun replayAfterRebuild(bookId: String): Outcome? {
        val journal = pending(bookId)?.takeIf { it.getString("phase") == REPLAYING } ?: return null
        val decisions = journal.getJSONObject("decisions")
        var notPlaced = 0
        var kept = 0
        for (old in ReaderLibrary.objects(decisions.getJSONArray("corrections"))) {
            val correction =
                JSONObject(old.toString())
                    .put("correction_id", UUID.randomUUID().toString())
                    .put("made_at", Instant.now().toString())
            val placed =
                runCatching {
                        host
                            .command(bookId, "correct", JSONObject().put("correction", correction))
                            .optJSONObject("result")
                            ?.optJSONObject("placement")
                            ?.optString("status")
                    }
                    .onFailure { log("A correction was not replayed", it) }
                    .getOrNull()
            if (placed == null || placed == "unplaced") notPlaced++ else kept++
        }
        decisions.optJSONArray("chapter_selection")?.let { selection ->
            val chapters =
                ReaderLibrary.objects(
                        host.savedBook(bookId).getJSONObject("reading").getJSONArray("chapters")
                    )
                    .map { it.getString("chapter_id") }
                    .toSet()
            val ids =
                (0 until selection.length())
                    .map { selection.getString(it) }
                    .filter { it in chapters }
            runCatching {
                    host.command(
                        bookId,
                        "set_chapter_selection",
                        JSONObject().put("chapter_ids", JSONArray(ids)),
                    )
                }
                .onFailure { log("The chapter selection was not replayed", it) }
        }
        val voices = decisions.getJSONObject("voices")
        voices
            .optString(NARRATOR)
            .takeIf { it.isNotEmpty() }
            ?.let { voice ->
                // Before preparation, so the first passages already use it; else after planning.
                if (runCatching { setVoice(bookId, NARRATOR, voice) }.isSuccess)
                    voices.remove(NARRATOR)
            }
        journal
            .put("phase", AFTER_PLANNING)
            .put("corrections_kept", kept)
            .put("corrections_not_placed", notPlaced)
        save(journal)
        Log.i(TAG, "Restarted $bookId: $kept corrections kept, $notPlaced not placed")
        return Outcome(bookId, kept, notPlaced, 0, 0, null)
    }

    /**
     * Called by preparation once the book is planned: gives each person still in the story the
     * voice they had, and puts the listener back where they were. Ends the restart. Never fails
     * preparation: what cannot be replayed is counted and logged.
     */
    fun afterPlanning(bookId: String): Outcome? {
        val journal =
            pending(bookId)?.takeIf { it.getString("phase") == AFTER_PLANNING } ?: return null
        return runCatching {
                val decisions = journal.getJSONObject("decisions")
                val voices = decisions.getJSONObject("voices")
                val snapshot = host.observeForUi(bookId).getJSONObject("snapshot")
                val present = snapshot.optJSONObject("characters") ?: JSONObject()
                var kept = 0
                var lost = 0
                for (id in voices.keys().asSequence().toList()) {
                    // A person the new cast does not have (another speaker model names them
                    // differently) keeps no voice: counted, never guessed.
                    if (id != NARRATOR && !present.has(id)) {
                        lost++
                        continue
                    }
                    if (runCatching { setVoice(bookId, id, voices.getString(id)) }.isSuccess) kept++
                    else lost++
                }
                val position =
                    decisions.optString("position").takeIf { it.isNotEmpty() && it != "null" }
                val positionKept =
                    position?.let {
                        runCatching {
                                host.command(
                                    bookId,
                                    "set_listening_position",
                                    JSONObject()
                                        .put("logical_utterance_id", it)
                                        .put("sample_frame", 0),
                                )
                            }
                            .onFailure { e -> log("The listening position was not replayed", e) }
                            .isSuccess
                    }
                journalFile(bookId).delete()
                Log.i(
                    TAG,
                    "Restart of $bookId done: $kept voices kept, $lost not, position kept: $positionKept",
                )
                Outcome(
                    bookId,
                    journal.optInt("corrections_kept"),
                    journal.optInt("corrections_not_placed"),
                    kept,
                    lost,
                    positionKept,
                )
            }
            .onFailure {
                log("The restart's last replay failed; it is tried again at the next planning", it)
            }
            .getOrNull()
    }

    private fun setVoice(bookId: String, characterId: String, voice: String) {
        host.command(
            bookId,
            "set_voice",
            JSONObject().put("logical_character_id", characterId).put("voice_id", voice),
        )
    }

    /** The listener's decisions, read from the book as it is now. */
    internal fun decisions(bookId: String): JSONObject {
        val head = host.windowHeadOrNull(bookId)
        val corrections: List<JSONObject>
        val characters: JSONObject
        val selection: JSONArray?
        val playback: JSONObject?
        if (head?.optString("script_mode") == "windowed") {
            corrections = host.windowItems(head, "corrections").toList()
            characters =
                JSONObject().apply {
                    host.windowItems(head, "characters").forEach { row ->
                        put(
                            row.getString("logical_character_id"),
                            row.optJSONObject("character") ?: row,
                        )
                    }
                }
            selection =
                if (head.optString("chapter_selection_mode") == "explicit")
                    JSONArray(
                        host
                            .windowItems(head, "chapters")
                            .filter { it.getBoolean("selected") }
                            .map { it.getString("chapter_id") }
                            .toList()
                    )
                else null
            playback = head.optJSONObject("playback")
        } else {
            val snapshot = host.observeForUi(bookId).getJSONObject("snapshot")
            corrections = ReaderLibrary.objects(snapshot.optJSONArray("corrections"))
            characters = snapshot.optJSONObject("characters") ?: JSONObject()
            selection = snapshot.optJSONArray("chapter_selection")
            playback = snapshot.optJSONObject("playback")
        }
        val kept =
            corrections
                .filter { it.optBoolean("active", true) }
                .map { it.getJSONObject("correction") }
                .filter { listenersOwn(it.optString("kind"), it.optString("value")) }
        val voices = JSONObject()
        for (id in characters.keys()) {
            characters
                .optJSONObject(id)
                ?.optString("voice_id")
                ?.takeIf { it.isNotEmpty() && it != "null" }
                ?.let { voices.put(id, it) }
        }
        return JSONObject()
            .put("corrections", JSONArray(kept))
            .put("voices", voices)
            .put("chapter_selection", selection ?: JSONObject.NULL)
            .put(
                "position",
                playback?.optString("logical_utterance_id")?.takeIf {
                    it.isNotEmpty() && it != "null"
                } ?: JSONObject.NULL,
            )
    }

    private fun log(message: String, e: Throwable) = Log.w(TAG, "$message: ${e.message}")

    companion object {
        private const val TAG = "WhisperbookRestart"
        private const val NARRATOR = "narrator"
        private const val REBUILDING = "rebuilding"
        private const val REPLAYING = "replaying"
        private const val AFTER_PLANNING = "after_planning"

        /**
         * Whether a correction is the listener's own: what they changed in the text, left out or
         * read again, whose line it is, and with which voice. A regenerate request asks for new
         * audio, which a restart makes anyway; a passage left out with `skip` is the app's own
         * decision (no letter or digit to read), made again on the new book.
         */
        fun listenersOwn(kind: String, value: String): Boolean =
            when (kind) {
                "speaker",
                "text",
                "voice" -> true
                "inclusion" -> value != "skip"
                else -> false
            }
    }
}
