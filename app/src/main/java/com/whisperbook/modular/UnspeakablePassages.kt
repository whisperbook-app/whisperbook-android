package com.whisperbook.modular

import android.util.Log
import java.time.Instant
import java.util.UUID
import org.json.JSONObject

/**
 * Passages with nothing to say. The sentence split can leave a piece made only of punctuation,
 * such as a question mark and a closing quotation mark cut from their sentence, and Voice refuses
 * to prepare text with no letter or digit (`limit_exceeded`). The preparation worker leaves such a
 * passage out with the line menu's own "leave out" correction, so playback steps over it and
 * preparation goes on. A reader's "read this too" on it does not stick: preparation leaves it out
 * again, or stops with [NOT_LEFT_OUT] if the same run already left it out once.
 */
internal object UnspeakablePassages {
    /** When the same passage comes back after it was left out: never loop on it. */
    const val NOT_LEFT_OUT = "This passage has nothing to read, and it could not be left out."

    /** Voice's rule: some character is alphabetic or a number of any kind (Rust `char::is_alphanumeric`). */
    fun hasSomethingToSay(text: String): Boolean =
        text.codePoints().anyMatch {
            Character.isAlphabetic(it) || Character.getType(it).toByte() in NUMBERS
        }

    /** Leaves out [target], a passage of [snapshot]'s book, as the line menu's "leave out" does. */
    fun leaveOut(host: NativeComposition, book: JSONObject, snapshot: JSONObject, target: JSONObject) {
        val logicalId = target.getString("logical_utterance_id")
        host.command(book.getString("id"), "correct", JSONObject().put("correction", JSONObject()
            .put("correction_id", UUID.randomUUID().toString())
            .put("logical_target_id", logicalId)
            .put("kind", "inclusion")
            .put("value", "skip")
            .put("made_at", Instant.now().toString())
            .put("anchor", ReaderLibrary.anchor(host, book, snapshot, target))))
        Log.i("WhisperbookPreparation", "Left out passage $logicalId: it has no letter or digit to read")
    }

    private val NUMBERS = setOf(Character.DECIMAL_DIGIT_NUMBER, Character.LETTER_NUMBER, Character.OTHER_NUMBER)
}
