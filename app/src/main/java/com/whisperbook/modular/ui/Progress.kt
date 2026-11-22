package com.whisperbook.modular.ui

/** What a long step counts in. */
internal enum class CountUnit {
    Page,
    Chapter,
}

/** A counted step, as the status files give it. */
internal data class ProgressFact(
    val unit: CountUnit?,
    /** Units finished. */
    val done: Long,
    val total: Long,
    /** When this count began, and how many units were already done then. */
    val startedAt: Long,
    val startedDone: Long,
    val now: Long,
    /** The share of the unit being worked on already done, when it is known (a long chapter). */
    val within: Double = 0.0,
)

/** How far a long step has come, and roughly how long is left of it. */
internal data class Progress(
    val unit: CountUnit,
    /** For pages, the pages done; for chapters, the chapter being worked on, from one. */
    val current: Long,
    val total: Long,
    /** Of the whole step, from what is finished and the share of the current unit. */
    val fraction: Float,
    /** Null until enough has been done, for long enough, to say. */
    val minutesLeft: Int?,
) {
    companion object {
        /** Below this, a rate is noise. */
        private const val MIN_MEASURED_MS = 20_000L

        fun of(fact: ProgressFact): Progress? {
            val unit = fact.unit ?: return null
            if (fact.total <= 0) return null
            val done = fact.done.coerceIn(0, fact.total)
            val measured = done - fact.startedDone
            val elapsed = fact.now - fact.startedAt
            val minutesLeft =
                if (measured < 1 || elapsed < MIN_MEASURED_MS || done >= fact.total) null
                else {
                    val left = elapsed.toDouble() / measured * (fact.total - done)
                    Math.ceil(left / 60_000).toInt().coerceAtLeast(1)
                }
            return Progress(
                unit = unit,
                current =
                    if (unit == CountUnit.Chapter) (done + 1).coerceAtMost(fact.total) else done,
                total = fact.total,
                fraction =
                    if (done >= fact.total) 1f
                    else ((done + fact.within.coerceIn(0.0, 1.0)) / fact.total).toFloat(),
                minutesLeft = minutesLeft,
            )
        }
    }
}
