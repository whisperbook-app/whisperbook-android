package com.whisperbook.modular

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Reader-scoped ViewModel managing Conductor v2 bookmarks, in-book search, audiobook export,
 * voice preview audition, and live storage compaction — surviving rotation cleanly (ADR 0027).
 */
class ReaderToolsViewModel(application: Application) : AndroidViewModel(application) {
    private val graph: WhisperbookAppGraph
        get() = (getApplication<Application>() as WhisperbookApplication).appGraph

    data class BookmarkItem(
        val id: String,
        val quote: String,
        val note: String?,
        val createdAt: String,
        val blockStart: Int,
        val chapterTitle: String?,
    )

    data class SearchMatch(
        val chapterId: String,
        val chapterTitle: String,
        val blockId: String,
        val snippet: String,
        val lineId: String?,
    )

    data class ExportState(
        val busy: Boolean = false,
        val status: String? = null,
        val readyFile: File? = null,
        val readyFormat: String = "m4b",
        val error: String? = null,
    )

    private val _bookmarks = MutableStateFlow<List<BookmarkItem>>(emptyList())
    val bookmarks: StateFlow<List<BookmarkItem>> = _bookmarks.asStateFlow()

    private val _searchResults = MutableStateFlow<List<SearchMatch>>(emptyList())
    val searchResults: StateFlow<List<SearchMatch>> = _searchResults.asStateFlow()

    private val _exportState = MutableStateFlow(ExportState())
    val exportState: StateFlow<ExportState> = _exportState.asStateFlow()

    private val _previewingVoiceId = MutableStateFlow<String?>(null)
    val previewingVoiceId: StateFlow<String?> = _previewingVoiceId.asStateFlow()

    private var searchJob: Job? = null

    fun loadBookmarks(bookId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val loaded =
                runCatching {
                        val snapshot = graph.composition.observe(bookId).getJSONObject("snapshot")
                        val raw = snapshot.optJSONArray("bookmarks")
                        ReaderLibrary.objects(raw).map { b ->
                            val anchor = b.optJSONObject("anchor") ?: JSONObject()
                            val range = anchor.optJSONObject("range") ?: JSONObject()
                            BookmarkItem(
                                id = b.getString("bookmark_id"),
                                quote = anchor.optString("quote").ifBlank { "Bookmark" },
                                note = b.optString("note").takeIf { it.isNotBlank() && it != "null" },
                                createdAt = b.optString("created_at"),
                                blockStart = range.optInt("start", 0),
                                chapterTitle = null,
                            )
                        }.reversed()
                    }
                    .getOrDefault(emptyList())
            _bookmarks.value = loaded
        }
    }

    fun addBookmark(
        book: JSONObject,
        quote: String,
        note: String?,
        onDone: (String?) -> Unit,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val result =
                runCatching {
                    val bookId = book.getString("id")
                    val source = book.getJSONObject("source")
                    val anchor =
                        JSONObject()
                            .put("source_snapshot", source)
                            .put("range", JSONObject().put("start", 0).put("end", quote.length.coerceAtLeast(1)))
                            .put("quote", quote.take(200))
                            .put("prefix", "")
                            .put("suffix", "")
                    graph.composition.addBookmark(bookId, anchor, note)
                    loadBookmarks(bookId)
                }
            withContext(Dispatchers.Main) { onDone(result.exceptionOrNull()?.message) }
        }
    }

    fun removeBookmark(bookId: String, bookmarkId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { graph.composition.removeBookmark(bookId, bookmarkId) }
            loadBookmarks(bookId)
        }
    }

    /** Fast off-main-thread full-book search across chapters and blocks. */
    fun searchBook(book: JSONObject?, snapshot: JSONObject?, query: String) {
        searchJob?.cancel()
        val trimmed = query.trim()
        if (book == null || trimmed.length < 2) {
            _searchResults.value = emptyList()
            return
        }
        searchJob =
            viewModelScope.launch(Dispatchers.IO) {
                val lower = trimmed.lowercase()
                val reading = book.optJSONObject("reading") ?: return@launch
                val blocks = ReaderLibrary.objects(reading.optJSONArray("blocks")).associateBy { it.optString("block_id") }
                val chapters = ReaderLibrary.objects(reading.optJSONArray("chapters"))
                val utterances = ReaderLibrary.objects(snapshot?.optJSONArray("utterances"))
                val matches = mutableListOf<SearchMatch>()
                for (ch in chapters) {
                    val cid = ch.optString("chapter_id")
                    val ctitle = ch.optString("title", "Chapter")
                    val blockIds = ch.optJSONArray("block_ids") ?: continue
                    for (i in 0 until blockIds.length()) {
                        val bid = blockIds.optString(i)
                        val text = blocks[bid]?.optString("text") ?: continue
                        val idx = text.lowercase().indexOf(lower)
                        if (idx >= 0) {
                            val start = (idx - 40).coerceAtLeast(0)
                            val end = (idx + trimmed.length + 60).coerceAtMost(text.length)
                            val snippet =
                                (if (start > 0) "…" else "") +
                                    text.substring(start, end).replace(Regex("\\s+"), " ").trim() +
                                    (if (end < text.length) "…" else "")
                            val lineId =
                                utterances
                                    .firstOrNull { u ->
                                        u.optString("chapter_id") == cid &&
                                            u.optString("text").lowercase().contains(lower)
                                    }
                                    ?.optString("logical_utterance_id")
                            matches += SearchMatch(cid, ctitle, bid, snippet, lineId)
                            if (matches.size >= 50) break
                        }
                    }
                    if (matches.size >= 50) break
                }
                _searchResults.value = matches
            }
    }

    fun auditionVoice(
        book: JSONObject,
        voiceId: String,
        sampleText: String,
        onReady: (File) -> Unit,
        onError: (String) -> Unit,
    ) {
        if (_previewingVoiceId.value != null) return
        _previewingVoiceId.value = voiceId
        viewModelScope.launch(Dispatchers.IO) {
            val res =
                runCatching {
                    val lang = book.optString("language", "en")
                    graph.composition.previewVoice(book, voiceId, sampleText, lang)
                }
            _previewingVoiceId.value = null
            withContext(Dispatchers.Main) {
                res.onSuccess(onReady).onFailure { onError(it.message ?: "Could not preview voice.") }
            }
        }
    }

    fun exportAudiobook(bookId: String, format: String = "m4b") {
        if (_exportState.value.busy) return
        _exportState.value = ExportState(busy = true, status = "Preparing audiobook export…", readyFormat = format)
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                    graph.composition.exportAudiobook(bookId, format) { status ->
                        _exportState.value = _exportState.value.copy(status = status)
                    }
                }
                .onSuccess { file ->
                    _exportState.value =
                        ExportState(
                            busy = false,
                            status = "Audiobook ready to save",
                            readyFile = file,
                            readyFormat = if (file.name.endsWith(".wav") || !graph.composition.voiceSupportsOpus()) "wav" else format,
                        )
                }
                .onFailure { err ->
                    _exportState.value =
                        ExportState(
                            busy = false,
                            error = err.message ?: "Audiobook export failed.",
                        )
                }
        }
    }

    fun clearExport() {
        _exportState.value = ExportState()
    }

    fun compactBook(bookId: String, onDone: (String) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            val message =
                runCatching {
                        val report = graph.composition.compactBook(bookId)
                        val pruned = report.optLong("pruned_takes", 0L)
                        if (pruned > 0) "Compacted storage ($pruned superseded takes cleaned)."
                        else "Storage is already compact."
                    }
                    .getOrElse { it.message ?: "Storage compaction failed." }
            withContext(Dispatchers.Main) { onDone(message) }
        }
    }
}
