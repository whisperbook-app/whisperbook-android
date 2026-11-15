package com.whisperbook.modular

/** Selection/order of already validated public chapter identities, without processor inference. */
internal object ChapterOrder {
    fun nextUnscripted(
        order: List<String>,
        attributed: Set<String>,
        scripted: Set<String>,
        selected: Set<String>?,
        requested: String?,
        current: String?,
    ): String? {
        val at = current?.let { order.indexOf(it).coerceAtLeast(0) } ?: 0
        return nextPending(order.drop(at) + order.take(at), attributed - scripted, selected, requested)
    }

    fun workPrecedesPlan(order: List<String>, current: String?, candidate: String?, missing: Set<String>): Boolean {
        val at = current?.let { order.indexOf(it).coerceAtLeast(0) } ?: 0
        val rotated = order.drop(at) + order.take(at)
        val candidateAt = candidate?.let { rotated.indexOf(it) } ?: rotated.size
        return missing.any { rotated.indexOf(it) in 0 until candidateAt }
    }

    fun nextPending(
        order: List<String>,
        pending: Set<String>,
        selected: Set<String>?,
        requested: String?,
    ): String? {
        val eligible = order.filter { it in pending && (selected == null || it in selected) }
        return requested?.takeIf { it in eligible } ?: eligible.firstOrNull()
    }

    fun crossesUnprepared(
        order: List<String>,
        scripted: Set<String>,
        selected: Set<String>?,
        from: Int,
        to: Int,
    ): Boolean =
        from >= 0 &&
            to > from + 1 &&
            (from + 1 until to).any { index ->
                val chapter = order[index]
                (selected == null || chapter in selected) && chapter !in scripted
            }
}
