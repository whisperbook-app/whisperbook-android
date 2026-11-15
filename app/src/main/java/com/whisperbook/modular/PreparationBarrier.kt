package com.whisperbook.modular

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.supervisorScope

/** Joins two prepared native calls before the caller can coordinate or adopt either result. */
internal object PreparationBarrier {
    /** The caller supplies a fresh scope check; neither branch owns coordinator validation. */
    suspend fun <A, B> joinScoped(
        validate: () -> Unit,
        first: () -> A,
        second: () -> B,
    ): Pair<A, B> {
        currentCoroutineContext().ensureActive()
        validate()
        val results = join(first, second)
        currentCoroutineContext().ensureActive()
        validate()
        return results
    }

    suspend fun <A, B> join(first: () -> A, second: () -> B): Pair<A, B> = supervisorScope {
        // Capture operation failures so neither branch cancels its native sibling. The scope
        // still owns both blocking calls and waits for their exit on external cancellation.
        val firstCall = async(Dispatchers.IO) { runCatching { first() } }
        val secondCall = async(Dispatchers.IO) { runCatching { second() } }
        val firstResult = firstCall.await()
        val secondResult = secondCall.await()
        currentCoroutineContext().ensureActive()
        // Failure priority follows the declared branches, independently of completion order.
        firstResult.getOrThrow() to secondResult.getOrThrow()
    }
}
