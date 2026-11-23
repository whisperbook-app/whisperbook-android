package com.whisperbook.modular

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WarmUpsTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @After fun stop() = scope.cancel()

    @Test
    fun theyRunSideBySideAndTheCallerGoesOnWithoutThem() {
        val warmUps = WarmUps(scope)
        val bothStarted = CountDownLatch(2)
        val release = CountDownLatch(1)
        assertTrue(warmUps.start({ bothStarted.countDown(); release.await() }, { bothStarted.countDown(); release.await() }))
        // Both run at once, and start returned while they still run.
        assertTrue(bothStarted.await(5, TimeUnit.SECONDS))
        assertTrue(warmUps.running)
        release.countDown()
    }

    @Test
    fun awaitWaitsForEveryOneStillRunning() = runBlocking {
        val warmUps = WarmUps(scope)
        val release = CountDownLatch(1)
        val ended = AtomicInteger()
        warmUps.start({ release.await(); ended.incrementAndGet() }, { delay(50); ended.incrementAndGet() })
        val waiting = async(Dispatchers.IO) { warmUps.await() }
        delay(200)
        assertFalse(waiting.isCompleted)
        release.countDown()
        waiting.await()
        assertEquals(2, ended.get())
        assertFalse(warmUps.running)
    }

    @Test
    fun awaitReturnsAtOnceWhenNoneRuns() = runBlocking {
        val warmUps = WarmUps(scope)
        assertEquals(0L, warmUps.await())
        warmUps.start({ })
        warmUps.await()
        assertEquals(0L, warmUps.await())
    }

    @Test
    fun noSecondSetWhileTheFirstStillRuns() = runBlocking {
        val warmUps = WarmUps(scope)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        assertTrue(warmUps.start({ calls.incrementAndGet(); release.await() }))
        assertFalse(warmUps.start({ calls.incrementAndGet() }))
        release.countDown()
        warmUps.await()
        assertTrue(warmUps.start({ calls.incrementAndGet() }))
        warmUps.await()
        assertEquals(2, calls.get())
    }

    @Test
    fun aFailingOneEndsAloneAndNothingIsThrown() = runBlocking {
        val warmUps = WarmUps(scope)
        val other = AtomicInteger()
        warmUps.start({ error("no file") }, { delay(100); other.incrementAndGet() })
        warmUps.await()
        assertEquals(1, other.get())
        // The scope is still usable.
        assertTrue(warmUps.start({ other.incrementAndGet() }))
        warmUps.await()
        assertEquals(2, other.get())
    }
}
