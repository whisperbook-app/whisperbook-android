package com.whisperbook.modular

import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure-Kotlin representation of one pinned model pack manifest under `assets/models/`
 * (ADR 0030). Holds zero Android framework types so catalog discovery, migration, selection,
 * and CAS refcounting are directly JVM unit-testable.
 */
internal data class PackManifest(
    val packId: String,
    val module: String,
    val profileId: String,
    val engineId: String,
    val runtime: String,
    val runtimeVersion: String,
    val title: String,
    val description: String,
    val languages: List<String>,
    val presetIds: List<String>,
    val voiceLabels: Map<String, String>,
    val voiceGenders: Map<String, String>,
    val license: String,
    val licenseUrl: String,
    val requiresAcceptance: Boolean,
    val distribution: String,
    val files: List<JSONObject>,
    val refs: List<JSONObject>,
    val totalBytes: Long,
    val raw: JSONObject,
) {
    val isVoice: Boolean
        get() = module == "voice" || module.startsWith("voice-")

    val downloadable: Boolean
        get() =
            distribution == DISTRIBUTION_DIRECT_URL &&
                files.isNotEmpty() &&
                files.all { it.optString("url").isNotEmpty() }

    fun requireLicenseAcceptance(accepted: Boolean) {
        check(!requiresAcceptance || accepted) { "Accept the model license before installing $title." }
    }

    companion object {
        const val DISTRIBUTION_DIRECT_URL = "direct_url"
        const val DISTRIBUTION_LOCAL_IMPORT = "local_import"

        fun parse(jsonText: String): PackManifest {
            val raw = JSONObject(jsonText)
            val packId = raw.getString("pack_id")
            val module = raw.getString("module")
            val profileId = raw.getString("profile_id")
            val engineId = raw.optString("engine_id").ifEmpty { profileId }
            val runtime = raw.optString("runtime")
            val runtimeVersion = raw.optString("runtime_version")
            val title = raw.getString("title")
            val description = raw.optString("description")
            val license = raw.getString("license")
            val licenseUrl = raw.optString("license_url")
            val requiresAcceptance = raw.optBoolean("requires_acceptance", false)

            val languages =
                raw.optJSONArray("languages")?.let { arr ->
                    (0 until arr.length()).map { arr.getString(it) }
                }
                    ?: when {
                        module == "voice" || module.startsWith("voice-") || module == CastRouting.QWEN ->
                            listOf("en", "fr")
                        else -> listOf("en")
                    }

            val voiceLabels = linkedMapOf<String, String>()
            val voiceGenders = linkedMapOf<String, String>()
            val presetIds =
                raw.optJSONArray("voices")?.let { arr ->
                    (0 until arr.length()).map { idx ->
                        val v = arr.getJSONObject(idx)
                        val id = v.getString("voice_id")
                        v.optString("label").takeIf { it.isNotEmpty() }?.let { voiceLabels[id] = it }
                        v.optString("gender").takeIf { it.isNotEmpty() }?.let { voiceGenders[id] = it }
                        id
                    }
                }
                    ?: raw.optJSONArray("preset_ids")?.let { arr ->
                        (0 until arr.length()).map { arr.getString(it) }
                    }
                    ?: emptyList()

            val filesArray = raw.getJSONArray("files")
            val files = (0 until filesArray.length()).map { filesArray.getJSONObject(it) }
            val refs = files.map { it.getJSONObject("artifact") }
            val totalBytes = refs.sumOf { it.getLong("byte_length") }

            val allHaveUrls = files.isNotEmpty() && files.all { it.optString("url").isNotEmpty() }
            val declaredDist = raw.optString("distribution")
            val distribution =
                when {
                    declaredDist == DISTRIBUTION_LOCAL_IMPORT -> DISTRIBUTION_LOCAL_IMPORT
                    declaredDist == DISTRIBUTION_DIRECT_URL -> DISTRIBUTION_DIRECT_URL
                    allHaveUrls -> DISTRIBUTION_DIRECT_URL
                    else -> DISTRIBUTION_LOCAL_IMPORT
                }

            return PackManifest(
                packId = packId,
                module = module,
                profileId = profileId,
                engineId = engineId,
                runtime = runtime,
                runtimeVersion = runtimeVersion,
                title = title,
                description = description,
                languages = languages,
                presetIds = presetIds,
                voiceLabels = voiceLabels,
                voiceGenders = voiceGenders,
                license = license,
                licenseUrl = licenseUrl,
                requiresAcceptance = requiresAcceptance,
                distribution = distribution,
                files = files,
                refs = refs,
                totalBytes = totalBytes,
                raw = raw,
            )
        }
    }
}

/**
 * Multi-pack catalog discovered from `assets/models/`. Keyed canonically by [PackManifest.packId],
 * while resolving legacy module aliases (`"voice"`, `"cast"`, `"cast-ranker"`) for full v2.0/v2.1
 * compatibility.
 */
internal class ModelCatalog(manifests: List<PackManifest>) {
    val packs: List<PackManifest> =
        manifests.sortedWith(
            compareBy<PackManifest>(
                {
                    when {
                        it.module == "voice" -> 0
                        it.isVoice -> 1
                        it.module == CastRouting.QWEN -> 2
                        it.module == CastRouting.RANKER -> 3
                        else -> 4
                    }
                },
                { it.packId },
            )
        )

    private val byPackId: Map<String, PackManifest> = packs.associateBy { it.packId }
    private val byLegacyModule: Map<String, PackManifest> =
        buildMap {
            for (pack in packs) {
                putIfAbsent(pack.module, pack)
            }
        }
    private val byProfileId: Map<String, PackManifest> =
        buildMap {
            for (pack in packs) {
                putIfAbsent(pack.profileId, pack)
            }
        }

    val packIds: List<String>
        get() = packs.map { it.packId }

    fun find(idOrAlias: String): PackManifest? = byPackId[idOrAlias] ?: byLegacyModule[idOrAlias]

    fun require(idOrAlias: String): PackManifest =
        find(idOrAlias) ?: throw IllegalArgumentException("Unknown model pack: $idOrAlias")

    fun findByProfileId(profileId: String): PackManifest? = byProfileId[profileId]

    fun voicePacks(language: String? = null): List<PackManifest> =
        packs.filter { pack ->
            pack.isVoice && (language == null || language in pack.languages)
        }

    fun allDigests(): Set<String> =
        packs.flatMap { pack -> pack.refs.map { it.getString("sha256") } }.toSet()

    fun containsAsset(sha256: String, byteLength: Long): Boolean =
        packs.any { pack ->
            pack.refs.any {
                it.getString("sha256") == sha256 && it.getLong("byte_length") == byteLength
            }
        }

    companion object {
        fun fromJsonStrings(rawManifests: List<String>): ModelCatalog =
            ModelCatalog(rawManifests.map(PackManifest::parse))
    }
}

/**
 * Persists multi-pack selection state in `selection.json`, migrating seamlessly from v2.1's
 * legacy `{ "voice": true, "cast": false }` format to v2's per-language active voice pack map
 * and pack-ID-keyed cast toggles (ADR 0014 + ADR 0030).
 */
internal class PackSelectionStore(
    private val catalog: ModelCatalog,
    private val selectionFile: File,
) {
    private data class State(
        val activeVoiceByLanguage: MutableMap<String, String?>,
        val selectedNonVoice: MutableMap<String, Boolean>,
    )

    private fun readState(): State {
        val raw = runCatching { JSONObject(selectionFile.readText()) }.getOrDefault(JSONObject())
        val activeVoice = linkedMapOf<String, String?>()
        val selectedNonVoice = linkedMapOf<String, Boolean>()

        val defaultVoice = catalog.find("voice")
        if (raw.optInt("schema_version", 1) >= 2 && raw.has("active_voice_by_language")) {
            val voiceObj = raw.optJSONObject("active_voice_by_language") ?: JSONObject()
            voiceObj.keys().forEach { lang ->
                val value = if (voiceObj.isNull(lang)) null else voiceObj.optString(lang).takeIf { it.isNotEmpty() }
                activeVoice[lang] = value?.let { catalog.find(it)?.packId }
            }
            // Ensure languages served by the default voice pack have an entry if never mentioned.
            defaultVoice?.languages?.forEach { lang ->
                if (!voiceObj.has(lang)) {
                    activeVoice[lang] = defaultVoice.packId
                }
            }
            val packsObj = raw.optJSONObject("selected_packs") ?: JSONObject()
            packsObj.keys().forEach { key ->
                val canonical = catalog.find(key)?.packId ?: key
                selectedNonVoice[canonical] = packsObj.optBoolean(key, false)
            }
        } else {
            // Migrate legacy v1/v2.1 flat `{ "<module>": <bool> }` format.
            val legacyVoiceOn = raw.optBoolean("voice", true)
            defaultVoice?.languages?.forEach { lang ->
                activeVoice[lang] = if (legacyVoiceOn) defaultVoice.packId else null
            }
            for (pack in catalog.packs) {
                if (!pack.isVoice) {
                    val on =
                        when {
                            raw.has(pack.packId) -> raw.optBoolean(pack.packId, false)
                            raw.has(pack.module) -> raw.optBoolean(pack.module, false)
                            else -> false
                        }
                    selectedNonVoice[pack.packId] = on
                }
            }
        }

        return State(activeVoice, selectedNonVoice)
    }

    private fun persist(state: State, writeAtomic: (File, ByteArray) -> Unit) {
        val voiceJson = JSONObject()
        state.activeVoiceByLanguage.forEach { (lang, packId) ->
            voiceJson.put(lang, packId ?: JSONObject.NULL)
        }
        val nonVoiceJson = JSONObject()
        state.selectedNonVoice.forEach { (packId, on) -> nonVoiceJson.put(packId, on) }
        val payload =
            JSONObject()
                .put("schema_version", 2)
                .put("active_voice_by_language", voiceJson)
                .put("selected_packs", nonVoiceJson)
        writeAtomic(selectionFile, payload.toString().toByteArray())
    }

    /** Returns the active neural voice pack for [language], or null when offline system TTS is chosen. */
    fun activeVoicePack(language: String): PackManifest? {
        val state = readState()
        val packId = state.activeVoiceByLanguage[language] ?: return null
        return catalog.find(packId)?.takeIf { it.isVoice && language in it.languages }
    }

    fun isSelected(idOrAlias: String): Boolean {
        val pack = catalog.find(idOrAlias) ?: return false
        val state = readState()
        return if (pack.isVoice) {
            pack.languages.any { lang -> state.activeVoiceByLanguage[lang] == pack.packId }
        } else {
            state.selectedNonVoice[pack.packId] ?: false
        }
    }

    fun select(idOrAlias: String, enabled: Boolean, writeAtomic: (File, ByteArray) -> Unit) {
        val pack = catalog.find(idOrAlias) ?: return
        val state = readState()
        if (pack.isVoice) {
            for (lang in pack.languages) {
                if (enabled) {
                    state.activeVoiceByLanguage[lang] = pack.packId
                } else if (state.activeVoiceByLanguage[lang] == pack.packId) {
                    state.activeVoiceByLanguage[lang] = null
                }
            }
        } else {
            state.selectedNonVoice[pack.packId] = enabled
        }
        persist(state, writeAtomic)
    }

    fun selectVoiceForLanguage(
        language: String,
        packIdOrNull: String?,
        writeAtomic: (File, ByteArray) -> Unit,
    ) {
        val state = readState()
        if (packIdOrNull == null) {
            state.activeVoiceByLanguage[language] = null
        } else {
            val pack = catalog.require(packIdOrNull)
            require(pack.isVoice && language in pack.languages) {
                "Pack ${pack.packId} does not support language $language."
            }
            state.activeVoiceByLanguage[language] = pack.packId
        }
        persist(state, writeAtomic)
    }
}

/**
 * Pure-Kotlin install marker verification (with legacy `<module>.installed` compatibility) and
 * CAS-refcounted uninstall across all packs in [ModelCatalog].
 */
internal class PackInstallStore(
    private val catalog: ModelCatalog,
    private val home: File,
    private val store: File,
    private val canonicalDigest: (JSONObject) -> String,
) {
    fun markerFile(pack: PackManifest): File = File(home, "${pack.packId}.installed")

    private fun legacyMarkerFile(pack: PackManifest): File = File(home, "${pack.module}.installed")

    fun objectFile(ref: JSONObject): File = File(store, "objects/${ref.getString("sha256")}")

    private fun matchesManifest(marker: File, pack: PackManifest, digest: String): Boolean {
        val saved = runCatching { marker.readText() }.getOrNull() ?: return false
        if (saved == digest) return true
        // 2.3 described the vendor config and tokenizer as canonical JSON. Only accept that
        // precise previous manifest, including every digest, size and download URL.
        if (pack.engineId != "phonon") return false
        val previous = JSONObject(pack.raw.toString())
        if (pack.packId == "phonon-40m-fr-q8-2026-10-20") {
            // The license link previously opened the model card rather than the CC BY-NC legal text.
            previous.put("license_url", "https://huggingface.co/gradium/phonon-40m-fr")
            if (saved == canonicalDigest(previous)) return true
        }
        val files = previous.getJSONArray("files")
        for (i in 0 until files.length()) {
            val file = files.getJSONObject(i)
            if (file.optString("role") in setOf("config", "tokenizer")) {
                file.getJSONObject("artifact").put("media_type", "application/json")
            }
        }
        return saved == canonicalDigest(previous)
    }

    fun isInstalled(idOrAlias: String): Boolean {
        val pack = catalog.find(idOrAlias) ?: return false
        val expectedDigest = canonicalDigest(pack.raw)
        val hasValidMarker =
            listOf(markerFile(pack), legacyMarkerFile(pack)).any { marker ->
                marker.isFile && matchesManifest(marker, pack, expectedDigest)
            }
        if (!hasValidMarker) return false
        return pack.refs.all { ref ->
            objectFile(ref).let { it.isFile && it.length() == ref.getLong("byte_length") }
        }
    }

    fun markInstalled(idOrAlias: String, writeAtomic: (File, ByteArray) -> Unit) {
        val pack = catalog.require(idOrAlias)
        writeAtomic(markerFile(pack), canonicalDigest(pack.raw).toByteArray())
    }

    fun uninstall(idOrAlias: String): Long {
        val pack = catalog.find(idOrAlias) ?: return 0L
        markerFile(pack).delete()
        val legacy = legacyMarkerFile(pack)
        if (legacy.isFile && matchesManifest(legacy, pack, canonicalDigest(pack.raw))) {
            legacy.delete()
        }
        val otherShas =
            catalog.packs
                .filter { it.packId != pack.packId && isInstalled(it.packId) }
                .flatMap { it.refs }
                .map { it.getString("sha256") }
                .toSet()
        var freed = 0L
        for (ref in pack.refs) {
            val sha = ref.getString("sha256")
            File(home, "$sha.part").delete()
            File(home, "$sha.import").delete()
            if (sha !in otherShas) {
                val obj = objectFile(ref)
                if (obj.isFile) {
                    val len = obj.length()
                    if (obj.delete()) freed += len
                }
            }
        }
        return freed
    }
}
