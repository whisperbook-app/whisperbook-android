package com.whisperbook.modular

/**
 * What the preparation worker does while the import worker attributes the next chapter. It used to exit and be
 * started again afterwards, loading its voices again with every per-process cache empty; it now waits, in its
 * process, and goes on with the chapter once its plan is saved (whisperbook-speaker-model, phase 4, step 5).
 */
internal object ChapterHandover {
    sealed interface Next
    data object Wait : Next
    data object Continue : Next
    data class Fail(val message: String) : Next

    const val INTERRUPTED = "Book preparation was interrupted. Import again to resume from verified local artifacts."
    const val ENDED = "This chapter request ended."
    /** How long the import worker may be gone before its plan is seen; saving it comes before it exits. */
    const val GONE_MS = 10_000L

    /**
     * [planned]: the book has the chapter's plan. [state] and [message]: the import attempt's reported state.
     * [terminal]: the attempt has ended. [importRunning]: the import worker is alive; [goneForMs]: for how long
     * it has not been.
     */
    fun next(
        planned: Boolean,
        state: String?,
        message: String?,
        terminal: Boolean,
        importRunning: Boolean,
        goneForMs: Long,
    ): Next = when {
        planned -> Continue
        state == "error" || state == "cancelled" -> Fail(message?.takeIf { it.isNotBlank() } ?: INTERRUPTED)
        terminal -> Fail(ENDED)
        !importRunning && goneForMs >= GONE_MS -> Fail(INTERRUPTED)
        else -> Wait
    }

    /**
     * What the worker checks while it waits: the roots whose verified closure the chapter's first acceptance
     * reads first (`NativeComposition.acceptCharacterProposals`): the book's character [candidates] and, once a
     * cast is accepted ([castRevision] above 0), its [castSnapshot]. The first check in a process hashes and
     * parses every file they lead to, 7–11 s on a phone for a long book; the import adds only the new chapter's
     * files, so after it the same check should cost about what a warm one does, half a second
     * (whisperbook-speaker-model, phase 4, step 5).
     */
    fun <T : Any> warmRoots(candidates: T?, castRevision: Long, castSnapshot: T?): List<T> =
        listOfNotNull(candidates, castSnapshot?.takeIf { castRevision > 0 })
}
