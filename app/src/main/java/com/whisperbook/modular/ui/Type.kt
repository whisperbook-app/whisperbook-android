package com.whisperbook.modular.ui

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/**
 * Every font decision of the app lives in this file: the families, and each named text role with its
 * size, line height, weight and slant. Screens use the roles and never name a font or a text size.
 *
 * Two families, each with its own job (the owner, 2026-11-23: not the same font on everything):
 * - [Family], the book's voice: the story's text, titles, chapters and people. Literata in the
 *   design; its font files are not in the project yet, so it is the platform serif for now.
 * - [Ui], the app's voice: labels, buttons, links, states, and every figure, with tabular digits so
 *   counts do not shift as they change. The platform sans.
 */
internal object Type {
    /** The book's family. Literata in the design. */
    val Family: FontFamily = FontFamily.Serif

    /** The interface's family. */
    val Ui: FontFamily = FontFamily.SansSerif

    private fun role(
        size: Int,
        line: Int,
        weight: FontWeight = FontWeight.Normal,
        italic: Boolean = false,
        family: FontFamily = Family,
        tracking: Double = 0.0,
    ) =
        TextStyle(
            fontFamily = family,
            fontWeight = weight,
            fontStyle = if (italic) FontStyle.Italic else FontStyle.Normal,
            fontSize = size.sp,
            lineHeight = line.sp,
            letterSpacing = tracking.em,
            fontFeatureSettings = if (family == Ui) "tnum" else null,
        )

    private fun ui(size: Int, line: Int, weight: FontWeight = FontWeight.Normal, tracking: Double = 0.0) =
        role(size, line, weight, family = Ui, tracking = tracking)

    /** The title of a screen or a chapter. */
    val Display = role(32, 40, FontWeight.Medium)

    /** The question at the head of a sheet. */
    val SheetTitle = role(26, 34, FontWeight.Medium)

    /** The current book's title on "Your stories". */
    val BookTitle = role(22, 28, FontWeight.Medium)

    /** A heading inside a chapter, and the head of a section or a card. */
    val Heading = role(20, 28, FontWeight.Medium)

    /** The book's text. */
    val Reading = role(19, 32)

    // Row titles, 17 to 19
    val Person = role(19, 26, FontWeight.Medium)
    val PersonSpeaking = role(19, 26, FontWeight.SemiBold)

    /** The only italic in the app: a person the story has not named yet. */
    val PersonUnnamed = role(19, 26, italic = true)
    val Chapter = role(18, 26)
    val ChapterCurrent = role(18, 26, FontWeight.SemiBold)
    val Choice = role(18, 26)
    val ChoiceSelected = role(18, 26, FontWeight.Medium)
    val Row = role(17, 24)
    val RowStrong = role(17, 24, FontWeight.Medium)

    // Interface, in the sans, 17 to 13
    val Button = ui(17, 24, FontWeight.Medium)
    val ButtonOutline = ui(16, 22, FontWeight.Medium)
    val ButtonSmall = ui(15, 20, FontWeight.Medium)
    val Link = ui(16, 24)
    val Pace = ui(16, 22)
    val Label = ui(15, 20)
    val Note = ui(15, 22)

    /** Secondary lines: states, voices, what is ready. */
    val Secondary = ui(14, 20)

    /** The head of a group of settings or a small caption over a count: spaced capitals. */
    val Eyebrow = ui(12, 16, FontWeight.Medium, tracking = 0.08)

    /** A tab of Settings. */
    val Tab = ui(15, 20, FontWeight.Medium)

    // Preparation: the step being worked on, and its count in figures.

    /** What preparation is doing now, beside its count. */
    val Stage = ui(17, 22, FontWeight.Medium)

    /** The count inside the preparation's ring: "4/8", "43%". */
    val Figure = ui(22, 26, FontWeight.SemiBold, tracking = -0.02)

    /** The same count when it is five characters or more: "11/36". */
    val FigureCompact = ui(17, 20, FontWeight.SemiBold, tracking = -0.02)

    /** The count's smaller companion: "of 8 chapters", "left". */
    val FigureNote = ui(13, 16)

    // The cover is a drawn picture: its title is sized in dp with the cover (see Measure), not by
    // the font scale. Its family and weight are still decided here.
    val CoverTitleWeight = FontWeight.Medium

    /** Material components (fields, switches, the kept panels) take the family from here. */
    val Material: Typography =
        Typography().let { base ->
            Typography(
                displayLarge = base.displayLarge.copy(fontFamily = Family),
                displayMedium = base.displayMedium.copy(fontFamily = Family),
                displaySmall = base.displaySmall.copy(fontFamily = Family),
                headlineLarge = base.headlineLarge.copy(fontFamily = Family),
                headlineMedium = base.headlineMedium.copy(fontFamily = Family),
                headlineSmall = SheetTitle,
                titleLarge = Heading,
                titleMedium = RowStrong,
                titleSmall = base.titleSmall.copy(fontFamily = Ui),
                bodyLarge = Row,
                bodyMedium = Note,
                bodySmall = Secondary,
                labelLarge = ButtonSmall,
                labelMedium = base.labelMedium.copy(fontFamily = Ui),
                labelSmall = base.labelSmall.copy(fontFamily = Ui),
            )
        }
}
