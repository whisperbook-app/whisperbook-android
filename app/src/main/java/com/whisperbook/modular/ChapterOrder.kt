package com.whisperbook.modular

/** Selection/order of already validated public chapter identities, without processor inference. */
internal object ChapterOrder {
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
