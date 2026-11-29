package com.whisperbook.modular.ui

import com.whisperbook.modular.SamePerson

/** What "The people in this story" shows: the storyteller, then the people met so far. */
internal data class CastModel(val rows: List<CastRow>)

internal data class CastRow(
    val id: String,
    val who: Speaker,
    /** The name of the voice this person speaks in, when the book knows it. */
    val voiceName: String?,
    val speakingNow: Boolean,
    /** A line of theirs the listener has already heard, to play as a sample of the voice. */
    val sampleLineId: String?,
    /** For a described person ("the doctor") the ranker names: the question whether they are one. */
    val samePerson: SamePerson.Ask? = null,
    /** The described people confirmed onto this one: "Also speaks as ...", with an undo. */
    val alsoSpeaksAs: List<SamePerson.Also> = emptyList(),
)

internal object Cast {
    /**
     * [people] must already be limited to those the listener has met. [voices] maps a voice id to
     * the name the listener sees. [storytellerVoiceId] is the book's main voice.
     */
    fun build(
        people: List<Person>,
        lines: List<Line>,
        voices: Map<String, String>,
        storytellerVoiceId: String?,
        speakingNowId: String?,
        /** Questions by a person's id. */
        asks: Map<String, SamePerson.Ask> = emptyMap(),
        /** Confirmed descriptions by the id of the person's row they were merged into. */
        also: Map<String, List<SamePerson.Also>> = emptyMap(),
    ): CastModel {
        fun sample(speakerId: String) =
            lines.lastOrNull { it.speakerId == speakerId && it.recorded && it.heard && it.id != null }
                ?.id
        fun voiceOf(speakerId: String, chosen: String?) =
            (chosen?.takeIf { it.isNotEmpty() }
                    ?: lines.firstOrNull { it.speakerId == speakerId }?.voiceId)
                ?.let { voices[it] }
        val storyteller =
            CastRow(
                id = STORYTELLER,
                who = Speaker.Storyteller,
                voiceName = voiceOf(STORYTELLER, storytellerVoiceId),
                speakingNow = speakingNowId == STORYTELLER,
                sampleLineId = sample(STORYTELLER),
            )
        return CastModel(
            listOf(storyteller) +
                people.map {
                    CastRow(
                        id = it.id,
                        who = Speaker.Named(it.name),
                        voiceName = voiceOf(it.id, it.voiceId),
                        speakingNow = speakingNowId == it.id,
                        sampleLineId = sample(it.id),
                        samePerson = asks[it.id],
                        alsoSpeaksAs = also[it.id].orEmpty(),
                    )
                }
        )
    }
}
