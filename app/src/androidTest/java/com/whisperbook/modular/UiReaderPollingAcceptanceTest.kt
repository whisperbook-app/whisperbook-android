package com.whisperbook.modular

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Key changes are presentation invalidations, never authority or cursor updates. */
@RunWith(AndroidJUnit4::class)
class UiReaderPollingAcceptanceTest {
    @Test
    fun fullReadingIdentityAndEveryVisiblePageScopeInvalidatePresentationReuse() {
        fun head() = JSONObject().put("book_id", "book").put("revision", 7).put("script_mode", "windowed")
            .put("reading_book", JSONObject().put("schema_id", "whisperbook.reading_book").put("schema_version", 1)
                .put("sha256", "a".repeat(64)).put("media_type", "application/json").put("byte_length", 128))
        fun cursor(offset: Int = 1) = JSONObject().put("book_id", "book").put("revision", 7)
            .put("collection", "utterances").put("chapter_id", JSONObject.NULL).put("offset", offset)
        val original = UiReaderPolling.Key.of(head())
        assertEquals(original, UiReaderPolling.Key.of(JSONObject(head().toString())))
        assertNotEquals(original, UiReaderPolling.Key.of(head().put("book_id", "other")))
        assertNotEquals(original, UiReaderPolling.Key.of(head().put("revision", 8)))
        assertNotEquals(original, UiReaderPolling.Key.of(head().put("script_mode", "whole")))
        for ((field, value) in listOf("schema_id" to "other", "schema_version" to 2,
            "sha256" to "b".repeat(64), "media_type" to "text/plain", "byte_length" to 129)) {
            val changed = head().apply { getJSONObject("reading_book").put(field, value) }
            assertNotEquals(field, original, UiReaderPolling.Key.of(changed))
        }
        assertNotEquals(original, UiReaderPolling.Key.of(head(), windowCursor = cursor()))
        assertNotEquals(original, UiReaderPolling.Key.of(head(), windowCollection = "reading_blocks"))
        assertNotEquals(original, UiReaderPolling.Key.of(head(), chapterCursor = cursor()))
        assertNotEquals(original, UiReaderPolling.Key.of(head(), auxiliaryCursor = cursor()))
        assertNotEquals(original, UiReaderPolling.Key.of(head(), auxiliaryCollection = "characters"))
        assertNotEquals(UiReaderPolling.Key.of(head(), windowCursor = cursor()),
            UiReaderPolling.Key.of(head(), windowCursor = cursor(2)))
        val mutableCursor = cursor()
        val captured = UiReaderPolling.Key.of(head(), windowCursor = mutableCursor)
        mutableCursor.put("offset", 2)
        assertNotEquals(captured, UiReaderPolling.Key.of(head(), windowCursor = mutableCursor))
    }
}
