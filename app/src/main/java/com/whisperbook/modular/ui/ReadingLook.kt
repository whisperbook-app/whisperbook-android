package com.whisperbook.modular.ui

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextStyle
import androidx.core.content.edit

/** Day, night, or as the phone is (UX review, 2026-12-02: no reading settings at all). */
internal enum class LookTheme { Automatic, Day, Night }

/** The book's text a step smaller or larger; the rest of the app keeps its size. */
internal enum class TextSize(val scale: Float) {
    Smaller(0.9f),
    Normal(1f),
    Larger(1.15f),
    Largest(1.3f),
}

/** How the reader wants the book to look. */
internal data class ReadingLook(
    val theme: LookTheme = LookTheme.Automatic,
    val size: TextSize = TextSize.Normal,
) {
    /** True for the night design: chosen, or the phone's dark mode when automatic. */
    fun night(systemNight: Boolean): Boolean =
        when (theme) {
            LookTheme.Automatic -> systemNight
            LookTheme.Day -> false
            LookTheme.Night -> true
        }

    companion object {
        /** A saved look; anything unknown or missing reads as the default. */
        fun read(theme: String?, size: String?) =
            ReadingLook(
                LookTheme.entries.firstOrNull { it.name == theme } ?: LookTheme.Automatic,
                TextSize.entries.firstOrNull { it.name == size } ?: TextSize.Normal,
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
        current = ReadingLook.read(prefs.getString("theme", null), prefs.getString("size", null))
    }

    fun save(context: Context, look: ReadingLook) {
        current = look
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit {
            putString("theme", look.theme.name)
            putString("size", look.size.name)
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
