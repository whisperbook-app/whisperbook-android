package com.whisperbook.modular

import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class LookaheadTest {
    private val executor = Executors.newSingleThreadExecutor { Thread(it, "voice-lane-test") }
    private val lane = executor.asCoroutineDispatcher()
    private val runs = AtomicInteger()

    @After
    fun stopLane() = executor.shutdownNow().let {}

    private fun work(value: String): suspend () -> String = {
        runs.incrementAndGet()
        value
    }

    @Test
    fun withNothingAheadTheWorkRunsNowOnTheLane() = runBlocking {
        Lookahead.scoped<String>(lane) { ahead ->
            val thread = ahead.take("a") { Thread.currentThread().name }
            // Coroutine debug mode adds the coroutine's name to the thread's.
            assertTrue(thread, thread.startsWith("voice-lane-test"))
            assertEquals(Lookahead.Counts(used = 0, dropped = 0), ahead.counts)
        }
    }

    @Test
    fun workStartedAheadIsUsedOnceAndNotRunAgain() = runBlocking {
        Lookahead.scoped<String>(lane) { ahead ->
            ahead.start("b", work("prepared ahead"))
            assertEquals("prepared ahead", ahead.take("b", work("again")))
            assertEquals(1, runs.get())
            assertEquals("now", ahead.take("b", work("now")))
            assertEquals(Lookahead.Counts(used = 1, dropped = 0), ahead.counts)
        }
    }

    @Test
    fun workStartedAheadForAnotherKeyIsDroppedAndTheAskedWorkRuns() = runBlocking {
        Lookahead.scoped<String>(lane) { ahead ->
            ahead.start("b", work("stale"))
            assertEquals("fresh", ahead.take("c", work("fresh")))
            assertEquals(Lookahead.Counts(used = 0, dropped = 1), ahead.counts)
        }
    }

    @Test
    fun startingAheadAgainDropsTheEarlierWork() = runBlocking {
        Lookahead.scoped<String>(lane) { ahead ->
            ahead.start("b", work("first"))
            ahead.start("c", work("second"))
            assertEquals("second", ahead.take("c", work("unused")))
            assertEquals(Lookahead.Counts(used = 1, dropped = 1), ahead.counts)
        }
    }

    @Test
    fun theCallerGoesOnWhileTheWorkAheadRuns() = runBlocking {
        val callerDone = CompletableDeferred<Unit>()
        Lookahead.scoped<String>(lane) { ahead ->
            // The work ahead waits for the caller: started synchronously, this would never end.
            ahead.start("b") {
                callerDone.await()
                "overlapped"
            }
            callerDone.complete(Unit)
            assertEquals("overlapped", withTimeout(5_000) { ahead.take("b", work("unused")) })
        }
    }

    @Test
    fun aFailureAheadReachesTheCallerThatTakesIt() = runBlocking {
        Lookahead.scoped<String>(lane) { ahead ->
            ahead.start("b") { error("audio_quality: test") }
            try {
                ahead.take("b", work("unused"))
                fail("the failure ahead was lost")
            } catch (failure: IllegalStateException) {
                assertEquals("audio_quality: test", failure.message)
            }
            // The scope survives it: later work still runs.
            assertEquals("next", ahead.take("c", work("next")))
        }
    }

    @Test
    fun aFailureInDroppedWorkIsNotThrown() = runBlocking {
        Lookahead.scoped<String>(lane) { ahead ->
            ahead.start("b") { error("unwanted") }
            assertEquals("wanted", ahead.take("c", work("wanted")))
        }
    }

    @Test
    fun leavingTheScopeWaitsForTheWorkAheadToStop() = runBlocking {
        val finished = AtomicInteger()
        val started = CompletableDeferred<Unit>()
        Lookahead.scoped<String>(lane) { ahead ->
            ahead.start("b") {
                started.complete(Unit)
                // A blocking native call ignores cancellation; the scope must still wait for it.
                Thread.sleep(200)
                finished.incrementAndGet()
                "late"
            }
            started.await()
        }
        assertEquals(1, finished.get())
    }

    @Test
    fun aFailureInTheCallerStillWaitsForTheWorkAhead() = runBlocking {
        val finished = AtomicInteger()
        val started = CompletableDeferred<Unit>()
        try {
            Lookahead.scoped<String>(lane) { ahead ->
                ahead.start("b") {
                    started.complete(Unit)
                    Thread.sleep(200)
                    finished.incrementAndGet()
                    "late"
                }
                started.await()
                error("the caller stopped")
            }
            fail("the caller's failure was lost")
        } catch (failure: IllegalStateException) {
            assertEquals("the caller stopped", failure.message)
        }
        assertEquals(1, finished.get())
    }
}
