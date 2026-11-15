package com.whisperbook.modular

import java.lang.ref.WeakReference
import org.json.JSONObject

/** One weak, verified immutable CAS reading view; never a book, cursor or authority snapshot. */
internal object SharedReadingView {
    private val lock = Any()
    private var referenceKey: String? = null
    private var reference = WeakReference<JSONObject>(null)
    private val fields = setOf("schema_id", "schema_version", "sha256", "media_type", "byte_length")

    fun resolve(ref: JSONObject?, verifiedLoader: () -> JSONObject): JSONObject? {
        if (ref == null || ref.keys().asSequence().toSet() != fields ||
            ref.optString("schema_id") != "whisperbook.reading_book" ||
            ref.optString("media_type") != "application/json" ||
            !integer(ref.opt("schema_version")) || ref.optLong("schema_version") != 1L ||
            !integer(ref.opt("byte_length")) || ref.optLong("byte_length", -1) < 0 ||
            !ref.optString("sha256").matches(Regex("[a-f0-9]{64}"))) return null
        val key = NativeComposition.canonical(ref)
        return synchronized(lock) {
            if (referenceKey == key) reference.get()?.let { return@synchronized it }
            // The caller must verify the CAS bytes before creating this private view.
            val view = verifiedLoader()
            referenceKey = key
            reference = WeakReference(view)
            view
        }
    }

    private fun integer(value: Any?) = value is Int || value is Long
}
