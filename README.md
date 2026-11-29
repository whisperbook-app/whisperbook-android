# Whisperbook Android

Native Kotlin/Compose reader that imports a book, composes independent native processors (Document, Cast, Voice, Conductor) through their C ABI, and plays the narrated result with Media3.

The app version is in [app/build.gradle.kts](app/build.gradle.kts); results stay tied to their tested APKs in [VERIFICATION.md](VERIFICATION.md). The debug package is `com.whisperbook.modular.debug`.

```mermaid
flowchart LR
  UI["MainActivity + ui/ (Compose)"] --> IMP["ImportService (:import)"]
  UI --> PREP["PreparationService (:preparation)"]
  UI --> MS["ModelSetupService (:modelsetup)"]
  UI --> PB["PlaybackService (Media3)"]
  IMP --> JNI["JNI bridge (C ABI)"]
  PREP --> JNI
  JNI --> DOC[libwhisperbook_document]
  JNI --> CAST[libwhisperbook_cast]
  JNI --> VOICE[libwhisperbook_voice]
  JNI --> COND[libwhisperbook_conductor]
  MS --> PACKS["Pinned model packs (HTTPS or file import, SHA-256 verified)"]
  PB --> TAKES["Adopted WAV takes"]
  IMP -. "opt-in, per import" .-> COMP["Paired companion server (HTTPS)"]
```

```mermaid
flowchart TD
  A["Import: SAF text / EPUB / PDF, or HTTPS link"] --> B["Document: extraction (batches of at most 32 pages or 1 MiB)"]
  B --> C["Document: whole-book reading preparation"]
  C --> D["Cast: segmentation and name proposals (whole book)"]
  D --> E["Cast: attribution, first chapter"]
  E --> F["Voice: synthesis at 44,100 Hz + utterance timing"]
  F --> G["Conductor: adopt take"]
  G --> H["Media3 playback"]
  G --> I{"More chosen chapters?"}
  I -- yes --> E2["Cast then Voice, one chapter at a time"] --> G
```

| Offline pack | Use | Size |
| --- | --- | --- |
| Supertonic 3 int8 | English narration (ten presets) | 145.3 MB |
| Piper Siwis + Tom | French narration | 134.4 MB |
| Qwen3 4B Instruct 2507 Q4_K_M | Experimental character understanding (opt-in) | 2.50 GB |

## Build, test, run

Requires JDK 17, Android SDK 36, NDK 27.1.12297006, CMake 3.22.1 and the four ARM64 processor libraries in `app/src/main/jniLibs/arm64-v8a/` (minimum versions: [docs/journal.md](docs/journal.md#build)).

| Step | Command |
| --- | --- |
| Install verified native releases | `python3 scripts/install-native.py RELEASE_DIRECTORY/manifest.json --sha256 TRUSTED_MANIFEST_SHA256` |
| Optional QAIRT runtime (NPU/GPU ranker) | `python3 scripts/install-qairt.py --from DIR [DIR ...]` |
| Build APKs | `./gradlew :app:assembleDebug :app:assembleDebugAndroidTest` |
| Device tests | `./gradlew :app:connectedDebugAndroidTest` |
| Format Kotlin | `scripts/format-kotlin.sh` (check: `--dry-run --set-exit-if-changed`) |

`scripts/build-android.sh` gives repository-local Gradle and Android homes; `scripts/build-native.sh` builds local sibling sources for development only. It builds Cast with its NPU and GPU ranker paths (`--features htp,gpu`) against the QNN headers of `WHISPERBOOK_QNN_SDK` (default `~/qairt/2.52.0.261104`), stops if those headers are missing, and never installs a Cast library that lacks either path (`python3 scripts/test-build-native.py`). No credentials or model weights are bundled.

Docs: [VERIFICATION.md](VERIFICATION.md) (tested artifacts, pending gates), [DESIGN.md](DESIGN.md) (interface design); interface code in `app/src/main/java/com/whisperbook/modular/ui`.

License: MIT (application source); model and runtime notices are separate. See [LICENSE](LICENSE).

History and detailed notes: [docs/journal.md](docs/journal.md)
