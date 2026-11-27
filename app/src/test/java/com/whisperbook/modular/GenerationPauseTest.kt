package com.whisperbook.modular

import java.io.File
import kotlin.io.path.createTempDirectory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GenerationPauseTest {
    private val home = createTempDirectory().toFile()

    @After
    fun clean() {
        home.deleteRecursively()
    }

    @Test
    fun aPausedStoryStaysPausedUntilItIsLifted() {
        assertFalse(GenerationPause.paused(home, "lamp"))
        GenerationPause.hold(home, "lamp")
        assertTrue(GenerationPause.paused(home, "lamp"))
        assertTrue(GenerationPause.lift(home, "lamp"))
        assertFalse(GenerationPause.paused(home, "lamp"))
        // Nothing paused: the marker is gone, not left empty.
        assertFalse(File(home, GenerationPause.FILE).exists())
    }

    @Test
    fun pausingOneStoryAndPreparingAnotherLeavesTheFirstPaused() {
        GenerationPause.hold(home, "lamp")
        GenerationPause.hold(home, "winter")
        assertTrue(GenerationPause.lift(home, "winter"))
        assertTrue(GenerationPause.paused(home, "lamp"))
        assertFalse(GenerationPause.paused(home, "winter"))
    }

    @Test
    fun liftingAStoryThatIsNotPausedChangesNothing() {
        GenerationPause.hold(home, "lamp")
        assertFalse(GenerationPause.lift(home, "winter"))
        assertTrue(GenerationPause.paused(home, "lamp"))
        assertTrue(GenerationPause.lift(home, "lamp"))
    }

    @Test
    fun pausingTwiceIsOnePause() {
        GenerationPause.hold(home, "lamp")
        GenerationPause.hold(home, "lamp")
        assertEquals(setOf("lamp"), GenerationPause.books(File(home, GenerationPause.FILE).readText()))
        assertTrue(GenerationPause.lift(home, "lamp"))
        assertFalse(GenerationPause.paused(home, "lamp"))
    }

    @Test
    fun noStoryIsNotPaused() {
        assertFalse(GenerationPause.paused(home, null))
    }

    @Test
    fun theMarkerReadsOnlyStoryIds() {
        assertEquals(emptySet<String>(), GenerationPause.books(null))
        assertEquals(emptySet<String>(), GenerationPause.books(""))
        assertEquals(setOf("a-1", "b_2"), GenerationPause.books("a-1\n\n b_2 \n../x\n"))
        assertEquals("a\nb\n", GenerationPause.encode(setOf("b", "a")))
        assertEquals(setOf("a", "b"), GenerationPause.books(GenerationPause.encode(setOf("b", "a"))))
    }

    @Test(expected = IllegalArgumentException::class)
    fun onlyAStoryIdCanBePaused() {
        GenerationPause.hold(home, "../books")
    }
}
