package com.whisperbook.modular.ui

/** What the "Who is speaking?" sheet shows for one picked sentence. */
internal data class SpeakerModel(
    val lineId: String,
    val text: String,
    /** Whose voice reads the line now. */
    val current: Speaker,
    val choices: List<SpeakerChoice>,
    /** True when the line has its recording and is read aloud, so listening can start here. */
    val canListenFromHere: Boolean,
    val leftOut: Boolean,
)

internal data class SpeakerChoice(
    /** The Conductor's id for the speaker this choice sets. */
    val id: String,
    val who: Speaker,
    /** True for the speaker the line has now. */
    val selected: Boolean,
)

internal object SpeakerSheet {
    /**
     * The line's own speaker comes first, then the people the listener has met, those who spoke
     * most recently before this line first; the storyteller and "someone else" close the list. The
     * plumbing gives no likelihood for the others, so none is claimed.
     */
    fun build(lineId: String, lines: List<Line>, people: List<Person>): SpeakerModel? {
        val at = lines.indexOfFirst { it.id == lineId }
        if (at < 0) return null
        val line = lines[at]
        val names = people.associate { it.id to it.name }
        val recent =
            lines
                .subList(0, at)
                .asReversed()
                .mapNotNull { it.speakerId }
                .filter { it in names }
                .distinct()
        val current = line.speakerId?.takeIf { it in names }
        val order =
            (listOfNotNull(current) + recent + people.map { it.id }).distinct()
        val choices =
            order.map { SpeakerChoice(it, Speaker.Named(names.getValue(it)), it == line.speakerId) } +
                SpeakerChoice(STORYTELLER, Speaker.Storyteller, line.speakerId == STORYTELLER) +
                SpeakerChoice(
                    SOMEONE_ELSE,
                    Speaker.SomeoneElse,
                    line.speakerId == SOMEONE_ELSE,
                )
        return SpeakerModel(
            lineId = lineId,
            text = line.text.trim(),
            current = Speaker.of(line.speakerId, names),
            choices = choices,
            canListenFromHere = line.recorded && line.included,
            leftOut = !line.included,
        )
    }
}
