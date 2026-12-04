package com.whisperbook.modular.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.whisperbook.modular.R

/** The back chevron of the design, drawn with its thin round stroke, in a 48 dp target. */
@Composable
internal fun BackButton(description: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val color = wb.soft
    Box(
        modifier
            .size(Measure.Touch)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(Measure.Icon)) {
            val unit = size.width / 24f
            val path =
                Path().apply {
                    moveTo(15 * unit, 5 * unit)
                    lineTo(8 * unit, 12 * unit)
                    lineTo(15 * unit, 19 * unit)
                }
            drawPath(
                path,
                color,
                style = Stroke(1.6f * unit, cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
        }
    }
}

/** The top row of Contents, the people and Settings: full-row clickable back bar for TalkBack & touch. */
@Composable
internal fun BackRow(label: String, onBack: () -> Unit) {
    Row(
        Modifier.fillMaxWidth()
            .heightIn(min = Measure.TopBar)
            .clickable(role = Role.Button, onClick = onBack)
            .padding(horizontal = Measure.TopBarStart)
            .clearAndSetSemantics { contentDescription = label },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Measure.GapHair),
    ) {
        Box(Modifier.size(Measure.Touch), contentAlignment = Alignment.Center) {
            val color = wb.soft
            Canvas(Modifier.size(Measure.Icon)) {
                val unit = size.width / 24f
                val path =
                    Path().apply {
                        moveTo(15 * unit, 5 * unit)
                        lineTo(8 * unit, 12 * unit)
                        lineTo(15 * unit, 19 * unit)
                    }
                drawPath(
                    path,
                    color,
                    style = Stroke(1.6f * unit, cap = StrokeCap.Round, join = StrokeJoin.Round),
                )
            }
        }
        Text(
            label,
            style = Type.Label,
            color = wb.soft,
        )
    }
}

/** The head of a text page: an optional small line, the title, an optional note under it. */
@Composable
internal fun PageHeader(
    title: String,
    modifier: Modifier = Modifier,
    above: String? = null,
    below: String? = null,
    /** False when the header sits in a list that already has the page's side margins. */
    inset: Boolean = true,
) {
    Column(
        modifier
            .fillMaxWidth()
            .padding(
                start = if (inset) Measure.TextStart else Measure.None,
                end = if (inset) Measure.TextEnd else Measure.None,
                top = Measure.HeaderTop,
                bottom = Measure.HeaderBottom,
            ),
        verticalArrangement = Arrangement.spacedBy(Measure.GapText),
    ) {
        if (above != null) Text(above, style = Type.Label, color = wb.soft)
        Text(
            title,
            style = Type.Display,
            color = wb.ink,
            modifier = Modifier.semantics { heading() },
        )
        if (below != null)
            Text(
                below,
                style = Type.Note,
                color = wb.soft,
                modifier = Modifier.padding(top = Measure.GapHair),
            )
    }
}

/**
 * The mark in the margin: a short accent bar, centred on the height of what it marks. It is drawn
 * [Measure.MarkOutset] to the left of the content it is attached to.
 */
internal fun Modifier.marginMark(color: Color, length: Dp, show: Boolean = true): Modifier =
    if (!show) this
    else
        drawBehind {
            val width = Measure.MarkWidth.toPx()
            val height = length.toPx().coerceAtMost(size.height)
            drawRoundRect(
                color,
                topLeft = Offset(-Measure.MarkOutset.toPx(), (size.height - height) / 2),
                size = Size(width, height),
                cornerRadius = CornerRadius(Measure.MarkRadius.toPx()),
            )
        }

/** Text with the accent underline of a link, set a little below the letters, on every line. */
@Composable
internal fun UnderlinedText(
    text: String,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
    textAlign: TextAlign = TextAlign.Start,
) {
    val accent = wb.accent
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    Text(
        text,
        style = style,
        color = color,
        textAlign = textAlign,
        onTextLayout = { layout = it },
        modifier =
            modifier.drawBehind {
                val result = layout ?: return@drawBehind
                for (line in 0 until result.lineCount) {
                    val y = result.getLineBaseline(line) + Measure.UnderlineDrop.toPx()
                    drawLine(
                        accent,
                        Offset(result.getLineLeft(line), y),
                        Offset(result.getLineRight(line), y),
                        strokeWidth = Measure.Hairline.toPx(),
                    )
                }
            },
    )
}

/** A link: plain words with the accent underline, in a 48 dp target. */
@Composable
internal fun QuietLink(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    style: TextStyle = Type.Link,
) {
    Box(
        modifier
            .heightIn(min = Measure.Touch)
            .widthIn(min = Measure.Touch)
            .clip(Shapes.Link)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (enabled) UnderlinedText(text, style, wb.ink) else Text(text, style = style, color = wb.soft)
    }
}

/** A quiet word that is a button: secondary colour, no underline, in a 48 dp target. */
@Composable
internal fun PlainLink(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    side: Dp = Measure.None,
) {
    Box(
        modifier
            .heightIn(min = Measure.Touch)
            .widthIn(min = Measure.Touch)
            .clip(Shapes.Link)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = side),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = Type.Label, color = wb.soft)
    }
}

/** The one filled button of a screen, fully rounded. */
@Composable
internal fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    style: TextStyle = Type.Button,
    minHeight: Dp = Measure.Button,
) {
    Box(
        modifier
            .heightIn(min = minHeight)
            .clip(Shapes.Pill)
            .background(if (enabled) wb.buttonBg else wb.hair)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = Measure.ButtonSide, vertical = Measure.GapRow),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = style,
            color = if (enabled) wb.buttonInk else wb.soft,
            textAlign = TextAlign.Center,
        )
    }
}

/** The outlined companion of [PrimaryButton]. */
@Composable
internal fun OutlineButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    style: TextStyle = Type.ButtonOutline,
    minHeight: Dp = Measure.Button,
) {
    Box(
        modifier
            .heightIn(min = minHeight)
            .clip(Shapes.Pill)
            .border(Measure.Hairline, if (enabled) wb.soft else wb.leader, Shapes.Pill)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = Measure.ButtonSide, vertical = Measure.GapRow),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = style,
            color = if (enabled) wb.ink else wb.soft,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * A row of a table of contents: a number, a title, a dotted leader and what closes the row, set on
 * one baseline. The title takes the room it needs, the leader whatever is left, a little above the
 * baseline.
 */
@Composable
internal fun LeaderRow(
    number: @Composable () -> Unit,
    title: @Composable () -> Unit,
    end: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    Layout(
        content = {
            number()
            title()
            DottedLeader()
            end()
        },
        modifier = modifier,
    ) { measurables, constraints ->
        val gap = Measure.GapRow.roundToPx()
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val numberBox = measurables[0].measure(loose)
        val endBox = measurables[3].measure(loose)
        val taken = numberBox.width + endBox.width + gap * 3
        val leaderMin = Measure.LeaderMin.roundToPx()
        val titleBox =
            measurables[1].measure(
                loose.copy(maxWidth = (constraints.maxWidth - taken - leaderMin).coerceAtLeast(0))
            )
        val leaderWidth = (constraints.maxWidth - taken - titleBox.width).coerceAtLeast(0)
        val leaderBox = measurables[2].measure(Constraints.fixedWidth(leaderWidth))
        fun baseline(box: Placeable) =
            box[FirstBaseline].takeIf { it != AlignmentLine.Unspecified } ?: box.height
        val line = maxOf(baseline(numberBox), baseline(titleBox), baseline(endBox))
        val height =
            maxOf(
                numberBox.height - baseline(numberBox),
                titleBox.height - baseline(titleBox),
                endBox.height - baseline(endBox),
            ) + line
        layout(constraints.maxWidth, height) {
            var x = 0
            numberBox.placeRelative(x, line - baseline(numberBox))
            x += numberBox.width + gap
            titleBox.placeRelative(x, line - baseline(titleBox))
            x += titleBox.width + gap
            leaderBox.placeRelative(x, line - Measure.LeaderRise.roundToPx() - leaderBox.height)
            endBox.placeRelative(
                constraints.maxWidth - endBox.width,
                line - baseline(endBox),
            )
        }
    }
}

/** A dotted leader that fills the space between a title and its state. */
@Composable
internal fun DottedLeader(modifier: Modifier = Modifier) {
    val color = wb.leader
    Canvas(modifier.height(Measure.LeaderHeight)) {
        val dot = Measure.Hairline.toPx()
        drawLine(
            color,
            Offset(0f, size.height / 2),
            Offset(size.width, size.height / 2),
            strokeWidth = dot,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(dot, dot * 2.2f)),
        )
    }
}

/**
 * A book cover drawn in code, since books carry no cover art: cloth chosen from the book's id, a
 * thin frame, the title, and the bookmark ribbon once the story is started.
 */
@Composable
internal fun BookCover(title: String, cloth: Int, ribbon: Boolean, modifier: Modifier = Modifier) {
    val colors = wb
    val accent = colors.accent
    Box(
        modifier
            .size(Measure.CoverWidth, Measure.CoverHeight)
            .clip(Shapes.Cover)
            .background(colors.cloth(cloth))
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.matchParentSize()
                .padding(Measure.CoverFrameInset)
                .border(Measure.Hairline, colors.coverFrame, Shapes.CoverFrame)
        )
        if (ribbon)
            Canvas(
                Modifier.align(Alignment.TopEnd)
                    .padding(end = Measure.CoverRibbonEnd)
                    .size(Measure.CoverRibbonWidth, Measure.CoverRibbonHeight)
            ) {
                drawPath(ribbonPath(size), accent)
            }
        // The cover is a picture: its title is sized with the cover, not with the font scale. It is
        // set as large as it fits: no word split across lines ("Chronicl / es", seen on the phone
        // with 1.5.29), the whole title in five lines; below the smallest size, the end is cut.
        val density = LocalDensity.current
        val measurer = rememberTextMeasurer()
        // With a ribbon, the title starts below it, so the ribbon never covers a letter.
        val top = if (ribbon) Measure.CoverRibbonHeight + Measure.GapTight else Measure.CoverPad
        val style =
            remember(title, density, top) {
                val width = with(density) { (Measure.CoverWidth - Measure.CoverPad * 2).roundToPx() }
                val height = with(density) { (Measure.CoverHeight - Measure.CoverPad - top).roundToPx() }
                val longest = CoverTitle.longestWord(title)
                fun style(size: Dp) =
                    TextStyle(
                        fontFamily = Type.Family,
                        fontWeight = Type.CoverTitleWeight,
                        fontSize = with(density) { size.toSp() },
                        lineHeight = with(density) { (size * CoverTitle.LINE).toSp() },
                        textAlign = TextAlign.Center,
                    )
                val size =
                    CoverTitle.fit(CoverTitle.sizes) { size ->
                        val word = measurer.measure(longest, style(size), softWrap = false, maxLines = 1)
                        val whole =
                            measurer.measure(
                                title,
                                style(size),
                                maxLines = CoverTitle.MAX_LINES,
                                constraints = Constraints(maxWidth = width, maxHeight = height),
                            )
                        word.size.width <= width && !whole.hasVisualOverflow
                    }
                style(size)
            }
        Box(
            Modifier.matchParentSize()
                .padding(start = Measure.CoverPad, end = Measure.CoverPad, top = top, bottom = Measure.CoverPad),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                title,
                color = colors.coverInk,
                maxLines = CoverTitle.MAX_LINES,
                overflow = TextOverflow.Ellipsis,
                style = style,
            )
        }
    }
}

/** How the drawn cover sets its title. */
internal object CoverTitle {
    const val MAX_LINES = 5

    /** Line height for a size: 22 for 17, as the design set it. */
    const val LINE = 22f / 17f

    /** The sizes tried, largest first: the design's 17 dp down to 11 dp. */
    val sizes: List<Dp> = (17 downTo 11).map { it.dp }

    /** The longest word of [title]: the one that must fit a line on its own. */
    fun longestWord(title: String): String =
        title.split(Regex("""\s+""")).maxByOrNull { it.length }.orEmpty()

    /** The first of [sizes] that [fits], else the smallest. */
    fun fit(sizes: List<Dp>, fits: (Dp) -> Boolean): Dp = sizes.firstOrNull(fits) ?: sizes.last()
}

/** A ribbon with its notched end, filling [size]. */
internal fun ribbonPath(size: Size): Path =
    Path().apply {
        moveTo(0f, 0f)
        lineTo(size.width, 0f)
        lineTo(size.width, size.height)
        lineTo(size.width / 2, size.height * 0.82f)
        lineTo(0f, size.height)
        close()
    }

/** The small cloth swatch that stands for a book on the shelf. */
@Composable
internal fun ClothSwatch(cloth: Int, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(Measure.SwatchWidth, Measure.SwatchHeight)
            .clip(Shapes.Swatch)
            .background(wb.cloth(cloth))
    )
}

/** What the short bar at the foot of a screen says, and the one thing it offers. */
internal data class Notice(
    val text: String,
    val action: String? = null,
    val onAction: (() -> Unit)? = null,
    /** A problem stays until it is closed or solved; anything else leaves by itself. */
    val problem: Boolean = false,
    val id: Long = System.nanoTime(),
)

/** The short bar: what just happened, and Undo (or the one way forward). */
@Composable
internal fun NoticeBar(notice: Notice, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    val colors = wb
    Row(
        modifier
            .fillMaxWidth()
            .clip(Shapes.Card)
            .background(colors.surface)
            .border(Measure.Hairline, colors.hair, Shapes.Card)
            .semantics { liveRegion = LiveRegionMode.Polite }
            .padding(start = Measure.NoticePadStart, end = Measure.NoticePadEnd),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Measure.GapSmall),
    ) {
        Text(
            notice.text,
            style = Type.Secondary,
            color = colors.ink,
            modifier = Modifier.weight(1f).padding(vertical = Measure.GapItem),
        )
        if (notice.action != null && notice.onAction != null)
            QuietLink(notice.action, { notice.onAction.invoke() })
        if (notice.problem) PlainLink(stringResource(R.string.close), onDismiss)
    }
}

/**
 * How far a long step has come: its count and time left in words ([text]), then the thin line.
 * [quiet] sets the words in the soft ink of the lines around them.
 */
@Composable
internal fun CountLine(
    progress: Progress,
    modifier: Modifier = Modifier,
    text: String = Wording.countLine(progress),
    quiet: Boolean = false,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(Measure.GapText)) {
        Text(
            text,
            style = if (quiet) Type.Note else Type.Secondary,
            color = if (quiet) wb.soft else wb.ink,
        )
        ProgressLine(progress.fraction)
    }
}

/** A thin line showing how far something has come; the amount is also said in words nearby. */
@Composable
internal fun ProgressLine(fraction: Float, modifier: Modifier = Modifier) {
    val track = wb.hair
    val fill = wb.ink
    Canvas(
        modifier
            .fillMaxWidth()
            .height(Measure.ProgressLine)
            .semantics { progressBarRangeInfo = ProgressBarRangeInfo(fraction.coerceIn(0f, 1f), 0f..1f) }
    ) {
        val radius = CornerRadius(size.height / 2)
        drawRoundRect(track, size = size, cornerRadius = radius)
        drawRoundRect(
            fill,
            size = Size(size.width * fraction.coerceIn(0f, 1f), size.height),
            cornerRadius = radius,
        )
    }
}

/** The mark of a choice: filled for the one in force, dashed for "someone else". */
@Composable
internal fun ChoiceMark(selected: Boolean, dashed: Boolean, modifier: Modifier = Modifier) {
    val ink = wb.ink
    val soft = wb.soft
    Canvas(modifier.size(Measure.ChoiceMark)) {
        val stroke = Measure.Outline.toPx()
        drawCircle(
            if (selected) ink else soft,
            radius = (size.width - stroke) / 2,
            style =
                Stroke(
                    stroke,
                    pathEffect =
                        if (dashed) PathEffect.dashPathEffect(floatArrayOf(stroke * 2, stroke * 2))
                        else null,
                ),
        )
        if (selected) drawCircle(ink, radius = Measure.ChoiceDot.toPx() / 2)
    }
}

/** The play triangle and pause bars of the design, drawn so they stay crisp at any size. */
@Composable
internal fun PlayGlyph(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val unit = size.width / 24f
        val path =
            Path().apply {
                moveTo(8 * unit, 5 * unit)
                lineTo(8 * unit, 19 * unit)
                lineTo(19 * unit, 12 * unit)
                close()
            }
        drawPath(path, color)
    }
}

@Composable
internal fun PauseGlyph(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val unit = size.width / 24f
        val radius = CornerRadius(1.5f * unit)
        drawRoundRect(color, Offset(6 * unit, 5 * unit), Size(4 * unit, 14 * unit), radius)
        drawRoundRect(color, Offset(14 * unit, 5 * unit), Size(4 * unit, 14 * unit), radius)
    }
}

/** Headphones, for the player before anything is ready: pressing it gets the story ready. */
@Composable
internal fun HeadphonesGlyph(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val unit = size.width / 24f
        drawArc(
            color,
            startAngle = 180f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = Offset(4 * unit, 4.5f * unit),
            size = Size(16 * unit, 16 * unit),
            style = Stroke(1.8f * unit, cap = StrokeCap.Round),
        )
        val radius = CornerRadius(1.6f * unit)
        drawRoundRect(color, Offset(3 * unit, 12.5f * unit), Size(4.2f * unit, 7 * unit), radius)
        drawRoundRect(color, Offset(16.8f * unit, 12.5f * unit), Size(4.2f * unit, 7 * unit), radius)
    }
}

/**
 * Back or forward one line: a bar and a triangle, the skip of every player, drawn in the weight of
 * the play triangle. [forward] points it the other way.
 */
@Composable
internal fun LineSkipGlyph(color: Color, forward: Boolean, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val unit = size.width / 24f
        fun x(value: Float) = if (forward) size.width - value * unit else value * unit
        val radius = CornerRadius(1.2f * unit)
        drawRoundRect(color, Offset(if (forward) size.width - 8.5f * unit else 6f * unit, 6 * unit), Size(2.5f * unit, 12 * unit), radius)
        val path =
            Path().apply {
                moveTo(x(18.5f), 6 * unit)
                lineTo(x(18.5f), 18 * unit)
                lineTo(x(9.5f), 12 * unit)
                close()
            }
        drawPath(path, color)
    }
}

/** A crescent moon, for the sleep timer. */
@Composable
internal fun MoonGlyph(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val unit = size.width / 24f
        val disc = Path().apply { addOval(androidx.compose.ui.geometry.Rect(Offset(4.5f * unit, 4.5f * unit), Size(15 * unit, 15 * unit))) }
        val bite = Path().apply { addOval(androidx.compose.ui.geometry.Rect(Offset(9.5f * unit, 2.5f * unit), Size(13 * unit, 13 * unit))) }
        drawPath(Path.combine(PathOperation.Difference, disc, bite), color)
    }
}

/** A hairline across the page. */
@Composable
internal fun Hairline(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(Measure.Hairline).background(wb.hair))
}

/** A fixed gap, to keep spacing readable in the screens. */
@Composable
internal fun Gap(height: Dp) {
    Spacer(Modifier.height(height))
}
