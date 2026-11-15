package com.whisperbook.modular

/**
 * Chooses the voice text-normalisation profile for a NEW book. v2 is requested only when the voice
 * processor that is actually loaded advertises it for the exact profile being pinned.
 */
internal object VoiceReadingPolicy {
    const val V1 = "enfr-reading-v1"
    const val V2 = "enfr-reading-v2"

    /**
     * [capabilities] is the voice `describe` document as plain maps/lists (null when unavailable or
     * unparsable). Every operation that lists [profileId] at [adapterVersion] must carry a profile
     * entry for it whose settings name v2, and at least one must list it; anything else yields v1.
     */
    fun textNormalization(capabilities: Any?, profileId: String, adapterVersion: String): String {
        val operations = (capabilities as? Map<*, *>)?.get("operations") as? List<*> ?: return V1
        var listed = 0
        for (operation in operations) {
            val profiles = (operation as? Map<*, *>)?.get("profiles") as? List<*> ?: return V1
            val entries =
                profiles.filter {
                    it is Map<*, *> &&
                        it["profile_id"] == profileId &&
                        it["adapter_version"] == adapterVersion
                }
            if (entries.isEmpty()) continue
            listed++
            val advertisesV2 =
                entries.any {
                    ((it as Map<*, *>)["settings"] as? Map<*, *>)?.get("text_normalization") == V2
                }
            if (!advertisesV2) return V1
        }
        return if (listed > 0) V2 else V1
    }

    /** An existing book keeps its saved profile: no profile (and no capability lookup) is made. */
    fun <T> profileToOpen(existing: Any?, fresh: () -> T): T? =
        if (existing != null) null else fresh()
}
