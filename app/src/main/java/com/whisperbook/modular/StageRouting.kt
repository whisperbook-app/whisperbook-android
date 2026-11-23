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
}

/** 5 s, doubling per attempt, capped at 5 min. */
fun StageRouting.backoffMillis(attempt: Int): Long {
    var delay = 5_000L
    repeat(attempt.coerceAtLeast(0)) { delay = minOf(delay * 2, 300_000L) }
    return delay
}
