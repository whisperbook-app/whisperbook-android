package com.whisperbook.modular

/** Scheduling over immutable authority-verified manifest ranges; this never invents coverage. */
internal object WindowGapOrder {
    data class Range(val start: Long, val end: Long)
    data class Gap(val start: Long, val maximumUtterances: Int)

    fun nextGap(acceptedThrough: Long, total: Long?, from: Long?, ranges: Sequence<Range>): Gap? {
        require(acceptedThrough >= 0 && (total == null || total >= acceptedThrough))
        require(from == null || from >= 0)
        var start = maxOf(acceptedThrough, from ?: 0)
        var limit = total ?: Long.MAX_VALUE
        var previousEnd = 0L
        for (range in ranges) {
            require(range.start >= previousEnd && range.end >= range.start)
            previousEnd = range.end
            if (range.start == range.end) continue
            if (range.end <= start) continue
            if (range.start > start) {
                limit = minOf(limit, range.start)
                break
            }
            start = range.end
        }
        if (start >= limit) return null
        return Gap(start, minOf(64L, limit - start).toInt())
    }

    fun chapterOrder(order: List<String>, current: String?, forwardExhausted: Boolean): List<String> {
        val index = current?.let { order.indexOf(it) } ?: -1
        if (index < 0) return order
        val at = index + if (forwardExhausted) 1 else 0
        return order.drop(at) + order.take(at)
    }

    /** Existing immediate work wins over ahead planning; a real waiting gap wins over rear work. */
    fun planBeforeWork(hasWork: Boolean, requestedPrefixMissing: Boolean, waitingGap: Boolean): Boolean =
        !hasWork || requestedPrefixMissing || waitingGap
}
