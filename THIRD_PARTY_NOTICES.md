# Third-party notices

Whisperbook Android's own source is MIT licensed ([LICENSE](LICENSE)). The app also loads native runtimes and downloads models that keep their own licences. This file lists each one this repository bundles into the APK or downloads at run time, as recorded in its build files, install scripts and pack catalogs (`app/src/main/assets/models/`). It is a record of what each project states, not legal advice.

Nothing in this list is committed to the repository: native libraries come from `scripts/install-native.py` and `scripts/install-qairt.py` (both write to the ignored `app/src/main/jniLibs/`), and model packs are downloaded or imported by the app.

The app does not yet show these notices on screen. ADR 0019 asks for that, and it is not implemented; see [README.md](README.md#licences-and-distribution).

## Native runtimes inside the APK

| Component | Version | Licence | Source | Obligation |
| --- | --- | --- | --- | --- |
| sherpa-onnx C API (`libsherpa-onnx-c-api.so`, English voice) | 2.0.1 | Apache-2.0 | https://github.com/k2-fsa/sherpa-onnx/releases/tag/v2.0.1 | Ship the licence text and any NOTICE with the app. |
| sherpa-onnx Piper C API (`libsherpa-onnx-piper.so`, French voices) | 1.13.8, commit `11afbd009a7f8c08f4bcf2fc1b265d0df4670fbf` | Apache-2.0 for sherpa-onnx itself; the library as a whole is GPL-3.0-or-later because it embeds eSpeak-ng | https://github.com/k2-fsa/sherpa-onnx/tree/11afbd009a7f8c08f4bcf2fc1b265d0df4670fbf | As for eSpeak-ng below. |
| eSpeak-ng (inside the Piper library) | commit `7251208ee427ef87e94f39d0e99b15d287224ed6` | GPL-3.0-or-later | https://github.com/csukuangfj/espeak-ng/tree/7251208ee427ef87e94f39d0e99b15d287224ed6 | An app distributed with it must be offered under GPL-3.0-compatible terms, with the licence text and the complete corresponding source (or a written offer of it). |
| piper-phonemize (inside the Piper library) | commit `f3ff95afc03640bc1399e113e83361192a2fafb4` | MIT | https://github.com/csukuangfj/piper-phonemize/tree/f3ff95afc03640bc1399e113e83361192a2fafb4 | Keep the copyright and licence notice. |
| Phonon runtime (`ptts`, built into `libwhisperbook_voice.so`) | 0.9.0 | MIT OR Apache-2.0 | https://crates.io/crates/ptts/0.9.0 | Retain the applicable licence and copyright notices. |
| ONNX Runtime (`libonnxruntime.so`, shared by both sherpa-onnx libraries and Cast) | 1.28.2 (as stated in whisperbook-cast's `Cargo.toml`) | MIT | https://github.com/microsoft/onnxruntime | Keep the copyright and licence notice. |
| llama.cpp (built into `libwhisperbook_cast.so` through the `llama-cpp-2` crate) | crate `llama-cpp-2` =0.1.161 | llama.cpp: MIT; the crate: MIT OR Apache-2.0 | https://github.com/ggml-org/llama.cpp, https://crates.io/crates/llama-cpp-2 | Keep the copyright and licence notice. |
| Qualcomm AI Runtime (QAIRT): `libQnnHtp.so`, `libQnnHtpV73Stub.so`, `libQnnHtpV73Skel.so` | 2.44.0.260225 | Proprietary: Qualcomm's AI Stack License | Qualcomm's QAIRT SDK (not redistributed here) | Optional; copied into the APK by `scripts/install-qairt.py` and pinned by SHA-256, never committed. The licence allows distribution in object code only "as incorporated in Your software application", never on its own, and forbids reverse engineering. Its text must travel with the app (ADR 0019). |
| QAIRT: `libQnnSystem.so`, `libQnnGpu.so` | 2.52.0.261104 | As above | As above | As above. |

The four `libwhisperbook_*.so` processor libraries (Document, Cast, Voice, Conductor) are MIT licensed Whisperbook modules, released from their own repositories under https://github.com/whisperbook-app.

## Java and Kotlin libraries inside the APK

From `app/build.gradle.kts` and `build.gradle.kts`. All are Apache-2.0; ship the licence text and any NOTICE.

| Library | Version |
| --- | --- |
| Jetpack Compose (BOM): `ui`, `foundation`, `material3`, `material-icons-extended` | BOM 2026.06.00 |
| `androidx.core:core-ktx` | 1.18.0 |
| `androidx.activity:activity-compose` | 1.13.0 |
| `androidx.lifecycle:lifecycle-runtime-compose` | 2.9.4 |
| `androidx.media3:media3-exoplayer`, `media3-session` | 1.9.3 |
| `org.jetbrains.kotlinx:kotlinx-coroutines-android` | 1.10.2 |
| Kotlin standard library (Kotlin Gradle plugin) | 2.1.20 |

Test-only dependencies (JUnit 4.13.2, `org.json` 20231013, AndroidX Test) and the Gradle wrapper (`gradle/wrapper/gradle-wrapper.jar`, Gradle 8.13, Apache-2.0) are not part of the app.

## Model packs the app downloads or imports

Downloaded over HTTPS from the pinned URLs in `app/src/main/assets/models/`, or imported from a file, and checked against pinned SHA-256 digests. None is bundled in the APK.

| Pack | Licence (as the catalog states it) | Source | Obligation |
| --- | --- | --- | --- |
| Supertonic 3 int8 (English narration), sherpa-onnx export dated 2026-05-11 | Weights: OpenRAIL-M; export code: MIT | https://huggingface.co/csukuangfj2/sherpa-onnx-supertonic-3-tts-int8-2026-05-11 (licence: https://huggingface.co/supertone-oss-archive/supertonic-3/blob/aafc6e32416a594460b32413efc49d7fe4ce6d46/LICENSE) | Use restrictions (the licence's Attachment A) bind every user and must be passed on. The licence text is in the app at `app/src/main/assets/licences/supertonic3-openrail-m.txt`. |
| Phonon 31M English q8 | Apache-2.0 | [Gradium model and weights licence](https://huggingface.co/gradium/phonon-31m-en/blob/0a1604157a6c659480e779361a61f809451d0d49/LICENSE), [Gradium voice embeddings](https://huggingface.co/gradium/phonon-voices) | Retain the licence and any NOTICE when redistributing. |
| Phonon 40M French q8 (local import) | Weights: CC BY-NC 4.0. Voice embeddings: Apache-2.0. | [Gradium gated model](https://huggingface.co/gradium/phonon-40m-fr), [weights licence](https://creativecommons.org/licenses/by-nc/4.0/), [Gradium voice embeddings](https://huggingface.co/gradium/phonon-voices) | The weights are for noncommercial use. Attribute Gradium when sharing under the licence. |
| Piper Siwis, `fr_FR-siwis-medium` (French narration) | CC-BY-4.0 | https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-fr_FR-siwis-medium.tar.bz2; model card: https://huggingface.co/rhasspy/piper-voices/blob/0c9c5d340496a47205a799eb046aab69334a88e9/fr/fr_FR/siwis/medium/MODEL_CARD | Attribution. Attribution line: "Siwis French voice (Piper `fr_FR-siwis-medium`), Rhasspy Piper voices; dataset https://datashare.is.ed.ac.uk/handle/10283/2353, CC BY 4.0." |
| Piper Tom, `fr_FR-tom-medium` (French narration) | AGPL-3.0 | https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/vits-piper-fr_FR-tom-medium.tar.bz2; model card: https://huggingface.co/rhasspy/piper-voices/blob/main/fr/fr_FR/tom/medium/MODEL_CARD (not pinned to a revision; none is recorded); dataset: https://git.bksp.space/Tjiho/French-tts-model-piper | AGPL-3.0: the GPL's terms, plus a source offer to anyone who uses it over a network. |
| English speaker ranker, CPU (`ranker-fp32.onnx`), NPU (`npu-htp-v73`) and GPU (`gpu-adreno-fp16`) variants | Ettin 150M base: MIT. Trained on PDNC labels: CC BY 4.0, as stated in PDNC's README (the PDNC repository has no LICENSE file). The NPU and GPU variants are compiled or converted with Qualcomm QAIRT. | https://huggingface.co/chakibmed/literary-speaker-attribution-ettin-150m; PDNC: https://github.com/Priya22/project-dialogism-novel-corpus | Attribution for PDNC (cite its LREC 2022 paper). |
| Qwen3 4B Instruct 2507, Q4_K_M GGUF (opt-in character understanding) | Apache-2.0 | https://huggingface.co/bartowski/Qwen_Qwen3-4B-Instruct-2507-GGUF; licence: https://huggingface.co/Qwen/Qwen3-4B-Instruct-2507/blob/main/LICENSE | Ship the licence text and any NOTICE. |

## Texts inside the APK

| File | Source | Status |
| --- | --- | --- |
| `app/src/main/assets/benchmark/sample.txt` | Jane Austen, *Pride and Prejudice* (1813), chapters 1 and 2 | Public domain |
| `app/src/main/assets/benchmark/voice-sample-en.txt` and the English lines of `voice-sentences.json` | Jane Austen, *Pride and Prejudice*, opening lines | Public domain |
| `app/src/main/assets/benchmark/voice-sample-fr.txt` and the French lines of `voice-sentences.json` | Alexandre Dumas, *Le Comte de Monte-Cristo*, opening of chapter 1 | Public domain |

The test books in `app/src/androidTest/assets/books/` were generated by Whisperbook's own script; see their `provenance.json`.
