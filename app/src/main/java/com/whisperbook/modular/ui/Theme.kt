package com.whisperbook.modular.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/*
 * The theme: colour roles (filled from Palette.kt), and every spacing, size and corner radius as a
 * named role. Screens and components use these names only; no screen holds a colour or a size of
 * its own. Fonts and text sizes are in Type.kt.
 */

/** The two themes as Compose colours, under the design's role names. */
internal data class WbColors(
    val night: Boolean,
    val bg: Color,
    val surface: Color,
    /** Strongest text, titles, the sentence being spoken. */
    val ink: Color,
    /** Reading text that is not being spoken. */
    val text: Color,
    val soft: Color,
    val hair: Color,
    val leader: Color,
    val accent: Color,
    val buttonBg: Color,
    val buttonInk: Color,
    /** Work under way: preparation's ring, figures and step. */
    val work: Color,
    val workTrack: Color,
    val workTint: Color,
) {
    /** The page behind a sheet stays visible: the sheet dims nothing. */
    val sheetScrim: Color
        get() = Color.Transparent

    fun cloth(index: Int) = Color(Palette.Cloth[index % Palette.Cloth.size])

    val coverInk: Color
        get() = Color(Palette.COVER_INK)

    val coverFrame: Color
        get() = Color(Palette.COVER_FRAME)

    companion object {
        fun of(palette: Palette, night: Boolean) =
            WbColors(
                night = night,
                bg = Color(palette.bg),
                surface = Color(palette.surface),
                ink = Color(palette.ink),
                text = Color(palette.text),
                soft = Color(palette.soft),
                hair = Color(palette.hair),
                leader = Color(palette.leader),
                accent = Color(palette.accent),
                buttonBg = Color(palette.buttonBg),
                buttonInk = Color(palette.buttonInk),
                work = Color(palette.work),
                workTrack = Color(palette.workTrack),
                workTint = Color(palette.workTint),
            )

        val Day = of(Palette.Day, night = false)
        val Sepia = of(Palette.Sepia, night = false)
        val Night = of(Palette.Night, night = true)
    }
}

/** Every spacing and size, by the job it does. */
internal object Measure {
    val None = 0.dp
    val Hairline = 1.dp
    val Outline = 1.5.dp

    // Touch targets and bars
    val Touch = 48.dp
    val TopBar = 56.dp
    val TopBarStart = 8.dp
    val TopBarEnd = 20.dp
    val TopLinkSide = 8.dp
    val Icon = 24.dp

    // Gaps, smallest to largest
    val GapHair = 2.dp
    val GapTight = 4.dp
    val GapText = 6.dp
    val GapSmall = 8.dp
    val GapRow = 10.dp
    val GapItem = 12.dp
    val GapMark = 14.dp
    val GapParagraph = 18.dp
    val GapCard = 20.dp
    val GapBlock = 28.dp
    val GapSection = 32.dp
    val GapShelf = 44.dp

    // Page margins. Text pages sit a little further in on the left, leaving the margin its mark.
    val PageSide = 32.dp
    val PageTop = 48.dp
    val PageBottom = 24.dp
    val TextStart = 36.dp
    val TextEnd = 32.dp
    val ListEnd = 24.dp
    val HeaderTop = 12.dp
    val HeaderBottom = 22.dp
    val OpenerBottom = 14.dp

    // The mark in the margin: beside the sentence being spoken, the current chapter, the person
    // speaking now.
    val MarkWidth = 3.dp
    val MarkOutset = 18.dp
    val MarkLine = 14.dp
    val MarkChapter = 40.dp
    val MarkPerson = 36.dp
    val MarkRadius = 2.dp

    // Buttons and rows
    val Button = 56.dp
    val ButtonPill = 48.dp
    val ButtonSide = 24.dp
    val Row = 56.dp
    val ShelfRow = 60.dp
    val ChapterCurrentRow = 76.dp
    val ChapterNumber = 18.dp
    val PersonRowPad = 12.dp
    val LeaderHeight = 2.dp
    val LeaderMin = 12.dp
    val LeaderRise = 5.dp
    val UnderlineDrop = 6.dp
    val ProgressLine = 3.dp

    // Preparation's card: the ring, its stroke, and the gap between it and the words.
    val Ring = 76.dp
    val RingSmall = 52.dp
    val RingStroke = 6.dp
    val RingStrokeSmall = 4.dp
    val WorkPulse = 8.dp

    // The reading page's chapter chips, under its top bar.
    val ChipHeight = 36.dp
    val ChipSide = 14.dp
    val ChipMaxWidth = 220.dp
    val StripBottom = 6.dp

    // Settings' tabs, and the settings button at the top of a page.
    val TabHeight = 40.dp
    val TabPad = 4.dp
    val TabSide = 16.dp
    val ChoiceMark = 20.dp
    val ChoiceDot = 10.dp

    // The drawn cover and the shelf swatch
    val CoverWidth = 104.dp
    val CoverHeight = 150.dp
    val CoverPad = 14.dp
    val CoverFrameInset = 7.dp
    val CoverRibbonWidth = 9.dp
    val CoverRibbonHeight = 40.dp
    val CoverRibbonEnd = 18.dp
    /** The cover's title is part of the picture, so it is measured in dp like the cover. */
    val coverTitle = 17.dp
    val coverTitleLine = 22.dp
    val SwatchWidth = 22.dp
    val SwatchHeight = 32.dp

    // The player row
    val PlayerSide = 24.dp
    val PlayerTop = 14.dp
    val PlayerBottom = 26.dp
    val PlayerVoiceHeight = 56.dp
    val PlayerButton = 60.dp
    val PlayerGlyph = 22.dp
    /** The sleep timer's dial in its sheet. */
    val SleepDial = 272.dp
    val PaceSide = 6.dp

    // Sheets, cards, the short bar
    val SheetSide = 32.dp
    val SheetTop = 28.dp
    val SheetBottom = 26.dp
    val SheetRadius = 28.dp
    /** Room left under the text while a sheet is up, so the picked sentence can sit above it. */
    val SheetClearance = 560.dp
    val CardSide = 24.dp
    val CardPad = 20.dp
    val HearGlyph = 16.dp
    val NoticePadStart = 18.dp
    val NoticePadEnd = 10.dp
    val SheetMaxList = 320.dp
}

/** Every corner shape, by the thing it rounds. */
internal object Shapes {
    val Pill = RoundedCornerShape(50)
    val Card = RoundedCornerShape(20.dp)
    val Sheet = RoundedCornerShape(topStart = Measure.SheetRadius, topEnd = Measure.SheetRadius)
    val Link = RoundedCornerShape(12.dp)
    val Cover = RoundedCornerShape(2.dp, 6.dp, 6.dp, 2.dp)
    val CoverFrame = RoundedCornerShape(1.dp, 4.dp, 4.dp, 1.dp)
    val Swatch = RoundedCornerShape(1.dp, 3.dp, 3.dp, 1.dp)
}

internal val LocalWb = staticCompositionLocalOf { WbColors.Day }

/** Shorthand for the theme's colours inside composables. */
internal val wb: WbColors
    @Composable get() = LocalWb.current

/** Maps the roles onto Material so fields, switches and the kept panels match. */
private fun material(colors: WbColors): ColorScheme {
    val base = if (colors.night) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = colors.buttonBg,
        onPrimary = colors.buttonInk,
        primaryContainer = colors.surface,
        onPrimaryContainer = colors.ink,
        secondary = colors.buttonBg,
        onSecondary = colors.buttonInk,
        secondaryContainer = colors.hair,
        onSecondaryContainer = colors.ink,
        tertiary = colors.accent,
        onTertiary = colors.buttonInk,
        background = colors.bg,
        onBackground = colors.ink,
        surface = colors.surface,
        onSurface = colors.ink,
        surfaceVariant = colors.surface,
        onSurfaceVariant = colors.soft,
        surfaceTint = Color.Transparent,
        surfaceContainerLowest = colors.bg,
        surfaceContainerLow = colors.surface,
        surfaceContainer = colors.surface,
        surfaceContainerHigh = colors.surface,
        surfaceContainerHighest = colors.surface,
        surfaceBright = colors.surface,
        surfaceDim = colors.bg,
        inverseSurface = colors.ink,
        inverseOnSurface = colors.bg,
        outline = colors.soft,
        outlineVariant = colors.hair,
        // A problem is said in words, in the strongest ink; the design has no alarm colour.
        error = colors.ink,
        onError = colors.bg,
        errorContainer = colors.surface,
        onErrorContainer = colors.ink,
        scrim = Color.Black,
    )
}

/** The app's theme supporting Day, Sepia parchment, and OLED Night palettes. */
@Composable
internal fun WhisperbookTheme(
    night: Boolean = isSystemInDarkTheme(),
    theme: LookTheme = if (night) LookTheme.Night else LookTheme.Day,
    content: @Composable () -> Unit,
) {
    val colors =
        when (theme) {
            LookTheme.Sepia -> WbColors.Sepia
            LookTheme.Night -> WbColors.Night
            LookTheme.Day -> WbColors.Day
            LookTheme.Automatic -> if (night) WbColors.Night else WbColors.Day
        }
    CompositionLocalProvider(LocalWb provides colors) {
        MaterialTheme(colorScheme = material(colors), typography = Type.Material, content = content)
    }
}
