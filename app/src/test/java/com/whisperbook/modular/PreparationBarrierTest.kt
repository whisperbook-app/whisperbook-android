package com.whisperbook.modular

import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.*
import org.junit.Test

class PreparationBarrierTest {
    @Test
    fun bothNativeCallsStartConcurrentlyAndTheCoordinatorWaitsForTheHeldSecond() = runBlocking {
        val started = CountDownLatch(2)
        val first = NativeGate(started)
        val second = NativeGate(started)
        val coordinated = AtomicBoolean(false)
        val work =
            async(Dispatchers.Default) {
                PreparationBarrier.join({ first.call { "first" } }, { second.call { 42 } }).also {
                    coordinated.set(true)
                }
            }
        try {
            await(started, "Both blocking calls must start before either is released")
            first.release()
            await(first.finished, "The first native call must finish")
            assertFalse(work.isCompleted)
            assertFalse(coordinated.get())
            second.release()
            assertEquals("first" to 42, withTimeout(5_000) { work.await() })
            assertTrue(coordinated.get())
            assertEquals(0L, second.finished.count)
        } finally {
            cleanup(work, first, second)
        }
    }

    @Test
    fun firstFailureIsReportedOnlyAfterTheSuccessfulSecondNativeCallFinishes() = runBlocking {
        val started = CountDownLatch(2)
        val first = NativeGate(started)
        val second = NativeGate(started)
        val failure = IllegalStateException("first native failure")
        val coordinated = AtomicBoolean(false)
        val work =
            async(Dispatchers.Default) {
                runCatching {
                    PreparationBarrier.join(
                            { first.call { throw failure } },
                            { second.call { "second" } },
                        )
                        .also { coordinated.set(true) }
                }
            }
        try {
            await(started, "Both calls must start")
            first.release()
            await(first.finished, "The failed first call must exit")
            assertFalse(
                "A first failure cannot orphan or cancel the held native sibling",
                work.isCompleted,
            )
            assertEquals(1L, second.finished.count)
            second.release()
            val actual = withTimeout(5_000) { work.await() }.exceptionOrNull()
            assertEquals(failure.javaClass, actual?.javaClass)
            assertEquals(failure.message, actual?.message)
            assertEquals(0L, second.finished.count)
            assertFalse(coordinated.get())
        } finally {
            cleanup(work, first, second)
        }
    }

    @Test
    fun firstClosureFailureWinsEvenWhenTheSecondClosureFailsFirst() = runBlocking {
        val started = CountDownLatch(2)
        val first = NativeGate(started)
        val second = NativeGate(started)
        val firstFailure = IllegalArgumentException("declared first failure")
        val secondFailure = IllegalStateException("earlier second failure")
        val completionOrder = ConcurrentLinkedQueue<String>()
        val work =
            async(Dispatchers.Default) {
                runCatching {
                    PreparationBarrier.join(
                        {
                            first.call {
                                completionOrder.add("first")
                                throw firstFailure
                            }
                        },
                        {
                            second.call {
                                completionOrder.add("second")
                                throw secondFailure
                            }
                        },
                    )
                }
            }
        try {
            await(started, "Both calls must start")
            second.release()
            await(second.finished, "The second failure must happen first")
            assertFalse(work.isCompleted)
            first.release()
            val actual = withTimeout(5_000) { work.await() }.exceptionOrNull()
            assertEquals(firstFailure.javaClass, actual?.javaClass)
            assertEquals(firstFailure.message, actual?.message)
            assertNotEquals(secondFailure.message, actual?.message)
            assertEquals(listOf("second", "first"), completionOrder.toList())
            assertEquals(0L, first.finished.count)
            assertEquals(0L, second.finished.count)
        } finally {
            cleanup(work, first, second)
        }
    }

    @Test
    fun externalCancellationWaitsForTheBlockedNativeSiblingAndPreventsCoordination() = runBlocking {
        val started = CountDownLatch(2)
        val first = NativeGate(started)
        val second = NativeGate(started)
        val coordinated = AtomicBoolean(false)
        val work =
            launch(Dispatchers.Default) {
                PreparationBarrier.join({ first.call { 1 } }, { second.call { 2 } })
                coordinated.set(true)
            }
        try {
            await(started, "Both calls must be executing before cancellation")
            first.release()
            await(first.finished, "The first call must finish before cancellation")
            work.cancel()
            assertTrue(work.isCancelled)
            assertNull(
                "Cancellation must not report the scope joined while native work is blocked",
                withTimeoutOrNull(150) {
                    work.join()
                    true
                },
            )
            assertFalse(work.isCompleted)
            assertEquals(1L, second.finished.count)
            second.release()
            withTimeout(5_000) { work.join() }
            assertEquals(0L, second.finished.count)
            assertFalse(coordinated.get())
        } finally {
            cleanup(work, first, second)
        }
    }

    @Test
    fun cancellationAfterBothNativeCallsFinishBeforeCoordinatorResumePreventsAdoption() {
        val dispatcher = QueuedDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val started = CountDownLatch(2)
        val first = NativeGate(started)
        val second = NativeGate(started)
        val adopted = AtomicBoolean(false)
        val work =
            scope.launch {
                PreparationBarrier.join({ first.call { "first" } }, { second.call { "second" } })
                adopted.set(true)
            }
        try {
            dispatcher.runOne()
            await(started, "Both native calls must start before coordinator execution is held")
            first.release()
            second.release()
            await(first.finished, "First native work must finish before cancellation")
            await(second.finished, "Second native work must finish before cancellation")
            assertFalse("The coordinator dispatcher has not resumed", adopted.get())
            work.cancel()
            dispatcher.runUntil { work.isCompleted }
            assertTrue(work.isCancelled)
            assertFalse(adopted.get())
        } finally {
            first.release()
            second.release()
            scope.cancel()
            dispatcher.runUntil { work.isCompleted }
        }
    }

    @Test
    fun initiallyStaleScopeDispatchesNeitherNativeBranch() = runBlocking {
        val stale = IllegalStateException("book already changed")
        val validations = AtomicInteger(0)
        val started = AtomicInteger(0)
        val adopted = AtomicBoolean(false)
        val result = runCatching {
            PreparationBarrier.joinScoped(
                    validate = {
                        validations.incrementAndGet()
                        throw stale
                    },
                    first = {
                        started.incrementAndGet()
                        "first"
                    },
                    second = {
                        started.incrementAndGet()
                        "second"
                    },
                )
                .also { adopted.set(true) }
        }
        assertSame(stale, result.exceptionOrNull())
        assertEquals(1, validations.get())
        assertEquals(0, started.get())
        assertFalse(adopted.get())
    }

    @Test
    fun bookChangeWhileBothNativeCallsAreBlockedRejectsTheirJoinedResults() = runBlocking {
        val currentBook = AtomicReference("original-book")
        val stale = IllegalStateException("book changed during native work")
        val validations = AtomicInteger(0)
        val started = CountDownLatch(2)
        val first = NativeGate(started)
        val second = NativeGate(started)
        val adopted = AtomicBoolean(false)
        val work =
            async(Dispatchers.Default) {
                runCatching {
                    PreparationBarrier.joinScoped(
                            validate = {
                                validations.incrementAndGet()
                                if (currentBook.get() != "original-book") throw stale
                            },
                            first = { first.call { "first" } },
                            second = { second.call { "second" } },
                        )
                        .also { adopted.set(true) }
                }
            }
        try {
            await(started, "Both native calls must start under the original book")
            assertEquals(1, validations.get())
            currentBook.set("different-book")
            first.release()
            await(first.finished, "First native work must finish under the stale book")
            assertFalse(work.isCompleted)
            assertEquals(1, validations.get())
            second.release()
            assertSame(stale, withTimeout(5_000) { work.await() }.exceptionOrNull())
            assertEquals(0L, second.finished.count)
            assertEquals(2, validations.get())
            assertFalse(adopted.get())
        } finally {
            cleanup(work, first, second)
        }
    }

    @Test
    fun scopedValidationReadsTheFreshRevisionAfterNativeCompletionBeforeCoordination() {
        val dispatcher = QueuedDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        val revision = AtomicLong(7)
        val observedRevisions = ConcurrentLinkedQueue<Long>()
        val stale = IllegalStateException("revision changed before coordination")
        val result = AtomicReference<Throwable?>()
        val started = CountDownLatch(2)
        val first = NativeGate(started)
        val second = NativeGate(started)
        val adopted = AtomicBoolean(false)
        val work =
            scope.launch {
                val outcome = runCatching {
                    PreparationBarrier.joinScoped(
                            validate = {
                                val fresh = revision.get()
                                observedRevisions.add(fresh)
                                if (fresh != 7L) throw stale
                            },
                            first = { first.call { 1 } },
                            second = { second.call { 2 } },
                        )
                        .also { adopted.set(true) }
                }
                result.set(outcome.exceptionOrNull())
            }
        try {
            dispatcher.runOne()
            await(started, "Both calls must start at the initial revision")
            first.release()
            second.release()
            await(first.finished, "First native work must finish before the revision changes")
            await(second.finished, "Second native work must finish before the revision changes")
            revision.set(8)
            dispatcher.runUntil { work.isCompleted }
            assertSame(stale, result.get())
            assertEquals(listOf(7L, 8L), observedRevisions.toList())
            assertFalse(adopted.get())
        } finally {
            first.release()
            second.release()
            scope.cancel()
            dispatcher.runUntil { work.isCompleted }
        }
    }

    private class NativeGate(private val started: CountDownLatch) {
        private val released = CountDownLatch(1)
        val finished = CountDownLatch(1)

        fun release() {
            released.countDown()
        }

        fun <T> call(action: () -> T): T {
            started.countDown()
            try {
                check(released.await(10, TimeUnit.SECONDS)) {
                    "Native test closure was not released"
                }
                return action()
            } finally {
                finished.countDown()
            }
        }
    }

    /** Hold coordinator resumptions while real IO-dispatched native closures finish. */
    private class QueuedDispatcher : CoroutineDispatcher() {
        private val tasks = LinkedBlockingQueue<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            tasks.add(block)
        }

        fun runOne() {
            checkNotNull(tasks.poll(5, TimeUnit.SECONDS)) { "Coordinator was not dispatched" }.run()
        }

        fun runUntil(complete: () -> Boolean) {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (!complete() && System.nanoTime() < deadline) {
                tasks.poll(20, TimeUnit.MILLISECONDS)?.run()
            }
            check(complete()) { "Coordinator failed to join its native calls" }
        }
    }

    private suspend fun cleanup(work: Job, first: NativeGate, second: NativeGate) {
        first.release()
        second.release()
        work.cancel()
        withContext(NonCancellable) { withTimeout(5_000) { work.join() } }
        await(first.finished, "First native test closure must not outlive cleanup")
        await(second.finished, "Second native test closure must not outlive cleanup")
    }

    private fun await(latch: CountDownLatch, message: String) {
        assertTrue(message, latch.await(5, TimeUnit.SECONDS))
    }
}
