package com.whisperbook.modular

import android.content.Context
import com.whisperbook.modular.ui.PackFacts
import com.whisperbook.modular.ui.PackKind
import com.whisperbook.modular.ui.PackSetup
import com.whisperbook.modular.ui.PackWords
import com.whisperbook.modular.ui.Packs

/**
 * The pinned catalog's packs as the facts the model pages show ([PackFacts]).
 * Driven directly from [ModelPacks.allPacks] (ADR 0030) so any newly added manifest under
 * `assets/models/` renders without hardcoded per-model branches.
 */
internal object ModelPackFacts {
    fun read(context: Context, packs: ModelPacks, npuDevice: Boolean, gpuDevice: Boolean): List<PackFacts> {
        val status = packs.status()
        val working = status.optString("state") in listOf("downloading", "importing")
        val running = working && packs.setupRunning()
        val statusTarget = status.optString("module")
        return packs.allPacks().map { pack ->
            val ranker = pack.module in RANKERS
            val bytes = pack.totalBytes
            val fits =
                !((pack.module == CastRouting.RANKER_NPU && !npuDevice) ||
                    (pack.module == CastRouting.RANKER_GPU && !gpuDevice))
            val matchesStatus = statusTarget == pack.packId || statusTarget == pack.module
            PackFacts(
                id = pack.packId,
                title =
                    when {
                        pack.module == CastRouting.QWEN -> "Character understanding · Experimental"
                        pack.engineId == "supertonic3" -> "Supertonic 3 neural voices"
                        else -> pack.title
                    },
                kind =
                    when {
                        pack.isVoice -> PackKind.Voice
                        ranker -> PackKind.Speakers
                        else -> PackKind.Characters
                    },
                description =
                    if (pack.engineId == "supertonic3")
                        "Supertonic 3 · English and French · 10 expressive neural voices"
                    else pack.description,
                languages = pack.languages,
                bytes = bytes,
                license = pack.license,
                licenseUrl = pack.licenseUrl.takeIf { it.isNotBlank() },
                requiresAcceptance = pack.requiresAcceptance,
                files = pack.files.size,
                installed = packs.installed(pack.packId),
                selected = packs.selected(pack.packId),
                downloadable = pack.downloadable,
                fitsPhone = fits,
                setup =
                    if (!matchesStatus) null
                    else
                        PackSetup(
                            state = status.optString("state"),
                            message = status.optString("message"),
                            bytes = status.optLong("bytes"),
                            running = running,
                        ),
                words = words(context, pack, ranker, fits, pack.files.size, bytes),
            )
        }
    }

    private val RANKERS = setOf(CastRouting.RANKER, CastRouting.RANKER_NPU, CastRouting.RANKER_GPU)

    private fun words(
        context: Context,
        pack: PackManifest,
        ranker: Boolean,
        fits: Boolean,
        files: Int,
        bytes: Long,
    ): PackWords {
        val voice = pack.isVoice
        val module = pack.module
        return PackWords(
            note =
                when {
                    module == CastRouting.QWEN ->
                        context.getString(R.string.pack_note_cast, ProcessorFailure.CHARACTER_MODEL_HINT)
                    module == CastRouting.RANKER_GPU && !fits -> context.getString(R.string.pack_note_gpu_absent)
                    module == CastRouting.RANKER_NPU && !fits -> context.getString(R.string.pack_note_npu_absent)
                    module == CastRouting.RANKER_GPU -> context.getString(R.string.pack_note_gpu)
                    module == CastRouting.RANKER_NPU -> context.getString(R.string.pack_note_npu)
                    ranker -> context.getString(R.string.pack_note_ranker)
                    pack.requiresAcceptance -> context.getString(R.string.pack_license_required)
                    else -> null
                },
            use =
                context.getString(
                    when {
                        voice && pack.languages == listOf("fr") -> R.string.pack_use_voice_fr
                        voice -> R.string.pack_use_voice_en
                        ranker -> R.string.pack_use_ranker
                        else -> R.string.pack_use_cast
                    }
                ),
            off =
                context.getString(
                    when {
                        voice -> R.string.pack_off_voice
                        ranker -> R.string.pack_off_ranker
                        else -> R.string.pack_off_cast
                    }
                ),
            missing = context.getString(if (voice) R.string.pack_missing_voice else R.string.pack_missing_cast),
            importHint =
                when {
                    pack.engineId == "supertonic3" -> context.getString(R.string.pack_import_voice_en)
                    voice && files > 1 -> context.getString(
                        R.string.pack_import_voice_zip,
                        pack.files.joinToString(", ") { it.getString("filename") },
                    )
                    voice -> context.getString(
                        R.string.pack_import_voice_file,
                        pack.files.single().getString("filename"),
                    )
                    ranker -> context.resources.getQuantityString(R.plurals.pack_import_ranker, files, files, Packs.size(bytes))
                    else -> context.getString(R.string.pack_import_cast)
                },
        )
    }
}
