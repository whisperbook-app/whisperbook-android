package com.whisperbook.modular.ui

import org.json.JSONObject

/** Which host's Model Library the listener is inspecting (ADR 0030). */
internal enum class ModelsTarget { Phone, Companion }

/** One catalog entry reported by Companion's `GET /v2/packs` endpoint (ADR 0030). */
internal data class CompanionPackSummary(
    val packId: String,
    val adapterId: String,
    val engineId: String,
    val profileId: String,
    val title: String,
    val description: String,
    val languages: List<String>,
    val license: String,
    val licenseUrl: String?,
    val requiresAcceptance: Boolean,
    val commercialUse: Boolean,
    val distribution: String,
    val totalBytes: Long,
    val assetsCount: Int,
    val installed: Boolean,
    val installedAt: Long?,
) {
    val downloadable: Boolean
        get() = distribution == "direct_url"
}

/** Parsed snapshot of Companion's `GET /v2/packs` payload. */
internal data class CompanionPackCatalog(
    val remoteManagementEnabled: Boolean,
    val usedBytes: Long,
    val maxDiskBytes: Long,
    val packs: List<CompanionPackSummary>,
) {
    val installed: List<CompanionPackSummary>
        get() = packs.filter { it.installed }

    val available: List<CompanionPackSummary>
        get() = packs.filter { !it.installed }

    companion object {
        fun parse(json: JSONObject): CompanionPackCatalog {
            val arr = json.optJSONArray("packs")
            val packs =
                if (arr == null) emptyList()
                else
                    (0 until arr.length()).map { idx ->
                        val item = arr.getJSONObject(idx)
                        val langsArr = item.optJSONArray("languages")
                        val langs =
                            if (langsArr == null) emptyList()
                            else (0 until langsArr.length()).map { langsArr.getString(it) }
                        CompanionPackSummary(
                            packId = item.getString("pack_id"),
                            adapterId = item.optString("adapter_id", "whisperbook-voice"),
                            engineId = item.optString("engine_id", ""),
                            profileId = item.optString("profile_id", ""),
                            title = item.optString("title", item.getString("pack_id")),
                            description = item.optString("description", ""),
                            languages = langs,
                            license = item.optString("license", ""),
                            licenseUrl =
                                if (item.isNull("license_url")) null
                                else item.optString("license_url").takeIf { it.isNotEmpty() },
                            requiresAcceptance = item.optBoolean("requires_acceptance", false),
                            commercialUse = item.optBoolean("commercial_use", true),
                            distribution = item.optString("distribution", "local_import"),
                            totalBytes = item.optLong("total_bytes", 0L),
                            assetsCount = item.optInt("assets_count", 0),
                            installed = item.optBoolean("installed", false),
                            installedAt =
                                if (item.isNull("installed_at")) null
                                else item.optLong("installed_at", 0L).takeIf { it > 0L },
                        )
                    }
            return CompanionPackCatalog(
                remoteManagementEnabled = json.optBoolean("remote_management_enabled", false),
                usedBytes = json.optLong("used_bytes", 0L),
                maxDiskBytes = json.optLong("max_disk_bytes", 0L),
                packs = packs,
            )
        }
    }
}

/** UI state for the Companion tab inside [ModelsScreen]. */
internal data class CompanionPacksState(
    val paired: Boolean = false,
    val loading: Boolean = false,
    val catalog: CompanionPackCatalog? = null,
    val workingPackId: String? = null,
    val error: String? = null,
)

/**
 * The model packs as a list of extensions (the owner, 2026-11-23: models on their own page, ready
 * for a plugin system like Tachiyomi's). Each pack describes itself with [PackFacts]; the list and
 * each pack's page are built from those facts alone, so a pack that later arrives as a plugin needs
 * only to give the same facts.
 */
internal enum class PackKind { Voice, Characters, Speakers }

/** What a pack's setup (download or import) says now, when it is about this pack. */
internal data class PackSetup(
    /** The setup's own state: `downloading`, `importing`, `ready` or `error`. */
    val state: String,
    val message: String,
    val bytes: Long,
    /** The setup process is running now. */
    val running: Boolean,
)

internal data class PackFacts(
    val id: String,
    val title: String,
    val kind: PackKind,
    val description: String,
    /** Language codes the pack serves, such as `en`. */
    val languages: List<String>,
    val bytes: Long,
    val license: String,
    /** Number of files a pack's ZIP must hold. */
    val files: Int,
    val installed: Boolean,
    /** Switched on for new books. */
    val selected: Boolean,
    /** Every file has a download source; otherwise the pack is imported. */
    val downloadable: Boolean,
    /** False when the pack needs hardware this phone does not have (an NPU or GPU pack). */
    val fitsPhone: Boolean = true,
    val setup: PackSetup? = null,
    val words: PackWords = PackWords(),
    val licenseUrl: String? = null,
    val requiresAcceptance: Boolean = false,
)

/**
 * A pack's own words on its page. They come with the pack's facts, not from the screen, so a pack
 * that arrives as a plugin brings its own.
 */
internal data class PackWords(
    /** What the listener should know before switching it on, or why this phone cannot use it. */
    val note: String? = null,
    /** Beside the switch: what switching it on does. */
    val use: String = "",
    /** Under the switch while it is off. */
    val off: String = "",
    /** While it is on but not installed. */
    val missing: String = "",
    /** What an import must hold. */
    val importHint: String = "",
)

internal sealed interface PackState {
    /** Installed and switched on for new books. */
    data object InUse : PackState

    /** Installed, switched off. */
    data object Installed : PackState

    /** Being downloaded or imported now; [fraction] of its bytes are in. */
    data class Working(val fraction: Float, val bytes: Long) : PackState

    /** A download or import stopped part way; resuming keeps what was fetched. */
    data object Stopped : PackState

    data object Download : PackState

    data object Import : PackState

    /** Needs hardware this phone does not have. */
    data object NotForPhone : PackState
}

internal data class PackRow(val facts: PackFacts, val state: PackState) {
    val id: String
        get() = facts.id
}

/** The list: what is on the phone, what can be added, what this phone cannot use. */
internal data class ModelsModel(
    val installed: List<PackRow>,
    val available: List<PackRow>,
    val notForPhone: List<PackRow>,
    /** True while any pack's setup runs: no other setup or switch until it ends. */
    val busy: Boolean,
) {
    fun row(id: String?): PackRow? = (installed + available + notForPhone).firstOrNull { it.id == id }
}

internal object Packs {
    private val working = setOf("downloading", "importing")

    /** Sizes as the earlier Offline models sheet wrote them: GB with two decimals, else MB with one. */
    fun size(bytes: Long): String =
        if (bytes >= 1_000_000_000)
            String.format(java.util.Locale.ROOT, "%.2f GB", bytes / 1_000_000_000.0)
        else String.format(java.util.Locale.ROOT, "%.1f MB", bytes / 1_000_000.0)

    fun state(facts: PackFacts): PackState {
        val setup = facts.setup
        if (setup != null && setup.state in working) {
            if (setup.running)
                return PackState.Working(
                    if (facts.bytes > 0) (setup.bytes.toFloat() / facts.bytes).coerceIn(0f, 1f) else 0f,
                    setup.bytes,
                )
            if (!facts.installed) return PackState.Stopped
        }
        return when {
            !facts.fitsPhone -> PackState.NotForPhone
            facts.installed && facts.selected -> PackState.InUse
            facts.installed -> PackState.Installed
            facts.downloadable -> PackState.Download
            else -> PackState.Import
        }
    }

    fun build(facts: List<PackFacts>): ModelsModel {
        val rows = facts.map { PackRow(it, state(it)) }
        val onPhone = { row: PackRow ->
            row.state == PackState.InUse || row.state == PackState.Installed ||
                (row.facts.installed && row.state is PackState.Working)
        }
        return ModelsModel(
            installed = rows.filter(onPhone),
            available = rows.filter { !onPhone(it) && it.state != PackState.NotForPhone },
            notForPhone = rows.filter { !onPhone(it) && it.state == PackState.NotForPhone },
            busy = rows.any { it.state is PackState.Working },
        )
    }
}
