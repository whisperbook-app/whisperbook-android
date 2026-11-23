package com.whisperbook.modular.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The owner's 2026-11-23 interface requests (1.5.42): the library apart from Settings, the model
 * packs on pages of their own, the reading page scrolling slowly with the voice, and its chapters
 * in sight.
 */
class ReaderUiTest {
    // The library and the model pages.

    @Test
    fun theLibraryIsOffTheShelfAndTheModelPacksUnderSettings() {
        assertEquals(listOf(Screen.Home, Screen.Library), Navigation.stackFor(Screen.Library))
        assertEquals(listOf(Screen.Home), Navigation.back(Navigation.stackFor(Screen.Library)))
        assertEquals(
            listOf(Screen.Home, Screen.Settings, Screen.Models, Screen.ModelPack),
            Navigation.stackFor(Screen.ModelPack),
        )
    }

    @Test
    fun theModelPacksOpenedFromSettingsReachedWhileReadingLeadBackThere() {
        val settings = Navigation.switchTo(Navigation.stackFor(Screen.Book), Screen.Settings)
        val pack = Navigation.push(Navigation.push(settings, Screen.Models), Screen.ModelPack)
        assertEquals(
            listOf(Screen.Home, Screen.Reading, Screen.Settings, Screen.Models, Screen.ModelPack),
            pack,
        )
        assertEquals(settings, Navigation.back(Navigation.back(pack)))
        assertEquals(pack, Navigation.push(pack, Screen.ModelPack))
    }

    @Test
    fun theAppsOwnPagesStayWhenTheStoryCloses() {
        assertEquals(
            listOf(Screen.Home, Screen.Settings, Screen.Models),
            Navigation.without(listOf(Screen.Home, Screen.Reading, Screen.Settings, Screen.Models), story = false),
        )
        assertEquals(listOf(Screen.Home, Screen.Library), Navigation.without(listOf(Screen.Home, Screen.Library), story = false))
    }

    private fun pack(
        id: String,
        installed: Boolean = false,
        selected: Boolean = false,
        downloadable: Boolean = true,
        fitsPhone: Boolean = true,
        setup: PackSetup? = null,
    ) =
        PackFacts(
            id = id,
            title = id,
            kind = PackKind.Voice,
            description = "",
            languages = listOf("en"),
            bytes = 1_000,
            license = "MIT",
            files = 1,
            installed = installed,
            selected = selected,
            downloadable = downloadable,
            fitsPhone = fitsPhone,
            setup = setup,
        )

    @Test
    fun aPacksStateComesFromWhetherItIsInstalledOnAndFetchable() {
        assertEquals(PackState.InUse, Packs.state(pack("a", installed = true, selected = true)))
        assertEquals(PackState.Installed, Packs.state(pack("a", installed = true)))
        assertEquals(PackState.Download, Packs.state(pack("a", selected = true)))
        assertEquals(PackState.Import, Packs.state(pack("a", downloadable = false)))
        assertEquals(PackState.NotForPhone, Packs.state(pack("a", fitsPhone = false)))
    }

    @Test
    fun aSetupRunningCountsItsBytesAndOneCutShortCanBeResumed() {
        val running = Packs.state(pack("a", setup = PackSetup("downloading", "", 250, running = true)))
        assertEquals(PackState.Working(0.25f, 250), running)
        assertEquals(
            PackState.Stopped,
            Packs.state(pack("a", setup = PackSetup("importing", "", 250, running = false))),
        )
        // A finished or failed setup leaves the pack's own state.
        assertEquals(
            PackState.Download,
            Packs.state(pack("a", setup = PackSetup("error", "No connection", 0, running = false))),
        )
    }

    @Test
    fun theListGroupsPacksLikeExtensionsAndIsBusyWhileOneIsFetched() {
        val model =
            Packs.build(
                listOf(
                    pack("on", installed = true, selected = true),
                    pack("off", installed = true),
                    pack("new"),
                    pack("npu", fitsPhone = false),
                    pack("fetching", setup = PackSetup("downloading", "", 10, running = true)),
                )
            )
        assertEquals(listOf("on", "off"), model.installed.map { it.id })
        assertEquals(listOf("new", "fetching"), model.available.map { it.id })
        assertEquals(listOf("npu"), model.notForPhone.map { it.id })
        assertTrue(model.busy)
        assertEquals("npu", model.row("npu")?.id)
        assertNull(model.row("missing"))
        assertFalse(Packs.build(listOf(pack("on", installed = true))).busy)
    }

    @Test
    fun sizesAreWrittenAsTheEarlierSheetWroteThem() {
        assertEquals("145.3 MB", Packs.size(145_300_000))
        assertEquals("2.50 GB", Packs.size(2_500_000_000))
    }

    // The reading page.

    @Test
    fun theSpokenPointMovesFromTheSentenceToTheNextAsItPlays() {
        assertEquals(40f, Follow.point(top = 40f, next = 120f, itemSize = 300, gap = 20f, progress = 0f), 0.001f)
        assertEquals(80f, Follow.point(top = 40f, next = 120f, itemSize = 300, gap = 20f, progress = 0.5f), 0.001f)
        // The last sentence of a paragraph runs to the top of the next one.
        assertEquals(320f, Follow.point(top = 200f, next = null, itemSize = 300, gap = 20f, progress = 1f), 0.001f)
        // A sentence that starts on the line where the last one ended does not move the page back.
        assertEquals(40f, Follow.point(top = 40f, next = 40f, itemSize = 300, gap = 20f, progress = 0.7f), 0.001f)
    }

    @Test
    fun progressIsTheShareOfTheRecordingHeardAndZeroWhileItsLengthIsUnknown() {
        assertEquals(0.5f, Follow.progress(1_500, 3_000), 0.001f)
        assertEquals(1f, Follow.progress(4_000, 3_000), 0.001f)
        assertEquals(0f, Follow.progress(1_500, Long.MIN_VALUE + 1), 0.001f)
        assertEquals(0f, Follow.progress(1_500, 0), 0.001f)
    }

    @Test
    fun thePageGlidesTheSameWayAtAnyFrameRate() {
        // Two 8 ms frames cover what one 16 ms frame covers.
        val oneFrame = Follow.step(100f, 16f)
        val twoFrames = Follow.step(100f, 8f).let { it + Follow.step(100f - it, 8f) }
        assertEquals(oneFrame, twoFrames, 0.01f)
        assertTrue(oneFrame in 1f..10f)
        assertEquals(0f, Follow.step(100f, -5f), 0.001f)
    }

    @Test
    fun aChipSaysTheNumberOnceAndTheTitle() {
        assertEquals("3 · The Crossing", ChapterChips.label(3, "The Crossing"))
        assertEquals("Chapter 3", ChapterChips.label(3, "Chapter 3"))
        assertEquals("3. The Ball", ChapterChips.label(3, "3. The Ball"))
        assertEquals("1 · Chapter 13", ChapterChips.label(1, "Chapter 13"))
        assertEquals("4", ChapterChips.label(4, " "))
        assertEquals("Prologue", ChapterChips.label(null, "Prologue"))
    }
}
