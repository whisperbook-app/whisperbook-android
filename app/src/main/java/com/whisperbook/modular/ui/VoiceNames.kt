package com.whisperbook.modular.ui

/**
 * The names and descriptions the listener sees for the offline voices, in place of the engine's
 * preset labels ("Supertonic F1" ... "Supertonic M5"; the owner, 2026-11-23). Books keep their
 * recorded labels: the name is given here, when the voice is shown, so books made before this get
 * the names too and nothing recorded changes.
 *
 * Each description says only what was measured. On 2026-11-23, takes of the owner's English book on
 * the phone were measured per preset: the median pitch of each take's voiced frames (autocorrelation,
 * 4 s per take, 1 to 6 takes per preset), and characters spoken per second. Presets 0 to 4 measured
 * 172 to 219 Hz and 5 to 9 measured 93 to 124 Hz, which agrees with Supertonic's own F and M labels.
 * Presets 3 and 7 had only two and one short takes, so no pace is claimed for them.
 *
 * | Preset | Label | Pitch | Pace (chars/s) |
 * |---|---|---|---|
 * | 0 | F1 | 190 Hz | 13.0 |
 * | 1 | F2 | 203 Hz | 12.0 |
 * | 2 | F3 | 183 Hz | 13.4 |
 * | 3 | F4 | 219 Hz | (two short takes) |
 * | 4 | F5 | 172 Hz | 14.7 |
 * | 5 | M1 | 123 Hz | 14.1 |
 * | 6 | M2 | 93 Hz | 11.1 |
 * | 7 | M3 | 119 Hz | (one short take) |
 * | 8 | M4 | 124 Hz | 15.2 |
 * | 9 | M5 | 94 Hz | 15.4 |
 */
internal object VoiceNames {
    enum class Gender { Female, Male }

    /** Pitch within its own gender's range. */
    enum class Pitch { Deep, Lower, Middle, Higher, High }

    enum class Pace { Unhurried, Even, Brisk }

    data class Named(val name: String, val gender: Gender?, val pitch: Pitch?, val pace: Pace?)

    private val supertonic =
        listOf(
            Named("Claire", Gender.Female, Pitch.Middle, Pace.Even),
            Named("Maya", Gender.Female, Pitch.Higher, Pace.Even),
            Named("Elise", Gender.Female, Pitch.Middle, Pace.Even),
            Named("Lucie", Gender.Female, Pitch.High, null),
            Named("Nora", Gender.Female, Pitch.Lower, Pace.Brisk),
            Named("Hugo", Gender.Male, Pitch.Middle, Pace.Even),
            Named("Adrian", Gender.Male, Pitch.Deep, Pace.Unhurried),
            Named("Simon", Gender.Male, Pitch.Middle, null),
            Named("Marc", Gender.Male, Pitch.Middle, Pace.Brisk),
            Named("Leon", Gender.Male, Pitch.Deep, Pace.Brisk),
        )

    /** A label as books record it: "Supertonic F1" to "Supertonic M5". */
    private val supertonicLabel = Regex("""Supertonic ([FM])([1-5])""")

    /**
     * The name for a book's voice, from its preset id and recorded label. Supertonic's presets get a
     * name and what was measured; Piper's French voices keep their own names, without the engine's;
     * anything else (an Android system voice) is left as recorded, and null is returned.
     */
    fun of(engine: String?, preset: String, label: String?): Named? {
        if (engine == "Piper" || label?.startsWith("Piper ") == true)
            return label?.removePrefix("Piper ")?.takeIf { it.isNotBlank() }?.let { Named(it, null, null, null) }
        val fromLabel =
            label?.let { supertonicLabel.matchEntire(it) }?.let { match ->
                val number = match.groupValues[2].toInt() - 1
                if (match.groupValues[1] == "F") number else number + 5
            }
        val index =
            fromLabel ?: if (engine == "Supertonic 3") preset.toIntOrNull()?.takeIf { it in 0..9 } else null
        return index?.let { supertonic[it] }
    }
}
