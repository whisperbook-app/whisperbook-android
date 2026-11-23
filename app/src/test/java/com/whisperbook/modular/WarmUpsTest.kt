package com.whisperbook.modular

import java.util.Collections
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
    /** Every priority set, as (thread, priority). */
    private val set = Collections.synchronizedList(mutableListOf<Pair<Int, Int>>())

    private fun warmUps(thread: Int = 7, own: Int = 3) =
        WarmUps(scope, threadId = { thread }, priorityOf = { own }, setPriority = { t, p -> set.add(t to p) })

    @After fun stop() = scope.cancel()

    /** Waits for the set to end without calling [WarmUps.await], which would make the rest urgent. */
    private suspend fun ended(warmUps: WarmUps) {
        for (i in 0 until 500) if (warmUps.running) delay(10)
        assertFalse(warmUps.running)
    }

    @Test
    fun theyRunOneAfterAnotherAndTheCallerGoesOnWithoutThem() = runBlocking {
        val warmUps = warmUps()
        val order = Collections.synchronizedList(mutableListOf<String>())
        val firstStarted = CountDownLatch(1)
        val release = CountDownLatch(1)
        assertTrue(warmUps.start({ order.add("closure"); firstStarted.countDown(); release.await() }, { order.add("cast") }))
        // start returned while the first still runs, and the second waits for it.
        assertTrue(firstStarted.await(5, TimeUnit.SECONDS))
        delay(100)
        assertTrue(warmUps.running)
        assertEquals(listOf("closure"), order.toList())
        release.countDown()
        warmUps.await()
        assertEquals(listOf("closure", "cast"), order.toList())
    }

    @Test
    fun awaitWaitsForEveryOneLeft() = runBlocking {
        val warmUps = warmUps()
        val release = CountDownLatch(1)
        val ended = AtomicInteger()
        warmUps.start({ release.await(); ended.incrementAndGet() }, { Thread.sleep(50); ended.incrementAndGet() })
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
        val warmUps = warmUps()
        assertEquals(0L, warmUps.await())
        warmUps.start({ })
        warmUps.await()
        assertEquals(0L, warmUps.await())
    }

    @Test
    fun noSecondSetWhileTheFirstStillRuns() = runBlocking {
        val warmUps = warmUps()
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
    fun eachRunsAtBackgroundPriorityAndGivesItsThreadItsOwnBack() = runBlocking {
        val warmUps = warmUps(thread = 7, own = 3)
        warmUps.start({ }, { })
        ended(warmUps)
        assertEquals(listOf(7 to WarmUps.BACKGROUND, 7 to 3, 7 to WarmUps.BACKGROUND, 7 to 3), set.toList())
    }

    @Test
    fun hurryRaisesTheOneRunningButTheNextStillStartsAtBackgroundPriority() = runBlocking {
        val warmUps = warmUps(thread = 7, own = 3)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        warmUps.start({ started.countDown(); release.await() }, { })
        assertTrue(started.await(5, TimeUnit.SECONDS))
        assertTrue(warmUps.hurry())
        release.countDown()
        ended(warmUps)
        assertEquals(
            listOf(7 to WarmUps.BACKGROUND, 7 to WarmUps.NORMAL, 7 to 3, 7 to WarmUps.BACKGROUND, 7 to 3),
            set.toList(),
        )
    }

    @Test
    fun awaitRaisesTheOneRunningAndStartsTheRestAtNormalPriority() = runBlocking {
        val warmUps = warmUps(thread = 7, own = 3)
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        warmUps.start({ started.countDown(); release.await() }, { })
        assertTrue(started.await(5, TimeUnit.SECONDS))
        val waiting = async(Dispatchers.IO) { warmUps.await() }
        // The caller now waits: the one running is raised at once.
        for (i in 0 until 100) if (set.size < 2) delay(10)
        assertEquals(listOf(7 to WarmUps.BACKGROUND, 7 to WarmUps.NORMAL), set.toList())
        release.countDown()
        waiting.await()
        assertEquals(
            listOf(7 to WarmUps.BACKGROUND, 7 to WarmUps.NORMAL, 7 to 3, 7 to WarmUps.NORMAL, 7 to 3),
            set.toList(),
        )
    }

    @Test
    fun aNewSetStartsAtBackgroundPriorityAgainAfterAnAwait() = runBlocking {
        val warmUps = warmUps(thread = 7, own = 3)
        val release = CountDownLatch(1)
        warmUps.start({ release.await() })
        val waiting = async(Dispatchers.IO) { warmUps.await() }
        for (i in 0 until 100) if (set.size < 2) delay(10)
        release.countDown()
        waiting.await()
        set.clear()
        warmUps.start({ })
        ended(warmUps)
        assertEquals(listOf(7 to WarmUps.BACKGROUND, 7 to 3), set.toList())
    }

    @Test
    fun hurryWithNoneRunningRaisesNothing() {
        val warmUps = warmUps()
        assertFalse(warmUps.hurry())
        assertTrue(set.isEmpty())
    }

    @Test
    fun aFailingOneDoesNotStopTheNextAndNothingIsThrown() = runBlocking {
        val warmUps = warmUps()
        val other = AtomicInteger()
        warmUps.start({ error("no file") }, { other.incrementAndGet() })
        warmUps.await()
        assertEquals(1, other.get())
        // The scope is still usable.
        assertTrue(warmUps.start({ other.incrementAndGet() }))
        warmUps.await()
        assertEquals(2, other.get())
    }
}
