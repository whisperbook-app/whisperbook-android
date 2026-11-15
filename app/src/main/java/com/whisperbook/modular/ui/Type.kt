package com.whisperbook.modular.ui

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * Every font decision of the app lives in this file: the family, and each named text role with its
 * size, line height, weight and slant. Screens use the roles and never name a font or a text size.
 *
 * The design sets everything, reading text and interface alike, in ONE family: Literata. Its font
 * files are not in the project yet, so [Family] is the platform serif for now. To use Literata: add
 * its files under res/font and point [Family] at them. Nothing else changes.
 */
internal object Type {
    /** The one family. Literata in the design. */
    val Family: FontFamily = FontFamily.Serif

    private fun role(
        size: Int,
        line: Int,
        weight: FontWeight = FontWeight.Normal,
        italic: Boolean = false,
    ) =
        TextStyle(
            fontFamily = Family,
            fontWeight = weight,
            fontStyle = if (italic) FontStyle.Italic else FontStyle.Normal,
            fontSize = size.sp,
            lineHeight = line.sp,
        )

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

    // Interface, 16 and 15
    val Button = role(17, 24, FontWeight.Medium)
    val ButtonOutline = role(16, 22, FontWeight.Medium)
    val ButtonSmall = role(15, 20, FontWeight.Medium)
    val Link = role(16, 24)
    val Pace = role(16, 22)
    val Label = role(15, 20)
    val Note = role(15, 22)

    /** Secondary lines: states, voices, what is ready. */
    val Secondary = role(14, 20)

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
                titleSmall = base.titleSmall.copy(fontFamily = Family),
                bodyLarge = Row,
                bodyMedium = Note,
                bodySmall = Secondary,
                labelLarge = ButtonSmall,
                labelMedium = base.labelMedium.copy(fontFamily = Family),
                labelSmall = base.labelSmall.copy(fontFamily = Family),
            )
        }
}
