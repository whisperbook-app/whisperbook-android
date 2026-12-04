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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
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
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.stateDescription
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
    /** Tap on a chapter's chip: listening starts at that chapter. */
    val onChapter: (ContentsRow) -> Unit = {},
    /** Back one line, or the held line from its start once some of it was heard. */
    val onBackLine: () -> Unit = {},
    val onForwardLine: () -> Unit = {},
    /** Opens the sleep timer sheet. */
    val onSleep: () -> Unit = {},
    /** Single-tap on a sentence jumps playback directly to that sentence (Wave 5 UX). */
    val onJumpLine: (String) -> Unit = onPickLine,
    /** Opens in-book full-text search. */
    val onSearch: () -> Unit = {},
    /** Opens Conductor v2 bookmarks & notes sheet. */
    val onBookmarks: () -> Unit = {},
)

/**
 * How long a touch is held before a sentence's menu opens: shorter than the system's (400 to
 * 500 ms) since the owner found it slow (2026-11-23). Moving the finger still scrolls instead.
 */
private const val MENU_PRESS_MS = 250L

/** The system's view configuration with a shorter hold for the sentence's menu. */
private class ShortPress(base: ViewConfiguration) : ViewConfiguration by base {
    override val longPressTimeoutMillis: Long
        get() = MENU_PRESS_MS
}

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
    /** The story's chapters, shown as chips under the top bar (the owner, 2026-11-23). */
    chapters: List<ContentsRow> = emptyList(),
    /** Where the spoken sentence sits, for the scroll that follows the voice. */
    spot: SpokenSpot? = null,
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
                horizontalArrangement = Arrangement.spacedBy(Measure.GapTight),
            ) {
                PlainLink("Search", actions.onSearch, side = Measure.GapTight)
                PlainLink("Marks", actions.onBookmarks, side = Measure.GapTight)
                PlainLink(stringResource(R.string.contents), actions.onContents, side = Measure.GapTight)
                PlainLink(stringResource(R.string.people), actions.onPeople, side = Measure.GapTight)
                PlainLink(stringResource(R.string.this_story), actions.onBook, side = Measure.GapTight)
            }
        }
        ChapterStrip(chapters, actions.onChapter)
        val base = LocalViewConfiguration.current
        val shortPress = remember(base) { ShortPress(base) }
        Box(Modifier.weight(1f).fillMaxWidth()) {
          CompositionLocalProvider(LocalViewConfiguration provides shortPress) {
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
                        is ChapterOpener -> Opener(item, markedLineId, actions, spot)
                        is Paragraph -> ParagraphText(item, markedLineId, actions, spot)
                    }
                }
                if (canReadOn)
                    item(key = "read-on") {
                        QuietLink(stringResource(R.string.read_on), actions.onReadOn)
                    }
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

/**
 * The story's chapters as a row of chips under the top bar, so they are in sight while reading (the
 * owner, 2026-11-23). A tap starts listening at that chapter, with Undo; the listener's chapter is
 * filled and kept in view. A chapter left out is struck through and offers nothing: Contents reads it
 * too. A story of one chapter shows no row.
 */
@Composable
private fun ChapterStrip(rows: List<ContentsRow>, onChapter: (ContentsRow) -> Unit) {
    if (rows.size < 2) return
    val state = rememberLazyListState()
    val here = rows.indexOfFirst { it.state is ChapterState.Here }
    LaunchedEffect(here) { if (here >= 0) state.animateScrollToItem((here - 1).coerceAtLeast(0)) }
    val label = stringResource(R.string.chapter_strip)
    LazyRow(
        Modifier.fillMaxWidth()
            .padding(bottom = Measure.StripBottom)
            .semantics { contentDescription = label },
        state = state,
        contentPadding = PaddingValues(start = Measure.TextStart, end = Measure.TextEnd),
        horizontalArrangement = Arrangement.spacedBy(Measure.GapSmall),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items(rows, key = { it.id }) { row -> ChapterChip(row, onChapter) }
    }
}

@Composable
private fun ChapterChip(row: ContentsRow, onChapter: (ContentsRow) -> Unit) {
    val here = row.state is ChapterState.Here
    val leftOut = row.state == ChapterState.LeftOut
    val text = ChapterChips.label(row.number, row.title)
    val named =
        if (row.number != null) stringResource(R.string.chapter_chip_numbered, row.number, row.title)
        else row.title
    val description =
        when {
            here -> stringResource(R.string.chapter_chip_here, named)
            leftOut -> stringResource(R.string.chapter_chip_left_out, named)
            else -> named
        }
    val start = stringResource(R.string.start_from_chapter)
    Box(
        Modifier.heightIn(min = Measure.Touch)
            .clickable(enabled = !leftOut, onClickLabel = start, role = Role.Button) { onChapter(row) }
            .clearAndSetSemantics {
                contentDescription = description
                if (here) stateDescription = "Current chapter"
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.heightIn(min = Measure.ChipHeight)
                .widthIn(max = Measure.ChipMaxWidth)
                .clip(Shapes.Pill)
                .then(
                    if (here) Modifier.background(wb.buttonBg)
                    else Modifier.border(Measure.Hairline, wb.hair, Shapes.Pill)
                )
                .padding(horizontal = Measure.ChipSide),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text,
                style = Type.Secondary,
                color =
                    when {
                        here -> wb.buttonInk
                        leftOut -> wb.soft
                        else -> wb.ink
                    },
                textDecoration = if (leftOut) TextDecoration.LineThrough else null,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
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
private fun Opener(
    opener: ChapterOpener,
    markedLineId: String?,
    actions: ReadingActions,
    spot: SpokenSpot?,
) {
    val marked = opener.lineId != null && opener.lineId == markedLineId
    if (marked && spot != null) SideEffect { opener.lineId?.let { spot.report(it, 0f, null) } }
    val accent = wb.accent
    val haptics = LocalHapticFeedback.current
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val pick by rememberUpdatedState(actions.onPickLine)
    val jump by rememberUpdatedState(actions.onJumpLine)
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
                        if (marked) stateDescription = "Currently speaking"
                        opener.lineId?.let { id ->
                            onClick("Listen from chapter heading") {
                                jump(id)
                                true
                            }
                            onLongClick(chooseLabel) {
                                pick(id)
                                true
                            }
                        }
                    }
                    .pointerInput(opener.lineId) {
                        detectTapGestures(
                            onTap = { opener.lineId?.let { id -> jump(id) } },
                            onLongPress = {
                                opener.lineId?.let { id ->
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    pick(id)
                                }
                            },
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
private fun ParagraphText(
    paragraph: Paragraph,
    markedLineId: String?,
    actions: ReadingActions,
    spot: SpokenSpot?,
) {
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
    if (markedAt >= 0 && spot != null) {
        // Read here, in composition, so a new layout reports the spot again.
        val laid = layout
        SideEffect {
            val result = laid ?: return@SideEffect
            val id = paragraph.sentences[markedAt].id ?: return@SideEffect
            fun lineTop(at: Int): Float? =
                starts.getOrNull(at)?.takeIf { it < result.layoutInput.text.length }?.let {
                    result.getLineTop(result.getLineForOffset(it))
                }
            val nextAt =
                (markedAt + 1 until paragraph.sentences.size).firstOrNull {
                    paragraph.sentences[it].id != id
                }
            spot.report(id, lineTop(markedAt) ?: 0f, nextAt?.let { lineTop(it) })
        }
    }
    val annotated =
        remember(paragraph, markedAt, spoken, unspoken) {
            buildAnnotatedString {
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
        }
    fun actHold(sentence: Sentence) {
        val id = sentence.id
        when {
            sentence.pendingChapterId != null -> current.onPendingText(sentence.pendingChapterId)
            id != null -> current.onPickLine(id)
            else -> current.onPlainText()
        }
    }
    fun actTap(sentence: Sentence) {
        val id = sentence.id
        when {
            sentence.pendingChapterId != null -> current.onPendingText(sentence.pendingChapterId)
            id != null -> current.onJumpLine(id)
            else -> current.onPlainText()
        }
    }
    val chooseLabel = stringResource(R.string.choose_speaker_action)
    val look = ReadingLooks.current
    val baseStyle = if (paragraph.heading) Type.Heading else Type.Reading
    Text(
        annotated,
        style = baseStyle.readingStyled(look),
        onTextLayout = { layout = it },
        modifier =
            Modifier.fillMaxWidth()
                .then(
                    if (markedAt >= 0) Modifier.spokenMark(layout, starts[markedAt], accent)
                    else Modifier
                )
                .semantics {
                    if (paragraph.heading) heading()
                    if (markedAt >= 0) stateDescription = "Currently speaking"
                    val sentenceActions =
                        paragraph.sentences.mapIndexedNotNull { idx, sentence ->
                            val id = sentence.id ?: return@mapIndexedNotNull null
                            val preview = sentence.text.take(36)
                            CustomAccessibilityAction("Listen from: $preview") {
                                current.onJumpLine(id)
                                true
                            }
                        }
                    if (sentenceActions.isNotEmpty()) customActions = sentenceActions
                    onClick("Listen from this paragraph") {
                        paragraph.sentences.firstOrNull()?.let { actTap(it) }
                        true
                    }
                    onLongClick(chooseLabel) {
                        paragraph.sentences.firstOrNull()?.let { actHold(it) }
                        true
                    }
                }
                .pointerInput(paragraph) {
                    detectTapGestures(
                        onTap = { position ->
                            val result = layout ?: return@detectTapGestures
                            val offset = result.getOffsetForPosition(position)
                            val index = starts.indexOfLast { it <= offset }.coerceAtLeast(0)
                            paragraph.sentences.getOrNull(index)?.let { actTap(it) }
                        },
                        onLongPress = { position ->
                            val result = layout ?: return@detectTapGestures
                            val offset = result.getOffsetForPosition(position)
                            val index = starts.indexOfLast { it <= offset }.coerceAtLeast(0)
                            paragraph.sentences.getOrNull(index)?.let {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                actHold(it)
                            }
                        },
                    )
                },
    )
}

/**
 * The player, under a hairline, in two rows. First who speaks next and where the listener is: how
 * far into the chapter, how much is ready (tapping it opens the speaker sheet for the current
 * line). Then the controls: pace, back one line, play or pause, forward one line, and the sleep
 * timer (UX review, 2026-12-02).
 */
@Composable
private fun Player(player: PlayerModel, actions: ReadingActions) {
    val colors = wb
    Column(Modifier.fillMaxWidth().padding(horizontal = Measure.PlayerSide)) {
        // While narration is prepared, the hairline over the player is the line of how far it has come.
        player.progress?.let { ProgressLine(it.fraction) } ?: Hairline()
        val voice = Wording.playerVoice(player.voice)
        val counting = player.progress?.takeIf { it.unit == CountUnit.Chapter }
        val ready =
            if (player.voice == PlayerVoice.Finished) stringResource(R.string.player_again)
            else if (player.ready == ReadyAudio.Preparing && counting != null)
                stringResource(R.string.ready_player_preparing_count, counting.current, counting.total)
            else Wording.ready(player.ready, Wording.ReadyPlace.Player)
        val place =
            player.heardMs?.let {
                stringResource(
                    R.string.player_heard_and_ready,
                    Wording.heard(it),
                    ready.replaceFirstChar { first -> first.lowercase() },
                )
            } ?: ready
        val change = stringResource(R.string.change_who, voice)
        Column(
            Modifier.fillMaxWidth()
                .padding(top = Measure.PlayerTop)
                .heightIn(min = Measure.Touch)
                .clip(Shapes.Link)
                .then(
                    if (player.lineId != null)
                        Modifier.clickable(role = Role.Button, onClick = actions.onSpeaker)
                            .clearAndSetSemantics { contentDescription = "$change $place" }
                    else Modifier
                ),
            verticalArrangement = Arrangement.spacedBy(Measure.GapHair, Alignment.CenterVertically),
        ) {
            Text(voice, style = Type.RowStrong, color = colors.ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(place, style = Type.Secondary, color = colors.soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Row(
            Modifier.fillMaxWidth().padding(top = Measure.GapSmall, bottom = Measure.PlayerBottom),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            val pace = Numbers.pace(player.pace)
            val paceLabel =
                if (player.pace == 1f) stringResource(R.string.reading_pace_normal)
                else stringResource(R.string.reading_pace, pace)
            PlayerControl(paceLabel, actions.onPace) {
                Text(pace, style = Type.Pace, color = colors.soft)
            }
            val back = stringResource(R.string.back_one_line)
            PlayerControl(back, actions.onBackLine, enabled = player.canBack) {
                LineSkipGlyph(
                    if (player.canBack) colors.soft else colors.hair,
                    forward = false,
                    Modifier.size(Measure.PlayerGlyph),
                )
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
            val forward = stringResource(R.string.forward_one_line)
            PlayerControl(forward, actions.onForwardLine, enabled = player.canForward) {
                LineSkipGlyph(
                    if (player.canForward) colors.soft else colors.hair,
                    forward = true,
                    Modifier.size(Measure.PlayerGlyph),
                )
            }
            val sleepLabel =
                player.sleepMinutes?.let { stringResource(R.string.sleep_timer_on, Wording.sleepSpan(it)) }
                    ?: stringResource(R.string.sleep_timer_off)
            PlayerControl(sleepLabel, actions.onSleep) {
                // While it runs, a small dial whose wedge is the time left, as on the big one.
                if (player.sleepMs != null)
                    SleepDialGlyph(
                        SleepDial.fraction(player.sleepMs),
                        ring = colors.ink,
                        wedge = colors.accent,
                        Modifier.size(Measure.PlayerGlyph),
                    )
                else MoonGlyph(colors.soft, Modifier.size(Measure.PlayerGlyph))
            }
        }
    }
}

/** One of the player's small controls: a 48 dp target with a label for screen readers. */
@Composable
private fun PlayerControl(
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    Box(
        Modifier.heightIn(min = Measure.Touch)
            .widthIn(min = Measure.Touch)
            .clip(Shapes.Link)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .clearAndSetSemantics { contentDescription = label }
            .padding(horizontal = Measure.PaceSide),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}
