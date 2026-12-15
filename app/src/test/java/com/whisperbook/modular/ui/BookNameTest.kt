package com.whisperbook.modular.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A book with no title of its own is named from its file name. Downloaded files are often called
 * "Title, The - Author" or "Author - Title (z-lib.org)"; the owner saw "Chronicles of Amber, The -
 * Roger Zelazny" on every screen (UX review, 2026-12-02).
 */
class BookNameTest {
    private fun named(file: String) = bookName(file, null)

    @Test
    fun aTrailingArticleGoesBackInFrontAndTheAuthorStandsApart() {
        assertEquals(
            BookName("The Chronicles of Amber", "Roger Zelazny"),
            named("Chronicles of Amber, The - Roger Zelazny.pdf"),
        )
        assertEquals(BookName("The Hobbit", null), named("Hobbit, The.epub"))
        assertEquals(
            BookName("Les Misérables", "Victor Hugo"),
            named("Misérables, Les - Victor Hugo.txt"),
        )
        assertEquals(
            BookName("L'Étranger", "Albert Camus"),
            named("Étranger, L' - Albert Camus.epub"),
        )
        assertEquals(BookName("A Study in Scarlet", null), named("Study in Scarlet, A.txt"))
    }

    @Test
    fun theAuthorIsFoundOnEitherSide() {
        assertEquals(
            BookName("The Chronicles of Amber", "Roger Zelazny"),
            named("Roger Zelazny - The Chronicles of Amber.epub"),
        )
        assertEquals(BookName("Emma", "Jane Austen"), named("Emma - Jane Austen.epub"))
        assertEquals(
            BookName("Le Comte de Monte-Cristo", "Alexandre Dumas"),
            named("Le Comte de Monte-Cristo - Alexandre Dumas.epub"),
        )
        assertEquals(
            BookName("Le Petit Prince", "Antoine de Saint-Exupéry"),
            named("Antoine de Saint-Exupéry - Le Petit Prince.epub"),
        )
        assertEquals(
            BookName("The Hobbit", "J. R. R. Tolkien"),
            named("The Hobbit – J. R. R. Tolkien.epub"),
        )
        assertEquals(
            BookName("The Hobbit", "J.R.R. Tolkien"),
            named("J.R.R. Tolkien — The Hobbit.pdf"),
        )
    }

    @Test
    fun downloadClutterIsLeftOut() {
        assertEquals(
            BookName("The Hobbit", "J. R. R. Tolkien"),
            named("J. R. R. Tolkien - The Hobbit (z-lib.org).epub"),
        )
        assertEquals(
            BookName("The Hobbit", "J.R.R. Tolkien"),
            named("The Hobbit - J.R.R. Tolkien (1937).pdf"),
        )
        assertEquals(BookName("Nine Tales", null), named("Nine Tales (1).epub"))
        assertEquals(BookName("Nine Tales", null), named("Nine Tales [EPUB].epub"))
        assertEquals(
            BookName("The Hobbit", "J.R.R. Tolkien"),
            named("The_Hobbit_-_J.R.R._Tolkien.epub"),
        )
        // A parenthesis that is part of the title stays.
        assertEquals(BookName("Amber (Book One)", null), named("Amber (Book One).epub"))
    }

    @Test
    fun whenTheAuthorCannotBeToldApartTheNameStaysWhole() {
        // Both sides look like a person's name: guessing would name the wrong author.
        assertEquals(
            BookName("Jane Eyre - Charlotte Brontë", null),
            named("Jane Eyre - Charlotte Brontë.epub"),
        )
        // Neither side looks like a person's name.
        assertEquals(
            BookName("Volume 1 - The Gathering", null),
            named("Volume 1 - The Gathering.pdf"),
        )
        // Three parts: a series number sits in between.
        assertEquals(
            BookName("Roger Zelazny - Amber 01 - Nine Princes in Amber", null),
            named("Roger Zelazny - Amber 01 - Nine Princes in Amber.epub"),
        )
        // A hyphen inside a word is not a separator.
        assertEquals(BookName("the-lamp-keeper", null), named("the-lamp-keeper.txt"))
        assertEquals(BookName("Mr. Fox", null), named("Mr. Fox.PDF"))
    }

    @Test
    fun aBooksOwnTitleIsShownAsWritten() {
        assertEquals(
            BookName("Chronicles of Amber, The", null),
            bookName("x.pdf", "Chronicles of Amber, The"),
        )
        assertEquals(
            BookName("The Lamp Keeper", null),
            bookName("Roger Zelazny - Amber.epub", " The Lamp Keeper "),
        )
    }

    @Test
    fun everyScreenGetsTheSameTitleAndAuthor() {
        val file = "Chronicles of Amber, The - Roger Zelazny.pdf"
        assertEquals("The Chronicles of Amber", storyTitle(file, null))
        assertEquals("Roger Zelazny", storyAuthor(file, null))
        assertEquals(null, storyAuthor(file, "The Chronicles of Amber"))
        val model =
            Home.build(
                hour = 21,
                currentId = "amber",
                currentName = file,
                started = true,
                chapter = null,
                ready = ReadyAudio.Minutes(2, false),
                shelf = emptyList(),
                import = null,
                opening = false,
            )
        assertEquals("The Chronicles of Amber", model.current!!.title)
        assertEquals("Roger Zelazny", model.current!!.author)
    }
}
