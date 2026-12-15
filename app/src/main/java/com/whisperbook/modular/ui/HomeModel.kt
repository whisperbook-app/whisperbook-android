package com.whisperbook.modular.ui

/** What "Your stories" shows. */
internal data class HomeModel(
    /** The greeting for this hour of the day, from [greetingFor]. */
    val greeting: String,
    /** The story being read, or null when none is open. */
    val current: CurrentStory?,
    val shelf: List<ShelfStory>,
    val arriving: ArrivingStory?,
    /** True while the app itself is busy opening a file or a link. */
    val opening: Boolean,
)

internal data class CurrentStory(
    val id: String,
    val title: String,
    /** The author the file name gives apart, when it gives one (bookName). */
    val author: String? = null,
    val cloth: Int,
    /** True once the listener has a place in the story: the cover then carries its ribbon. */
    val started: Boolean,
    /** Where the listener is, when known. */
    val chapter: ChapterName?,
    val ready: ReadyAudio,
    /** The story was heard to its end: the listener has no place in it, and may hear it again. */
    val finished: Boolean = false,
    /** While its narration is being prepared: which chapter, of how many. */
    val progress: Progress? = null,
    /** While it is being prepared: the step, in the preparation's own words. */
    val step: String? = null,
    /** The listener paused its preparation (GenerationPause): it waits for Resume. */
    val paused: Boolean = false,
)

internal data class ShelfStory(
    val id: String,
    val title: String,
    val cloth: Int,
    val state: ShelfState,
)

internal sealed interface ShelfState {
    data object NotStarted : ShelfState

    /** Started; [number] is the one-based chapter when the plumbing can name it. */
    data class Reading(val number: Int?) : ShelfState

    /** The plumbing could not be asked about this book. */
    data object Unknown : ShelfState

    /** Heard to its end, by the Conductor's own word. */
    data object Finished : ShelfState

    val started: Boolean
        get() = this is Reading
}

/** A book on the shelf other than the open one, with what the plumbing says about its place. */
internal data class ShelfFact(
    val id: String,
    val name: String,
    /** Null when the place could not be read. */
    val started: Boolean?,
    val chapterIndex: Int?,
    /** The title the book's own text gives; null when it gives none. */
    val title: String? = null,
    /** The Conductor says the story stands at its end (`playback_ended` in the book's head). */
    val finished: Boolean = false,
)

/** A document import in progress, stopped or failed, in the plumbing's own words. */
internal data class ArrivingStory(
    val attemptId: String,
    val title: String,
    /** What is happening, as the import reports it. */
    val happening: String,
    val state: ArrivalState,
    /** How far the current step has come, when it can be counted (pages, then chapters). */
    val progress: Progress?,
    val canRetry: Boolean,
) {
    val fraction: Float?
        get() = progress?.fraction
}

internal enum class ArrivalState { Working, Stopped, Failed }

/** The import status file's fields, as the plumbing writes them. */
internal data class ImportFact(
    val attemptId: String,
    val name: String,
    val state: String,
    val message: String,
    val phase: String,
    val mediaType: String,
    val done: Long,
    val total: Long,
    val retryAvailable: Boolean,
    /** The step's own count, when the import writes one. */
    val count: ProgressFact? = null,
)

internal object Home {
    fun arriving(fact: ImportFact?): ArrivingStory? {
        if (fact == null || fact.state !in setOf("queued", "preparing", "waiting", "error", "cancelled"))
            return null
        val working = fact.state in setOf("queued", "preparing", "waiting")
        val countsPages =
            working &&
                fact.phase == "document.extract" &&
                fact.mediaType == "application/pdf" &&
                fact.total > 0
        val progress =
            when {
                !working -> null
                fact.count != null -> Progress.of(fact.count)
                countsPages ->
                    Progress.of(ProgressFact(CountUnit.Page, fact.done, fact.total, 0, 0, 0))
                else -> null
            }
        return ArrivingStory(
            attemptId = fact.attemptId,
            title = storyTitle(fact.name, null),
            happening = fact.message.ifBlank { "Starting local import" },
            state =
                when {
                    working -> ArrivalState.Working
                    fact.state == "cancelled" -> ArrivalState.Stopped
                    else -> ArrivalState.Failed
                },
            progress = progress,
            canRetry = !working && fact.retryAvailable,
        )
    }

    fun build(
        hour: Int,
        currentId: String?,
        currentName: String?,
        started: Boolean,
        currentTitle: String? = null,
        chapter: ChapterName?,
        ready: ReadyAudio,
        shelf: List<ShelfFact>,
        import: ImportFact?,
        opening: Boolean,
        finished: Boolean = false,
        progress: Progress? = null,
        step: String? = null,
        paused: Boolean = false,
    ): HomeModel =
        HomeModel(
            greeting = greetingFor(hour),
            current =
                if (currentId == null || currentName == null) null
                else
                    CurrentStory(
                        id = currentId,
                        title = storyTitle(currentName, currentTitle),
                        author = storyAuthor(currentName, currentTitle),
                        cloth = clothFor(currentId),
                        started = started && !finished,
                        chapter = chapter.takeUnless { finished },
                        ready = ready,
                        finished = finished,
                        progress = progress.takeUnless { finished },
                        step = step?.takeIf { progress != null && !finished && it.isNotBlank() },
                        paused = paused && !finished,
                    ),
            shelf =
                shelf
                    .filter { it.id != currentId }
                    .map {
                        ShelfStory(
                            id = it.id,
                            title = storyTitle(it.name, it.title),
                            cloth = clothFor(it.id),
                            state =
                                when {
                                    it.finished -> ShelfState.Finished
                                    it.started == null -> ShelfState.Unknown
                                    it.started -> ShelfState.Reading(it.chapterIndex?.plus(1))
                                    else -> ShelfState.NotStarted
                                },
                        )
                    },
            arriving = arriving(import),
            opening = opening,
        )
}
