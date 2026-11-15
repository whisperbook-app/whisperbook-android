package com.whisperbook.modular.ui

/** The authored story the tests read: "The Long Road", chapter three, "The Crossing". */
internal object SampleStory {
    val chapters =
        listOf("The Quay", "The Ticket", "The Crossing", "The Inn").mapIndexed { index, title ->
            ChapterName("c${index + 1}", title, index)
        }
    val names = chapters.associateBy { it.id }
    val people =
        listOf(Person("elsa", "Elsa", "lyra"), Person("tom", "Tom", "hugo"))
    val peopleNames = people.associate { it.id to it.name }

    fun line(
        n: Int,
        text: String,
        speaker: String = STORYTELLER,
        block: String = "b$n",
        chapter: String = "c3",
        recorded: Boolean = true,
        heard: Boolean = false,
        included: Boolean = true,
        starts: Boolean = false,
        heading: Boolean = false,
        pending: Boolean = false,
        id: String? = "u$n",
    ) =
        Line(
            key = "k$n",
            id = id,
            chapterId = chapter,
            blockId = block,
            text = text,
            speakerId = speaker,
            voiceId = if (speaker == "elsa") "lyra" else if (speaker == "tom") "hugo" else "sol",
            included = included,
            recorded = recorded,
            heard = heard,
            pending = pending,
            heading = heading,
            startsChapter = starts,
        )

    val lines =
        listOf(
            line(0, "The Crossing", block = "h", starts = true, heading = true, heard = true),
            line(1, "The ferry was late, and nobody on the quay seemed to mind.", block = "p1", heard = true),
            line(2, "The rain had stopped an hour before.", block = "p1", heard = true),
            line(3, "“You kept the ticket all this time?”", speaker = "elsa", block = "p2", heard = true),
            line(4, "she asked.", block = "p2"),
            line(5, "“I thought you had thrown it away.”", speaker = "elsa", block = "p2"),
            line(6, "“I keep everything,”", speaker = "elsa", block = "p3"),
            line(7, "Tom said.", block = "p3"),
            line(8, "“That is the whole trouble with me.”", speaker = "tom", block = "p3", recorded = false),
        )

    val playing =
        PlaybackFacts(
            playing = true,
            wantsToPlay = true,
            holdsLine = true,
            ended = false,
            queueReady = true,
            preparing = false,
            refreshing = false,
            pace = 1f,
        )
}
