package com.whisperbook.modular

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UnspeakablePassagesTest {
    @Test
    fun punctuationCutFromItsSentenceHasNothingToSay() {
        listOf("?”", "? »", "? »", "!”", "…", "* * *", "—", "", "   ").forEach {
            assertFalse("'$it' has no letter or digit", UnspeakablePassages.hasSomethingToSay(it))
        }
    }

    @Test
    fun aLetterOrADigitAnywhereIsSomethingToSay() {
        listOf("Hi?", "?” she", "42", "é", "日本", "٣").forEach {
            assertTrue("'$it' has a letter or digit", UnspeakablePassages.hasSomethingToSay(it))
        }
    }

    /** Voice uses Rust's `char::is_alphanumeric`: Unicode Alphabetic, or a number of any kind. */
    @Test
    fun itFollowsVoicesRuleNotJustLettersAndDecimalDigits() {
        // ½ (No), Ⅻ (Nl) and a Devanagari vowel sign (Mc, Other_Alphabetic): Voice prepares each.
        listOf("½", "Ⅻ", "ा").forEach {
            assertTrue("Voice would prepare '$it'", UnspeakablePassages.hasSomethingToSay(it))
        }
    }
}
