package com.whisperbook.modular.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import com.whisperbook.modular.R

/** What the listener can do on the reading page. */
internal class ReadingActions(
    val onBack: () -> Unit,
    val onContents: () -> Unit,
    val onPeople: () -> Unit,
    /** The story's own page: its narration, chapters, changes and parts. */
    val onBook: () -> Unit,
    /** Touch and hold on a sentence that has a narration span. */
    val onPickLine: (String) -> Unit,
    /** Touch and hold on text whose chapter is not planned yet. */
    val onPendingText: (String) -> Unit,
    /** Touch and hold on text that has no narration span. */
    val onPlainText: () -> Unit,
    val onPlayer: () -> Unit,
    /** Tap on "X is speaking": the visible way to the speaker sheet, for the current sentence. */
    val onSpeaker: () -> Unit,
    val onPace: () -> Unit,
    val onReadOn: () -> Unit,
    val onReturn: () -> Unit,
)

/**
 * A chapter being read: plain book text with the sentence being spoken in the strongest ink and a
 * mark in the margin beside it, and the player row under a hairline. [markedLineId] is the spoken
 * sentence, or the picked one while the speaker sheet is open.
 */
@Composable
internal fun ReadingScreen(
    model: ReadingModel,
    markedLineId: String?,
    listState: LazyListState,
    /** More of the book follows this part and can be opened. */
    canReadOn: Boolean,
    /** The part shown is not the one the listener is hearing. */
    away: Boolean,
    /** A sheet is up over the page: the text may scroll further, to bring a sentence above it. */
    underSheet: Boolean,
    actions: ReadingActions,
    notice: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxSize().background(wb.bg).windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(
            Modifier.fillMaxWidth()
                .heightIn(min = Measure.TopBar)
                .padding(start = Measure.TopBarStart, end = Measure.TopBarEnd),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            BackButton(stringResource(R.string.back_to_stories), actions.onBack)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Measure.GapSmall),
            ) {
                PlainLink(stringResource(R.string.contents), actions.onContents, side = Measure.TopLinkSide)
                PlainLink(stringResource(R.string.people), actions.onPeople, side = Measure.TopLinkSide)
                PlainLink(stringResource(R.string.this_story), actions.onBook, side = Measure.TopLinkSide)
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(
                Modifier.fillMaxSize(),
                state = listState,
                contentPadding =
                    PaddingValues(
                        start = Measure.TextStart,
                        end = Measure.TextEnd,
                        bottom = if (underSheet) Measure.SheetClearance else Measure.GapSection,
                    ),
                verticalArrangement = Arrangement.spacedBy(Measure.GapParagraph),
            ) {
                if (away)
                    item(key = "return") {
                        QuietLink(stringResource(R.string.back_to_listening), actions.onReturn)
                    }
                items(model.items, key = { it.key }) { item ->
                    when (item) {
                        is ChapterOpener -> Opener(item, markedLineId, actions)
                        is Paragraph -> ParagraphText(item, markedLineId, actions)
                    }
                }
                if (canReadOn)
                    item(key = "read-on") {
                        QuietLink(stringResource(R.string.read_on), actions.onReadOn)
                    }
            }
            Box(
                Modifier.align(Alignment.BottomCenter)
                    .padding(horizontal = Measure.PlayerSide, vertical = Measure.GapItem)
            ) {
                notice()
            }
        }
        Player(model.player, actions)
    }
}

/** The margin mark, centred on the first line of the characters from [start]. */
private fun Modifier.spokenMark(layout: TextLayoutResult?, start: Int, color: Color) = drawBehind {
    val result = layout ?: return@drawBehind
    if (start !in 0 until result.layoutInput.text.length) return@drawBehind
    val line = result.getLineForOffset(start)
    val top = result.getLineTop(line)
    val height = Measure.MarkLine.toPx()
    drawRoundRect(
        color,
        topLeft =
            Offset(
                -Measure.MarkOutset.toPx(),
                top + (result.getLineBottom(line) - top - height) / 2,
            ),
        size = Size(Measure.MarkWidth.toPx(), height),
        cornerRadius = CornerRadius(Measure.MarkRadius.toPx()),
    )
}

/** The head of a chapter: its number in words, then its title, both set to the left. */
@Composable
private fun Opener(opener: ChapterOpener, markedLineId: String?, actions: ReadingActions) {
    val marked = opener.lineId != null && opener.lineId == markedLineId
    val accent = wb.accent
    val haptics = LocalHapticFeedback.current
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val pick by rememberUpdatedState(actions.onPickLine)
    val chooseLabel = stringResource(R.string.choose_speaker_action)
    Column(
        Modifier.fillMaxWidth().padding(top = Measure.HeaderTop, bottom = Measure.OpenerBottom),
        verticalArrangement = Arrangement.spacedBy(Measure.GapText),
    ) {
        opener.number?.let { Text(Wording.chapterNumber(it), style = Type.Label, color = wb.soft) }
        Text(
            opener.title,
            style = Type.Display,
            color = wb.ink,
            onTextLayout = { layout = it },
            modifier =
                Modifier.fillMaxWidth()
                    .then(if (marked) Modifier.spokenMark(layout, 0, accent) else Modifier)
                    .semantics {
                        heading()
                        opener.lineId?.let { id ->
                            onLongClick(chooseLabel) {
                                pick(id)
                                true
                            }
                        }
                    }
                    .pointerInput(opener.lineId) {
                        detectTapGestures(
                            onLongPress = {
                                opener.lineId?.let { id ->
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    pick(id)
                                }
                            }
                        )
                    },
        )
    }
}

/**
 * One paragraph of book text, made of the sentences it is spoken in. The sentence being spoken is
 * set in the theme's `ink`; everything else in the theme's `text`. The margin mark sits beside the
 * spoken sentence's first line, so the place is not told by colour alone. A sentence left out of
 * the reading is struck through.
 */
@Composable
private fun ParagraphText(paragraph: Paragraph, markedLineId: String?, actions: ReadingActions) {
    val spoken = wb.ink
    val unspoken = wb.text
    val accent = wb.accent
    val haptics = LocalHapticFeedback.current
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val current by rememberUpdatedState(actions)
    val starts =
        remember(paragraph) {
            var at = 0
            paragraph.sentences.map { sentence ->
                at.also { at += sentence.text.length + 1 }
            }
        }
    val markedAt =
        paragraph.sentences.indexOfFirst { it.id != null && it.id == markedLineId }
    val annotated = buildAnnotatedString {
        paragraph.sentences.forEachIndexed { index, sentence ->
            if (index > 0) append(" ")
            pushStyle(
                SpanStyle(
                    color = if (index == markedAt) spoken else unspoken,
                    textDecoration = if (sentence.leftOut) TextDecoration.LineThrough else null,
                )
            )
            append(sentence.text)
            pop()
        }
    }
    fun act(sentence: Sentence) {
        val id = sentence.id
        when {
            sentence.pendingChapterId != null -> current.onPendingText(sentence.pendingChapterId)
            id != null -> current.onPickLine(id)
            else -> current.onPlainText()
        }
    }
    val chooseLabel = stringResource(R.string.choose_speaker_action)
    Text(
        annotated,
        style = if (paragraph.heading) Type.Heading else Type.Reading,
        onTextLayout = { layout = it },
        modifier =
            Modifier.fillMaxWidth()
                .then(
                    if (markedAt >= 0) Modifier.spokenMark(layout, starts[markedAt], accent)
                    else Modifier
                )
                .semantics {
                    if (paragraph.heading) heading()
                    onLongClick(chooseLabel) {
                        paragraph.sentences.firstOrNull()?.let { act(it) }
                        true
                    }
                }
                .pointerInput(paragraph) {
                    detectTapGestures(
                        onLongPress = { position ->
                            val result = layout ?: return@detectTapGestures
                            val offset = result.getOffsetForPosition(position)
                            val index = starts.indexOfLast { it <= offset }.coerceAtLeast(0)
                            paragraph.sentences.getOrNull(index)?.let {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                act(it)
                            }
                        }
                    )
                },
    )
}

/**
 * The player: one row under a hairline. Who is speaking and how much is ready on the left (tapping
 * it opens the speaker sheet for the current sentence), then the pace, then play or pause.
 */
@Composable
private fun Player(player: PlayerModel, actions: ReadingActions) {
    val colors = wb
    Column(Modifier.fillMaxWidth().padding(horizontal = Measure.PlayerSide)) {
        // While narration is prepared, the hairline over the player is the line of how far it has come.
        player.progress?.let { ProgressLine(it.fraction) } ?: Hairline()
        Row(
            Modifier.fillMaxWidth().padding(top = Measure.PlayerTop, bottom = Measure.PlayerBottom),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Measure.GapItem),
        ) {
            val voice = Wording.playerVoice(player.voice)
            val counting = player.progress?.takeIf { it.unit == CountUnit.Chapter }
            val ready =
                if (player.voice == PlayerVoice.Finished) stringResource(R.string.player_again)
                else if (player.ready == ReadyAudio.Preparing && counting != null)
                    stringResource(R.string.ready_player_preparing_count, counting.current, counting.total)
                else Wording.ready(player.ready, Wording.ReadyPlace.Player)
            val change = stringResource(R.string.change_who, voice)
            Column(
                Modifier.weight(1f)
                    .heightIn(min = Measure.PlayerVoiceHeight)
                    .clip(Shapes.Link)
                    .then(
                        if (player.lineId != null)
                            Modifier.clickable(role = Role.Button, onClick = actions.onSpeaker)
                                .clearAndSetSemantics { contentDescription = "$change $ready" }
                        else Modifier
                    ),
                verticalArrangement = Arrangement.spacedBy(Measure.GapHair, Alignment.CenterVertically),
            ) {
                Text(voice, style = Type.RowStrong, color = colors.ink)
                Text(ready, style = Type.Secondary, color = colors.soft)
            }
            val pace = Numbers.pace(player.pace)
            val paceLabel =
                if (player.pace == 1f) stringResource(R.string.reading_pace_normal)
                else stringResource(R.string.reading_pace, pace)
            Box(
                Modifier.heightIn(min = Measure.Touch)
                    .widthIn(min = Measure.Touch)
                    .clip(Shapes.Link)
                    .clickable(role = Role.Button, onClick = actions.onPace)
                    .clearAndSetSemantics { contentDescription = paceLabel }
                    .padding(horizontal = Measure.PaceSide),
                contentAlignment = Alignment.Center,
            ) {
                Text(pace, style = Type.Pace, color = colors.soft)
            }
            val buttonLabel =
                stringResource(
                    when (player.button) {
                        PlayerButton.Pause -> R.string.pause
                        PlayerButton.Play -> R.string.play
                        PlayerButton.Prepare -> R.string.prepare_story
                    }
                )
            Box(
                Modifier.size(Measure.PlayerButton)
                    .clip(CircleShape)
                    .background(if (player.enabled) colors.buttonBg else colors.hair)
                    .clickable(
                        enabled = player.enabled,
                        role = Role.Button,
                        onClick = actions.onPlayer,
                    )
                    .semantics { contentDescription = buttonLabel },
                contentAlignment = Alignment.Center,
            ) {
                val glyph = if (player.enabled) colors.buttonInk else colors.soft
                val size = Modifier.size(Measure.PlayerGlyph)
                when (player.button) {
                    PlayerButton.Pause -> PauseGlyph(glyph, size)
                    PlayerButton.Play -> PlayGlyph(glyph, size)
                    PlayerButton.Prepare -> HeadphonesGlyph(glyph, size)
                }
            }
        }
    }
}
