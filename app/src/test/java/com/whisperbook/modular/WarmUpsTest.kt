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
        val warmUps = WarmUps(scope, threadId = { 0 }, raise = { })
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
        val warmUps = WarmUps(scope, threadId = { 0 }, raise = { })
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
        val warmUps = WarmUps(scope, threadId = { 0 }, raise = { })
        assertEquals(0L, warmUps.await())
        warmUps.start({ })
        warmUps.await()
        assertEquals(0L, warmUps.await())
    }

    @Test
    fun noSecondSetWhileTheFirstStillRuns() = runBlocking {
        val warmUps = WarmUps(scope, threadId = { 0 }, raise = { })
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
    fun hurryRaisesTheThreadsOfThoseStillRunningAndNoOthers() = runBlocking {
        val raised = java.util.Collections.synchronizedList(mutableListOf<Int>())
        val ids = AtomicInteger(100)
        val threadId = ThreadLocal.withInitial { ids.incrementAndGet() }
        val warmUps = WarmUps(scope, threadId = { threadId.get() }, raise = { raised.add(it) })
        val started = CountDownLatch(2)
        val release = CountDownLatch(1)
        val quickEnded = CountDownLatch(1)
        warmUps.start(
            { started.countDown(); release.await() },
            { started.countDown(); release.await() },
            { quickEnded.countDown() },
        )
        assertTrue(started.await(5, TimeUnit.SECONDS))
        assertTrue(quickEnded.await(5, TimeUnit.SECONDS))
        delay(50)
        // The two still running are raised; the one that ended is not.
        assertEquals(2, warmUps.hurry())
        assertEquals(2, raised.toSet().size)
        release.countDown()
        warmUps.await()
        assertEquals(0, warmUps.hurry())
        assertEquals(2, raised.size)
    }

    @Test
    fun hurryWithNoneRunningRaisesNothing() {
        val raised = mutableListOf<Int>()
        val warmUps = WarmUps(scope, threadId = { 1 }, raise = { raised.add(it) })
        assertEquals(0, warmUps.hurry())
        assertTrue(raised.isEmpty())
    }

    @Test
    fun aFailingOneEndsAloneAndNothingIsThrown() = runBlocking {
        val warmUps = WarmUps(scope, threadId = { 0 }, raise = { })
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
