package com.whisperbook.modular

/**
 * Chooses the voice text-normalisation profile for a NEW book (Contracts v2.0).
 * v2.0.0 Voice always advertises `enfr-reading-v2` in `semantic_settings`.
 */
internal object VoiceReadingPolicy {
    const val V2 = "enfr-reading-v2"

    fun textNormalization(capabilities: Any?, profileId: String, adapterVersion: String): String {
        val operations = (capabilities as? Map<*, *>)?.get("operations") as? List<*> ?: return V2
        var listed = 0
        for (operation in operations) {
            val profiles = (operation as? Map<*, *>)?.get("profiles") as? List<*> ?: continue
            val entries =
                profiles.filter {
                    it is Map<*, *> &&
                        it["profile_id"] == profileId &&
                        it["adapter_version"] == adapterVersion
                }
            if (entries.isEmpty()) continue
            listed++
            val advertisesV2 =
                entries.any { entry ->
                    val map = entry as Map<*, *>
                    val sem = (map["semantic_settings"] ?: map["settings"]) as? Map<*, *>
                    sem?.get("text_normalization") == V2
                }
            if (advertisesV2) return V2
        }
        return V2
    }

    /** An existing book keeps its saved profile: no profile (and no capability lookup) is made. */
    fun <T> profileToOpen(existing: Any?, fresh: () -> T): T? =
        if (existing != null) null else fresh()
}
