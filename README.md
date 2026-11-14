# Whisperbook Android

Native Kotlin/Compose reader and platform composition host, version 0.1.1. MIT licensed. This repository owns Android import, model setup, processor composition, artifact resolution and Media3 playback. Document, Cast, Voice and Conductor implementations remain independent releases accessed through their C ABI.

## Build

1. Install JDK 17, Android SDK 36, NDK 27.1.12297006 and CMake 3.22.1. Set `ANDROID_HOME`; create `local.properties` if needed.
2. Obtain independently built ARM64 native processor releases (`libwhisperbook_document.so`, `libwhisperbook_cast.so`, `libwhisperbook_voice.so`, `libwhisperbook_conductor.so`) in `app/src/main/jniLibs/arm64-v8a/`. Use `python3 scripts/install-native.py RELEASE_DIRECTORY/manifest.json --sha256 TRUSTED_MANIFEST_SHA256` to verify the manifest plus every library/header/license byte before installation; optional `native_dependencies` entries carry separately verified runtime libraries, and no sibling sources are required. `scripts/build-native.sh` is a development-only convenience that builds local sibling sources with `--locked`, isolated toolchain state and 16 KB ELF alignment; it never imports sibling implementation crates into this host.
3. Run `./gradlew :app:assembleDebug :app:assembleDebugAndroidTest`. `scripts/build-android.sh` provides repository-local Gradle and Android homes for restricted workspaces.
4. With a connected ARM64 Android device, run `./gradlew :app:connectedDebugAndroidTest` or install the debug APK. The debug package is **com.whisperbook.modular.debug**, distinct from the existing Whisperbook app.

The Gradle wrapper is pinned to 8.13. Application version is 0.1.1 / versionCode 2; bump both before a commit that changes the app. No credentials or model weights are bundled. The APK includes the pinned ARM64 sherpa-onnx 2.0.1 C API and ONNX Runtime libraries; inference implementations stay in their independent processor releases.

## Runtime

SAF imports text, EPUB and text-based PDF; explicit HTTPS link import captures supported pages with bounded downloads and redirects. Binary capture, extraction, reading preparation and EN/FR segmentation invoke independent native processors with explicit transitive grants. Unsupported or malformed content remains an error. Preparation does not create fake readiness.

Open the **Offline model setup** toolbar button to download or import the pinned packs. Neural voices use Supertonic 3 int8 (145.3 MB, ten presets, EN/FR). Character understanding uses Qwen3 4B Instruct 2507 Q4_K_M (2.50 GB, EN/FR). Neural narration is selected by default. Character understanding is an explicit experimental opt-in and is disabled when no selection is stored; installing its pack does not enable it. A missing selected pack produces an actionable setup error. Explicit switches select the structural Cast baseline or installed offline Android system speech instead. There is no inference network fallback. Character understanding is experimental: speaker proposals can be wrong and remain editable. Its checks establish real local inference, not general attribution accuracy. Voice quality remains for listening review.

The catalog in `app/src/main/assets/models/` pins source revisions, sizes and SHA-256 digests. Downloads use HTTPS, bounded redirects and resumable byte ranges; each completed file is verified before activation. Interrupted downloads keep partial files for explicit resume. Model setup runs in its own foreground `:modelsetup` process with visible progress and errors. Voice accepts a ZIP containing the seven exact catalog filenames; Cast accepts the exact pinned `.gguf`. Large files are streamed, never loaded into a Kotlin byte array. Private object-store files and weights are excluded from source control. Developer provisioning through `scripts/provision-models.py --serial SERIAL --voice-directory MODEL_DIRECTORY --cast-file MODEL_FILE` uses the same verifier as the app import; it does not bypass verification.

Local book preparation runs in `:import`; neural narration runs in `:preparation`. Each process loads only the independent C ABI implementation for its stage and is terminated when its service stops, releasing model memory independently of the reader and playback. A separate watchdog bounds a native call to 660 seconds for Cast and 120 seconds for other stages. Cast also has cooperative 600-second invocation and 120-second utterance bounds. A worker death is shown as interrupted, and accepted recordings remain in the library.

Voice prepares engine text, synthesizes actual Supertonic WAV bytes at its pinned 44,100 Hz output rate, then generates utterance-boundary timing and Conductor-adopted takes. System speech remains an explicitly selected alternative: its exact installed engine/version and offline voice library fingerprint are pinned, and actual system PCM is normalized to one output rate with the versioned 64-tap Hann-windowed sinc filter. Timing is coarse utterance boundary timing, with no forced alignment or observed-word claim. The Conductor queue is refreshed after every take, and a deferred sounding passage waits until its listening boundary changes. The private playlist exposes accepted takes only.

Media3 playback consumes immutable adopted WAV artifacts independently of preparation. It handles audio focus, headset disconnection, media notifications and listening-position updates. The book and accepted state persist locally across app restarts. A killed preparation job is reported as interrupted and can be retried; no automatic model redownload occurs. System voices may differ by device; missing EN/FR offline voices produce an actionable error when that alternative is selected.

## Interface boundary

`wb_{document,cast,voice}_call(store_path, invocation_json)` returns allocated UTF-8 NDJSON; corresponding `_free` releases it. `wb_conductor_call(db_path, request_json)` returns a JSON response and `wb_conductor_free` releases it. JNI converts standard UTF-8 explicitly and never reads processor databases. The only authored native code here is that small dynamic-library bridge. See the contracts repository's v1 schemas for operation DTOs and closed payload fields.

## Verification

Device instrumentation covers French/emoji JNI fidelity, explicit artifact grant enforcement, durable Conductor acceptance across C ABI reloads, pause/seek checkpoint semantics, real offline speech WAV production, all-chapter preparation and actual Media3 playback checkpoint completion. Full physical-device speech/UI verification and current known limits are recorded in `VERIFICATION.md`. The native libraries are local development artifacts; they are not claimed as published releases.

## Companion privacy and scope

The library's computer button opens explicit HTTPS pairing with a certificate fingerprint, one-time token, device name and authorized remote book grant. “Use for the next import” selects only that import. With neural character understanding enabled, Document work goes to the companion while Cast stays local with its selected model; the panel and import notice disclose those stages. If the structural Cast baseline is explicitly selected, Document and baseline Cast may both use the companion. Its destination and text transfer are visible before import; the selection resets afterward. Each local book stores its pinned endpoint/client/grant mapping. Execution journal keys include the durable local book identity and exact request digest. Switching the paired destination cannot redirect an in-progress stage. Voice preparation and speech remain local, and remote errors never silently switch execution profiles.

Format Kotlin with `scripts/format-kotlin.sh`; add `--dry-run --set-exit-if-changed` to check it without edits. The formatter download is versioned and SHA-256 pinned.
