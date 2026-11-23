package com.whisperbook.modular

import com.whisperbook.modular.ui.VoiceNames

/**
 * Voices by gender (whisperbook-contracts, `cast.candidate_gender.v1`): the gender the app states for
 * each voice of the library it gives `voice.suggest`, and the storyteller's voice that results.
 *
 * Only what is known is stated; anything else is "unknown", which Voice treats as no preference.
 * - Supertonic: presets 0 to 4 are female and 5 to 9 male. These are Supertonic's own F and M labels,
 *   and the pitch measured on the owner's phone agrees: 172 to 219 Hz against 93 to 124 Hz
 *   ([VoiceNames]).
 * - Piper's French voices: unknown. Their catalog states no gender and none was measured here.
 * - An Android system voice: only what its own name states ("en-us-x-sfg#female_1-local").
 */
internal object VoiceGenders {
    const val FEATURE = "cast.candidate_gender.v1"

    fun supertonic(preset: String): String =
        when (VoiceNames.of("Supertonic 3", preset, null)?.gender) {
            VoiceNames.Gender.Female -> "female"
            VoiceNames.Gender.Male -> "male"
            null -> "unknown"
        }

    fun system(voiceName: String): String {
        val lower = voiceName.lowercase()
        return when {
            "#female" in lower -> "female"
            "#male" in lower -> "male"
            else -> "unknown"
        }
    }

    /**
     * The storyteller's voice: the listener's own choice when there is one, else the one Voice
     * suggested (by the storyteller's gender), else the library's first voice, as before. A voice
     * that is not in the library is never chosen.
     */
    fun narrator(wanted: String?, suggested: String?, available: List<String>): String? =
        when {
            wanted != null -> wanted.takeIf { it in available }
            suggested != null && suggested in available -> suggested
            else -> available.firstOrNull()
        }

    /**
     * Whether `cast.reconcile` should give candidates their genders: only where the Cast that runs
     * is this app's own. A companion's Cast may predate the feature and would refuse the request.
     */
    fun castRunsLocally(castProfileId: String, offloading: Boolean): Boolean =
        castProfileId != "default" || !offloading
}
