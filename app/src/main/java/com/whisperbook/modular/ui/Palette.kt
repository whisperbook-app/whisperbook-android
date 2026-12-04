package com.whisperbook.modular.ui

/**
 * Every colour value of the app, as plain ARGB numbers so the contrast test can read them on the
 * JVM. Day is the light design; night is true black, with nothing larger than a button lit. Screens
 * never name a colour value: they use the roles of [WbColors], which are filled from here.
 */
internal data class Palette(
    /** The page. */
    val bg: Long,
    /** A sheet or a card. */
    val surface: Long,
    /** The strongest text: titles, and the sentence being spoken. */
    val ink: Long,
    /** Reading text that is not being spoken. */
    val text: Long,
    /** Secondary text. */
    val soft: Long,
    /** Hairlines. */
    val hair: Long,
    /** Dotted leaders and quiet outlines. */
    val leader: Long,
    /** The margin mark, the bookmark, the underline of a link. */
    val accent: Long,
    /** The primary button, and the words on it. */
    val buttonBg: Long,
    val buttonInk: Long,
    /**
     * Work under way: preparation's ring, its figures and its step. A cool hue of its own, so that
     * what is getting ready is never confused with the amber [accent] of the place in the book.
     */
    val work: Long,
    /** The unfilled part of the ring and of a work line. */
    val workTrack: Long,
    /** The card that holds a preparation, tinted toward [work]. */
    val workTint: Long,
) {
    companion object {
        val Day =
            Palette(
                bg = 0xFFF3F4EF,
                surface = 0xFFFAFAF6,
                ink = 0xFF1F2421,
                text = 0xFF59615C,
                soft = 0xFF68716B,
                hair = 0xFFDEE0D9,
                leader = 0xFFB4B9B0,
                accent = 0xFFA9792F,
                buttonBg = 0xFF262B28,
                buttonInk = 0xFFFAFAF6,
                work = 0xFF2C6A80,
                workTrack = 0xFFCFDDE1,
                workTint = 0xFFF0F5F4,
            )
        val Sepia =
            Palette(
                bg = 0xFFF5ECD7,
                surface = 0xFFFAF4E6,
                ink = 0xFF281F16,
                text = 0xFF4D3F30,
                soft = 0xFF5F4F3E,
                hair = 0xFFDDD1B8,
                leader = 0xFFB8AA90,
                accent = 0xFF8C5318,
                buttonBg = 0xFF33261A,
                buttonInk = 0xFFFAF4E6,
                work = 0xFF245D70,
                workTrack = 0xFFCED8D6,
                workTint = 0xFFEFECE0,
            )
        val Night =
            Palette(
                bg = 0xFF000000,
                surface = 0xFF0D0F0E,
                ink = 0xFFEDE9DE,
                text = 0xFFA6A9A1,
                soft = 0xFF8A918A,
                hair = 0xFF232725,
                leader = 0xFF3E4440,
                accent = 0xFFC99A4E,
                buttonBg = 0xFFE2DED3,
                buttonInk = 0xFF0A0C0B,
                work = 0xFF7FBFD3,
                workTrack = 0xFF1C3138,
                workTint = 0xFF0A1619,
            )

        /** Cloth colours of the drawn covers, the same in both themes. */
        val Cloth = listOf(0xFF5F7A68, 0xFF5A708A, 0xFF6E5568, 0xFF8A6E3F)
        const val COVER_INK = 0xFFF6F3EA
        const val COVER_FRAME = 0xFFC9BC93

        /** WCAG 2 contrast ratio between two opaque colours. */
        fun contrast(a: Long, b: Long): Double {
            fun channel(value: Long): Double {
                val c = value / 255.0
                return if (c <= 0.03928) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
            }
            fun luminance(color: Long) =
                0.2126 * channel((color shr 16) and 0xFF) +
                    0.7152 * channel((color shr 8) and 0xFF) +
                    0.0722 * channel(color and 0xFF)
            val first = luminance(a)
            val second = luminance(b)
            return (maxOf(first, second) + 0.05) / (minOf(first, second) + 0.05)
        }
    }
}
