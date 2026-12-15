package com.whisperbook.modular.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.em
import androidx.core.content.edit

/** Day, sepia parchment, night, or follow system dark mode. */
internal enum class LookTheme { Automatic, Day, Sepia, Night }

/** The book's text a step smaller or larger; the rest of the app keeps its size. */
internal enum class TextSize(val scale: Float) {
    Smaller(0.9f),
    Normal(1f),
    Larger(1.15f),
    Largest(1.3f),
}

/** Reading typeface preference for story text. */
internal enum class ReadingFont(
    val label: String,
    val family: FontFamily,
    val extraTrackingEm: Float = 0f,
) {
    Serif("Book Serif", FontFamily.Serif),
    Sans("Clean Sans", FontFamily.SansSerif),
    Readable("Open Readable", FontFamily.SansSerif, extraTrackingEm = 0.03f),
    Monospace("Typewriter", FontFamily.Monospace),
}

/** Vertical rhythm multiplier for story text. */
internal enum class LineSpacing(val label: String, val multiplier: Float) {
    Compact("Compact", 0.9f),
    Normal("Normal", 1.0f),
    Relaxed("Relaxed", 1.2f),
}

/** How the reader wants the book to look. */
internal data class ReadingLook(
    val theme: LookTheme = LookTheme.Automatic,
    val size: TextSize = TextSize.Normal,
    val font: ReadingFont = ReadingFont.Serif,
    val lineSpacing: LineSpacing = LineSpacing.Normal,
) {
    /** True for the night design: chosen, or the phone's dark mode when automatic. */
    fun night(systemNight: Boolean): Boolean =
        when (theme) {
            LookTheme.Automatic -> systemNight
            LookTheme.Day, LookTheme.Sepia -> false
            LookTheme.Night -> true
        }

    fun resolvedPalette(systemNight: Boolean): Palette =
        when (theme) {
            LookTheme.Automatic -> if (systemNight) Palette.Night else Palette.Day
            LookTheme.Day -> Palette.Day
            LookTheme.Sepia -> Palette.Sepia
            LookTheme.Night -> Palette.Night
        }

    companion object {
        /** A saved look; anything unknown or missing reads as the default. */
        fun read(
            theme: String?,
            size: String?,
            font: String? = null,
            lineSpacing: String? = null,
        ) =
            ReadingLook(
                LookTheme.entries.firstOrNull { it.name == theme } ?: LookTheme.Automatic,
                TextSize.entries.firstOrNull { it.name == size } ?: TextSize.Normal,
                ReadingFont.entries.firstOrNull { it.name == font } ?: ReadingFont.Serif,
                LineSpacing.entries.firstOrNull { it.name == lineSpacing } ?: LineSpacing.Normal,
            )
    }
}

/** The look the reader chose, kept between launches and observed by every screen. */
internal object ReadingLooks {
    private const val FILE = "reading_look"

    var current by mutableStateOf(ReadingLook())
        private set

    fun load(context: Context) {
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        current =
            ReadingLook.read(
                prefs.getString("theme", null),
                prefs.getString("size", null),
                prefs.getString("font", null),
                prefs.getString("line_spacing", null),
            )
    }

    fun save(context: Context, look: ReadingLook) {
        current = look
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit {
            putString("theme", look.theme.name)
            putString("size", look.size.name)
            putString("font", look.font.name)
            putString("line_spacing", look.lineSpacing.name)
        }
    }
}

/**
 * A book's text as shown: runs of spaces, tabs and line breaks as one space. Text taken from a PDF
 * keeps the spacing of its justified lines, which left wide gaps between words on the phone.
 */
internal fun tidyText(text: String): String = text.replace(Regex("[\\s\\u00a0]+"), " ").trim()

/** [this] style at [scale] times its size and line height. */
internal fun TextStyle.scaled(scale: Float): TextStyle =
    if (scale == 1f) this else copy(fontSize = fontSize * scale, lineHeight = lineHeight * scale)

/** Applies the reader's chosen size, font family, tracking, and line spacing to reading text. */
internal fun TextStyle.readingStyled(look: ReadingLook): TextStyle {
    val sizeScale = look.size.scale
    val lineScale = sizeScale * look.lineSpacing.multiplier
    return copy(
        fontFamily = look.font.family,
        fontSize = fontSize * sizeScale,
        lineHeight = lineHeight * lineScale,
        letterSpacing = if (look.font.extraTrackingEm != 0f) look.font.extraTrackingEm.em else letterSpacing,
    )
}
