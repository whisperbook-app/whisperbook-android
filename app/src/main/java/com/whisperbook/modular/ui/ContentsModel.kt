package com.whisperbook.modular.ui

/** What the table of contents shows. */
internal data class ContentsModel(
    val bookTitle: String,
    val rows: List<ContentsRow>,
)

internal data class ContentsRow(
    val id: String,
    /** One-based number shown before the title; null when the chapter's place is unknown. */
    val number: Int?,
    val title: String,
    val state: ChapterState,
)

internal sealed interface ChapterState {
    data object Heard : ChapterState

    /** The listener's bookmark, with what is ready to hear from there. */
    data class Here(val ready: ReadyAudio) : ChapterState

    data object GettingReady : ChapterState

    data object NotReadyYet : ChapterState

    data object PartlyReady : ChapterState

    /** Every line is recorded; the plumbing does not say (or denies) that it was all heard. */
    data object Ready : ChapterState

    data object LeftOut : ChapterState
}

internal object Contents {
    /**
     * [preparingNumber] is the one-based chapter the preparation says it is working on, when it
     * says; otherwise the first chapter still wanting audio from the bookmark on is the one being
     * prepared.
     */
    fun build(
        bookTitle: String,
        chapters: List<Chapter>,
        currentChapterId: String?,
        ready: ReadyAudio,
        preparing: Boolean,
        preparingNumber: Int?,
    ): ContentsModel {
        val here = chapters.indexOfFirst { it.name.id == currentChapterId }
        val wanting = { chapter: Chapter -> chapter.selected && !chapter.ready }
        val next =
            if (!preparing) null
            else
                chapters.firstOrNull {
                    preparingNumber != null && it.name.index == preparingNumber - 1 && wanting(it)
                }
                    ?: chapters.drop(here.coerceAtLeast(0)).firstOrNull(wanting)
                    ?: chapters.firstOrNull(wanting)
        return ContentsModel(
            bookTitle = bookTitle,
            rows =
                chapters.map { chapter ->
                    ContentsRow(
                        id = chapter.name.id,
                        number = chapter.name.index?.plus(1),
                        title = chapter.name.title,
                        state =
                            when {
                                !chapter.selected -> ChapterState.LeftOut
                                chapter.name.id == currentChapterId -> ChapterState.Here(ready)
                                chapter.ready && chapter.heard == true -> ChapterState.Heard
                                chapter.ready -> ChapterState.Ready
                                chapter === next -> ChapterState.GettingReady
                                chapter.begun -> ChapterState.PartlyReady
                                else -> ChapterState.NotReadyYet
                            },
                    )
                },
        )
    }
}
