package com.whisperbook.modular

/** Where a stage of a book runs right now. */
enum class Where {
    LOCAL,
    REMOTE,
    WAIT,
}

object StageRouting {
    fun where(
        stage: Stage,
        route: StageRoute,
        localCapable: Boolean,
        serverReachable: Boolean,
        serverHolds: Boolean,
    ): Where =
        when {
            stage !in route.remote -> Where.LOCAL
            serverReachable && serverHolds -> Where.REMOTE
            localCapable -> Where.LOCAL
            else -> Where.WAIT
        }

    /**
     * Where a step runs that uses what an earlier step of the same passage made at [madeAt] (null:
     * nothing yet), when on its own it would run at [alone]. Voice's synthesis prepares the passage
     * again and refuses a render request that differs from its own, so a request one Voice made is
     * never handed to another: the step runs where its input was made, or waits for it there. Null
     * when it can do neither: the passage starts again where it runs now.
     */
    fun continuing(madeAt: Where?, alone: Where): Where? =
        when {
            madeAt == null || madeAt == alone -> alone
            madeAt == Where.LOCAL -> Where.LOCAL
            alone == Where.WAIT -> Where.WAIT
            else -> null
        }
}

/** 5 s, doubling per attempt, capped at 5 min. */
fun StageRouting.backoffMillis(attempt: Int): Long {
    var delay = 5_000L
    repeat(attempt.coerceAtLeast(0)) { delay = minOf(delay * 2, 300_000L) }
    return delay
}
