package com.whisperbook.modular.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.whisperbook.modular.R

/** Turns what the models say into the design's words, from the string resources. */
internal object Wording {
    enum class ReadyPlace { Home, Player, Contents }

    @Composable
    fun ready(ready: ReadyAudio, place: ReadyPlace): String =
        when (ready) {
            is ReadyAudio.Minutes ->
                pluralStringResource(
                    when (place) {
                        ReadyPlace.Home ->
                            if (ready.atLeast) R.plurals.ready_home_at_least
                            else R.plurals.ready_home
                        ReadyPlace.Player ->
                            if (ready.atLeast) R.plurals.ready_player_at_least
                            else R.plurals.ready_player
                        ReadyPlace.Contents ->
                            if (ready.atLeast) R.plurals.ready_contents_at_least
                            else R.plurals.ready_contents
                    },
                    ready.minutes,
                    if (ready.atLeast) Numbers.words(ready.minutes)
                    else Numbers.sentenceWords(ready.minutes),
                )
            ReadyAudio.UnderAMinute ->
                stringResource(
                    when (place) {
                        ReadyPlace.Home -> R.string.ready_home_under
                        ReadyPlace.Player -> R.string.ready_player_under
                        ReadyPlace.Contents -> R.string.ready_contents_under
                    }
                )
            ReadyAudio.Preparing ->
                stringResource(
                    when (place) {
                        ReadyPlace.Home -> R.string.ready_home_preparing
                        ReadyPlace.Player -> R.string.ready_player_preparing
                        ReadyPlace.Contents -> R.string.ready_contents_preparing
                    }
                )
            ReadyAudio.None ->
                stringResource(
                    when (place) {
                        ReadyPlace.Home -> R.string.ready_home_none
                        ReadyPlace.Player -> R.string.ready_player_none
                        ReadyPlace.Contents -> R.string.ready_contents_none
                    }
                )
        }

    /** "Chapter three", or "Chapter 120" past ninety-nine. */
    @Composable
    fun chapterNumber(number: Int): String =
        stringResource(R.string.chapter_number, Numbers.words(number))

    /** "Chapter three, The Crossing"; the title alone when it already gives the number. */
    @Composable
    fun chapterLine(chapter: ChapterName): String {
        val number = chapter.index?.plus(1)
        return if (number == null || Reading.titleGivesNumber(chapter.title) || chapter.title.isBlank())
            chapter.title.ifBlank { number?.let { chapterNumber(it) }.orEmpty() }
        else stringResource(R.string.chapter_and_title, chapterNumber(number), chapter.title)
    }

    /** The speaker's name at the start of a sentence: "Elsa", "The storyteller", "Someone". */
    @Composable
    fun name(who: Speaker): String =
        when (who) {
            Speaker.Storyteller -> stringResource(R.string.the_storyteller)
            Speaker.SomeoneElse -> stringResource(R.string.someone)
            is Speaker.Named -> who.name
        }

    /** The name as a choice in a list: "Someone else" rather than "Someone". */
    @Composable
    fun choice(who: Speaker): String =
        if (who == Speaker.SomeoneElse) stringResource(R.string.someone_else) else name(who)

    /** "Elsa’s", "the storyteller’s" (or "The storyteller’s" when it starts a line). */
    @Composable
    fun possessive(who: Speaker, capital: Boolean = false): String =
        when (who) {
            Speaker.Storyteller ->
                stringResource(
                    if (capital) R.string.storyteller_possessive_capital
                    else R.string.storyteller_possessive
                )
            else -> stringResource(R.string.possessive, name(who))
        }

    /** How far into the chapter, in whole minutes and words: "Four minutes in". */
    @Composable
    fun heard(milliseconds: Long): String {
        val minutes = (milliseconds / 60_000).toInt()
        return if (minutes < 1) stringResource(R.string.player_heard_under)
        else pluralStringResource(R.plurals.player_heard, minutes, Numbers.sentenceWords(minutes))
    }

    /** A time on the sleep dial in words: "twenty minutes", and "an hour" for sixty. */
    @Composable
    fun sleepSpan(minutes: Int): String =
        if (minutes == SleepDial.HOUR_MINUTES) stringResource(R.string.sleep_span_hour)
        else pluralStringResource(R.plurals.sleep_span, minutes, Numbers.words(minutes))

    @Composable
    fun playerVoice(voice: PlayerVoice): String =
        when (voice) {
            is PlayerVoice.Speaking -> stringResource(R.string.is_speaking, name(voice.who))
            is PlayerVoice.Next -> stringResource(R.string.speaks_next, name(voice.who))
            PlayerVoice.Waiting -> stringResource(R.string.player_waiting)
            PlayerVoice.ReadyToListen -> stringResource(R.string.player_ready)
            PlayerVoice.Quiet -> stringResource(R.string.player_quiet)
            PlayerVoice.Finished -> stringResource(R.string.player_finished)
        }

    /** The short state at the end of a shelf row; null when the plumbing could not say. */
    @Composable
    fun shelfState(state: ShelfState): String? =
        when (state) {
            ShelfState.NotStarted -> stringResource(R.string.shelf_not_started)
            is ShelfState.Reading ->
                state.number?.let { stringResource(R.string.shelf_chapter, Numbers.words(it)) }
                    ?: stringResource(R.string.shelf_started)
            ShelfState.Unknown -> null
            ShelfState.Finished -> stringResource(R.string.shelf_finished)
        }

    /** A chapter's state in words, as Contents shows it. */
    @Composable
    fun chapterState(state: ChapterState): String =
        when (state) {
            ChapterState.Heard -> stringResource(R.string.state_heard)
            is ChapterState.Here -> stringResource(R.string.you_are_here)
            ChapterState.GettingReady -> stringResource(R.string.state_getting_ready)
            ChapterState.NotReadyYet -> stringResource(R.string.state_not_ready)
            ChapterState.PartlyReady -> stringResource(R.string.state_partly_ready)
            ChapterState.Ready -> stringResource(R.string.state_ready)
            ChapterState.LeftOut -> stringResource(R.string.state_left_out)
        }

    /** "Page 120 of 2390", "Chapter 3 of 36". */
    @Composable
    fun count(progress: Progress): String =
        stringResource(
            when (progress.unit) {
                CountUnit.Page -> R.string.arriving_pages
                CountUnit.Chapter -> R.string.count_chapters
            },
            progress.current,
            progress.total,
        )

    /** "about forty minutes left", "about two hours left"; null when it cannot be said yet. */
    @Composable
    fun timeLeft(minutes: Int?): String? =
        when {
            minutes == null -> null
            minutes < 1 -> stringResource(R.string.time_left_under)
            minutes < 90 -> pluralStringResource(R.plurals.time_left_minutes, minutes, Numbers.words(minutes))
            else -> {
                val hours = Math.round(minutes / 60.0).toInt()
                pluralStringResource(R.plurals.time_left_hours, hours, Numbers.words(hours))
            }
        }

    /**
     * "Female voice · mid pitch · even pace": what was measured of a voice ([VoiceNames]); null for a
     * voice whose gender was not measured (Piper's), which keeps its engine line instead.
     */
    @Composable
    fun voiceTraits(named: VoiceNames.Named): String? {
        val gender = named.gender ?: return null
        val parts =
            listOfNotNull(
                stringResource(
                    when (gender) {
                        VoiceNames.Gender.Female -> R.string.voice_female
                        VoiceNames.Gender.Male -> R.string.voice_male
                    }
                ),
                named.pitch?.let {
                    stringResource(
                        when (it) {
                            VoiceNames.Pitch.Deep -> R.string.voice_pitch_deep
                            VoiceNames.Pitch.Lower -> R.string.voice_pitch_lower
                            VoiceNames.Pitch.Middle -> R.string.voice_pitch_middle
                            VoiceNames.Pitch.Higher -> R.string.voice_pitch_higher
                            VoiceNames.Pitch.High -> R.string.voice_pitch_high
                        }
                    )
                },
                named.pace?.let {
                    stringResource(
                        when (it) {
                            VoiceNames.Pace.Unhurried -> R.string.voice_pace_unhurried
                            VoiceNames.Pace.Even -> R.string.voice_pace_even
                            VoiceNames.Pace.Brisk -> R.string.voice_pace_brisk
                        }
                    )
                },
            )
        return parts.joinToString(" · ")
    }

    /** "Getting ready · chapter 4 of 8 · about forty-five minutes left": narration, on the shelf. */
    @Composable
    fun gettingReady(progress: Progress): String {
        val what = stringResource(R.string.ready_player_preparing_count, progress.current, progress.total)
        return timeLeft(progress.minutesLeft)?.let { stringResource(R.string.count_and_time, what, it) }
            ?: what
    }

    /** The count, and the time left beside it when known: "Chapter 3 of 36 · about forty minutes left". */
    @Composable
    fun countLine(progress: Progress): String {
        val count = count(progress)
        return timeLeft(progress.minutesLeft)?.let { stringResource(R.string.count_and_time, count, it) }
            ?: count
    }
}
