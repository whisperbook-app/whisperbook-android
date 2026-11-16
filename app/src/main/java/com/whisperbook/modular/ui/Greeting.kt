package com.whisperbook.modular.ui

/**
 * The greeting at the top of "Your stories" for the given hour of the day (0 to 23; an hour outside
 * the day wraps around the clock).
 *
 * Morning runs from five to eleven, the afternoon from noon to five, and the evening from six
 * through the night. There is no "Good night": that takes leave, and whoever opens a story at two
 * in the morning is arriving.
 */
fun greetingFor(hour: Int): String =
    when (hour.mod(24)) {
        in 5..11 -> "Good morning"
        in 12..17 -> "Good afternoon"
        else -> "Good evening"
    }
