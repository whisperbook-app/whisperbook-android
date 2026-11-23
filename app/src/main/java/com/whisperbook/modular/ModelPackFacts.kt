package com.whisperbook.modular

import android.content.Context
import com.whisperbook.modular.ui.PackFacts
import com.whisperbook.modular.ui.PackKind
import com.whisperbook.modular.ui.PackSetup
import com.whisperbook.modular.ui.PackWords
import com.whisperbook.modular.ui.Packs

/**
 * The pinned catalog's packs as the facts the model pages show ([PackFacts]). The titles and words
 * are the ones the earlier Offline models sheet used; only where they are shown changed.
 */
internal object ModelPackFacts {
    fun read(context: Context, packs: ModelPacks, npuDevice: Boolean, gpuDevice: Boolean): List<PackFacts> {
        val status = packs.status()
        val working = status.optString("state") in listOf("downloading", "importing")
        val running = working && packs.setupRunning()
        return ModelPacks.MODULES.map { module ->
            val catalog = packs.catalog(module)
            val ranker = module in RANKERS
            val bytes = packs.total(module)
            val fits =
                !((module == CastRouting.RANKER_NPU && !npuDevice) ||
                    (module == CastRouting.RANKER_GPU && !gpuDevice))
            PackFacts(
                id = module,
                title =
                    when (module) {
                        CastRouting.QWEN -> "Character understanding · Experimental"
                        "voice" -> "English neural voices"
                        else -> catalog.getString("title")
                    },
                kind =
                    when {
                        module.startsWith("voice") -> PackKind.Voice
                        ranker -> PackKind.Speakers
                        else -> PackKind.Characters
                    },
                description =
                    if (module == "voice")
                        "Supertonic 3 · English · ten presets. Older French books retain their original profile with a warning."
                    else catalog.getString("description"),
                languages =
                    when (module) {
                        "voice-fr" -> listOf("fr")
                        CastRouting.QWEN -> listOf("en", "fr")
                        else -> listOf("en")
                    },
                bytes = bytes,
                license = catalog.getString("license"),
                files = catalog.getJSONArray("files").length(),
                installed = packs.installed(module),
                selected = packs.selected(module),
                downloadable = packs.downloadable(module),
                fitsPhone = fits,
                setup =
                    if (status.optString("module") != module) null
                    else
                        PackSetup(
                            state = status.optString("state"),
                            message = status.optString("message"),
                            bytes = status.optLong("bytes"),
                            running = running,
                        ),
                words = words(context, module, ranker, fits, catalog.getJSONArray("files").length(), bytes),
            )
        }
    }

    private val RANKERS = setOf(CastRouting.RANKER, CastRouting.RANKER_NPU, CastRouting.RANKER_GPU)

    private fun words(
        context: Context,
        module: String,
        ranker: Boolean,
        fits: Boolean,
        files: Int,
        bytes: Long,
    ): PackWords {
        val voice = module.startsWith("voice")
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
                    else -> null
                },
            use =
                context.getString(
                    when {
                        module == "voice" -> R.string.pack_use_voice_en
                        module == "voice-fr" -> R.string.pack_use_voice_fr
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
                    module == "voice" -> context.getString(R.string.pack_import_voice_en)
                    module == "voice-fr" -> context.getString(R.string.pack_import_voice_fr)
                    ranker -> context.resources.getQuantityString(R.plurals.pack_import_ranker, files, files, Packs.size(bytes))
                    else -> context.getString(R.string.pack_import_cast)
                },
        )
    }
}
