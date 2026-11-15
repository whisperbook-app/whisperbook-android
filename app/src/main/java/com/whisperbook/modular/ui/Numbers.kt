package com.whisperbook.modular.ui

/** Numbers the way the design writes them: in words where practical, otherwise digits. */
internal object Numbers {
    private val small =
        listOf(
            "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
            "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen",
            "eighteen", "nineteen",
        )
    private val tens =
        listOf("", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")

    /** "twelve", "forty-two"; digits from one hundred up and for negative numbers. */
    fun words(value: Int): String =
        when {
            value < 0 || value > 99 -> value.toString()
            value < 20 -> small[value]
            value % 10 == 0 -> tens[value / 10]
            else -> "${tens[value / 10]}-${small[value % 10]}"
        }

    /** The same, starting a sentence: "Twelve". */
    fun sentenceWords(value: Int): String = words(value).replaceFirstChar { it.uppercase() }

    /** A reading pace as the player shows it: "1×", "1.25×". */
    fun pace(speed: Float): String {
        val hundredths = Math.round(speed * 100)
        val whole = hundredths / 100
        val rest = hundredths % 100
        return when {
            rest == 0 -> "$whole×"
            rest % 10 == 0 -> "$whole.${rest / 10}×"
            else -> "$whole.${rest.toString().padStart(2, '0')}×"
        }
    }

    /** The pace after [speed] in the player's short cycle. */
    fun nextPace(speed: Float): Float {
        val steps = listOf(1f, 1.25f, 1.5f, 0.75f)
        val at = steps.indexOfFirst { Math.abs(it - speed) < 0.01f }
        return steps[(at + 1) % steps.size]
    }
}
