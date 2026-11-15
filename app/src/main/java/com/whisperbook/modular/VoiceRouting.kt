package com.whisperbook.modular

/** Defaults for new imports only. Existing books always resolve their immutable profile. */
internal object VoiceRouting {
    fun defaultAdapterVersion(module: String): String =
        if (module in setOf("document", "voice", "voice-fr")) "1.1.0" else "1.0.0"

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
