package com.whisperbook.modular

/** Defaults for new imports only. Existing books always resolve their immutable profile. */
internal object VoiceRouting {
    fun defaultAdapterVersion(module: String): String =
        when (module) {
            // 1.3.0 is the first Document that gives a text file's own title and keeps that
            // title line out of the chapters; 1.4.0 the first that keeps a chapter heading
            // coming back once per book of an omnibus PDF (not a running header); 1.5.0 the
            // first that keeps any short line coming back at page edges far apart (a reply, a
            // line of narration) instead of dropping it as a running header; 1.6.0 the first
            // that keeps a PDF paragraph whole where a printed line ends a sentence or the next
            // starts with a capital (a line under a full line continues its paragraph). A
            // request pinned lower gets none of these, whatever library is installed, so the
            // bundled library must be 1.6.0 or later.
            "document" -> "1.6.0"
            // 1.3.0 is the first Voice that trims Supertonic's silence and times a passage of
            // several sentences (the Conductor plans passages since 1.5.0); 1.4.0 the first
            // that keeps a sentence's pause after a take that ends a sentence (the player
            // plays takes back to back).
            "voice", "voice-fr" -> "1.4.0"
            else -> "1.0.0"
        }

    fun moduleForLanguage(language: String): String =
        when (language) {
            "en" -> "voice"
            "fr" -> "voice-fr"
            else -> error("Narration supports English and French only.")
        }

    fun moduleForProfile(profileId: String): String? =
        when (profileId) {
            "supertonic3-v1" -> "voice"
            "piper-fr-v1" -> "voice-fr"
            "android-system-tts-v1" -> null
            else -> error("This book’s narration profile requires a newer app.")
        }

    fun legacyFrenchWarning(language: String, profileId: String): String? =
        if (language == "fr" && profileId == "supertonic3-v1")
            "This book keeps its earlier Supertonic French voice. French short-line and number checks found intelligibility problems. To use the new French voices, import a new copy; existing recordings and position stay with this book."
        else null
}
