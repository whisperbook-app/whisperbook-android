package com.whisperbook.modular

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/**
 * A text file's own title, through the real Document processor: needs
 * `libwhisperbook_document.so` built from Document 1.3.0 or later.
 */
@RunWith(AndroidJUnit4::class)
class BookTitleAcceptanceTest {
    private val story =
        "The Lamp Keeper\n\nChapter 1\nThe Harbour\n\nThe fog came in before supper and stayed. Marta lit the lamp at the end of the quay.\n\n" +
            "\"You are late tonight,\" said old Ansel from his bench.\n\n\"The oil was cold,\" Marta said.\n\n" +
            "Chapter 2\nThe Letter\n\nThe letter arrived on a Tuesday, which Marta thought was a poor day for news.\n\n" +
            "Chapter 3\nThe Night Boat\n\nShe had almost decided by the time the night boat came in."

    @Test
    fun aTextFilesTitleLineNamesTheBookAndOpensNoChapter() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val host = NativeComposition(context)
        val selection = File(host.home, "models/selection.json")
        val savedSelection = selection.takeIf { it.exists() }?.readBytes()
        try {
            ModelPacks(context).select("cast", false)
            val book = host.importText("the-lamp-keeper.txt", story, "en")
            val id = book.getString("id")
            assertEquals("The Lamp Keeper", book.optString("title"))
            assertEquals("the-lamp-keeper.txt", book.getString("name"))
            val chapters = book.getJSONObject("reading").getJSONArray("chapters")
            assertEquals(
                listOf("Chapter 1", "Chapter 2", "Chapter 3"),
                (0 until chapters.length()).map { chapters.getJSONObject(it).getString("title") },
            )
            // The book record on disk and the shelf's bounded summary of it carry the title too.
            assertEquals("The Lamp Keeper", NativeComposition(context).savedBook(id).optString("title"))
            val summary = File(host.home, "books/$id.json").bufferedReader().let(ReadingViews::summary)
            assertEquals("The Lamp Keeper", summary.optString("title"))
            // The artifact itself says so: this is the processor's title, not one the app made up.
            assertEquals("The Lamp Keeper", JSONObject(host.artifact(book.getJSONObject("reading_ref")).toString()).optString("title"))
        } finally {
            savedSelection?.let { NativeComposition.atomic(selection, it) } ?: selection.delete()
        }
    }
}
