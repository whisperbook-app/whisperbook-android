package com.whisperbook.modular.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "Your library" since 1.5.33: Delete on every book; archived books behind a switch that shows only
 * when one exists.
 */
class LibraryRowsTest {
    private val open = LibraryBook("a", "The Long Road", archived = false, current = true)
    private val saved = LibraryBook("b", "Winter Letters", archived = false, current = false)
    private val archived =
        LibraryBook("c", "Nine Princes in Amber", archived = true, current = false)

    private fun model(books: List<LibraryBook>, shown: Boolean) =
        SettingsModel(
            storyOpen = true,
            storage = "1 GB",
            showArchived = shown,
            books = books,
            offload = null,
        )

    @Test
    fun withoutAnArchivedBookTheSwitchIsNotOffered() {
        val model = model(listOf(open, saved), shown = false)
        assertFalse(LibraryRows.offersArchived(model))
        assertEquals(listOf(open, saved), LibraryRows.visible(model))
    }

    @Test
    fun archivedBooksAreListedAfterTheOthersOnlyWhileShown() {
        val books = listOf(archived, open, saved)
        assertTrue(LibraryRows.offersArchived(model(books, shown = false)))
        assertEquals(listOf(open, saved), LibraryRows.visible(model(books, shown = false)))
        assertEquals(listOf(open, saved, archived), LibraryRows.visible(model(books, shown = true)))
    }
}
