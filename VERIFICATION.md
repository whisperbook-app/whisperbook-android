# Verification — 2026-11-14

## 1.0.1 chapter-priority fix — focused checks

Version **1.0.1 / versionCode 7** fixes an older Voice/Cast worker snapshot overwriting a listener's newer **Start here** request. Book metadata writes now merge forward-only chapter results and artifact grants under the library lock, retain frozen inputs, derive pending chapters from committed plans, and rebase worker snapshots. Listener requests have unique tokens. Their exact complete Conductor command envelope, including expected revision, is saved before dispatch and replayed unchanged after a crash; a durable revision-conflict receipt is required before issuing a replacement command ID. Token consumption shares the library lock. New explicit seeks invalidate older requests, while asynchronous app queue clearing does not cancel a newer Start here request. Media commands use the actual media item's book identity. A stale worker cannot consume a renewed request or reintroduce a consumed one.

Twenty-nine JVM tests pass, including eleven metadata regressions for stale writes, envelope replay, cancellation, token renewal/consumption, appended plans/grants, frozen assignments and library recency, plus three playback-intent tests. Main and instrumentation Kotlin compilation, Android Lint, pinned formatting and the whitespace check pass. The final focused command completed in 16 seconds; its raw console log is retained locally at `build/verification/1.0.1-focused-checks.log`, with JUnit XML under `app/build/test-results/testDebugUnitTest/`. The additional `PlaybackAcceptanceTest` and `ProgressiveAcceptanceTest` fixtures compile but have not been executed.

The actual `chapterPrioritySurvivesAnOlderWorkerMetadataWrite` instrumentation regression failed on the archived 1.0.0 APK in 3.465 seconds before this fix. Its fixed app rerun is **deferred by the latest user instruction**. No 1.0.1 APK was assembled, installed or run for these focused checks. Unit/static success does not establish app acceptance; full progressive, UI and the new playback edge-case fixtures remain deferred.

## Later bounded acceptance of archived 1.0.0

Before the latest deferral, the exact archived 1.0.0 debug APK `c7ea69a7cf8f6550fa524f59e4701a58994bb263de6c521d6e2a1bd2f18f37e8` passed emulator-only pack activation (9.966 s), real English/French TTS plus Media3 exact-take heard checkpoints (118.775 s), and a full English/French Qwen Cast → Supertonic/Piper Voice → Media3 exact-take heard check (one test, 475.479 s). These are bounded functional checks, not general attribution accuracy, speech-quality or latency claims. The integration workspace retains the logs under `artifacts/acceptance-1.0.0/`.

Those results apply to 1.0.0, not the unrun 1.0.1 metadata fix. Full progressive/UI acceptance remains deferred. Root force-stopped the app, confirmed no app/import/preparation processes, and stopped the task emulator after the latest instruction. No phone was used.


## 1.0.0 implementation candidate

This subsection records the original creation-time checkpoint, before the later bounded emulator checks described above.

Version **1.0.0 / versionCode 6** composes Document `48467ee`, Cast `8a02990`, Voice `936928d` and Conductor `dae2502` from the independently verified ARM64 bundle. Its manifest SHA-256 is `47ddae376b9581d55cd4f90763016937562652736cc3dd188791f03dc02f64b8`. The final APK retains all four processor libraries and three runtime libraries byte-for-byte from that bundle; all nine packaged ELF libraries have 16 KiB LOAD alignment, and APK zip alignment passes.

The final debug APK SHA-256 is `c7ea69a7cf8f6550fa524f59e4701a58994bb263de6c521d6e2a1bd2f18f37e8` (43,506,087 bytes), application ID `com.whisperbook.modular.debug`. Fifteen JVM tests, seventeen installer tests, app/test APK builds and Android Lint pass. Processor symbols are retained to preserve released binary identity. Model weights remain separate verified downloads/imports.

The owner deferred app end-to-end and UI acceptance before this candidate was built. It was **not installed or run** on an emulator or phone. The task emulator is stopped; no phone was used in this release work. The earlier complete neural replay failure below has source fixes and focused tests, but its actual app replay remains pending, as do progressive handoffs and Android French Piper loading/synthesis/playback. This is a locally built implementation candidate, not an end-to-end accepted release; nothing was pushed or published.

## French routing 0.4 candidate

Version 0.4.0 / versionCode 5 adds language-specific new-book defaults: English Supertonic and French Piper Siwis/Tom, explicit Voice 1.1 reading normalization, independent pinned runtime configuration and a visible warning for older French Supertonic books. It preserves existing profiles and does not silently migrate their audio. French archives may be imported individually or together; their exact ordered refs/settings were checked against the Voice module's pinned descriptor.

Fifteen JVM tests pass, including default language routing, immutable profile resolution, legacy warning scope, explicit unsupported-profile errors and independent Voice 1.1 versus Cast/Document 1.0 versions. Debug app and instrumentation APK assembly, Android Lint, Kotlin formatting and the whitespace check pass. Seventeen installer tests pass, including tamper/missing dependency rejection before mutation. The three runtime libraries embedded in the APK match their exact pinned SHA-256 digests, including the separately packaged Piper C API. The 0.4 static debug APK SHA-256 is `2dd4e7bfa4b0d89abd2dd97c2c184015a2f22cc42d950ad60bee90a07b203dcc` (41,821,253 bytes); final native replacement/repackaging requires a new artifact hash.

The user deferred app end-to-end and UI testing. French archive import/download, Android dual-runtime loading, Piper synthesis/playback, progressive worker handoffs and updated checkpoint behavior have **not** been accepted through the app. Future instrumentation expectations now use Piper for fresh French books and Supertonic for fresh English books; those acceptance fixtures were compiled, not run. Host/native component evidence and tests do not establish app speech quality. This remains an implementation candidate.

## Progressive 0.3 candidate

Version 0.3.0 / versionCode 4 introduces first-chapter neural preparation, explicit pending chapter state, serial Cast/Voice handoffs and requested-chapter priority while retaining full readable text and pinned assignments. It also distinguishes Media3 explicit seeks from internal clock rebases, carries the requested queue start into checkpoint initialization, records automatic transition prefixes, and rejects paused completion credit.

Nine plain JVM tests pass: explicit seek gaps, delayed automatic transition callback ordering, cold-resume prefix exclusion, paused seek-to-end, unseeked resume advancement, requested chapter priority, empty/excluded chapter scope and out-of-order chapter gaps. `testDebugUnitTest`, debug app and instrumentation APK assembly, Android Lint, pinned Kotlin formatting and the whitespace check pass. These tests do not execute Android audio output, model inference, foreground-service handoffs or the Compose flow.

The full 0.2 neural playback repeat subsequently reached Media3 `ENDED` but failed its exact-take `heard_complete` assertions because its checkpoint ranges had small gaps. The 0.3 checkpoint changes address that code path with focused tests; an actual app replay has not verified the fix. The user explicitly deferred further app end-to-end and UI testing. Progressive playback, worker handoffs, updated queue behavior and French speech intelligibility remain unverified in the app. This is an implementation candidate, not a fully verified release.

Statically built 0.3.0 debug APK SHA-256: `20fd4c85eaf5b0ac5887c5d414021cc6334a907f992739bfef640a0dd1f43e07`. It was built without a new app/device run. Subsequent native/runtime integration can change this artifact; the final candidate must record its own hash.

## Release candidate reader changes

Version **0.2.0 / versionCode 3** adds multi-book reopening and reversible archival, chapter selection, exact saved-frame restoration, contiguous accepted-audio queues, book-bound playback checkpoints, pinned per-book narration, preserved voice suggestions, source-mapped passage corrections with Undo, spoiler-limited character controls, explicit acceptance of unconfirmed source-name proposals, conservative audio retry and a free-space reserve. Interrupted imports now retain durable attempt fences; a late worker cannot activate a terminated request, and ready receipts identify the exact imported book. Production Kotlin formatting, compilation, app/test assembly and the root integration checks pass.

The root-owned ARM64 emulator run verified EN/FR EPUB and PDF imports with actual furniture read-back, text corrections, Undo, chapter selection, background preparation and library/archive restoration (128.798 s); explicit Unknown→Alice acceptance with a distinct frozen voice (24.850 s); cold reader Play at the saved sample position (17.530 s); process-kill recovery with immediate retry preserving the previous book and takes (18.812 s); and injected PCM silence/clipping/duration screening (0.126 s). The legacy 0.1 profile/take upgrade check passed in 14.748 s, and abbreviation/decimal preservation through adopted speech passed in 38.235 s. An explicit online HTTPS page capture followed by offline local HTML/Cast/Supertonic preparation passed in 15.310 s. These elapsed times describe functional test runs, not stable latency benchmarks.

Reader and Contents screenshots were visually inspected on the emulator; the layout remained usable without clipping. All current changes were tested on the emulator only. No new physical-device evidence or general speaker/voice-quality claim is made. Progressive first-chapter analysis is a subsequent feature and is not covered by this candidate's evidence. Historical evidence below remains tied to its stated versions and artifacts.

Tested 0.2.0 candidate APK: SHA-256 `75685a58d980a4db5501e47adb7e6b7c6c6e76e847ae77594139ffe839eb1ae4`, 43,005,569 bytes. The full EN/FR neural/playback repeat was still running when this candidate checkpoint was committed; its result belongs to the subsequent release evidence.

The functional evidence below was captured at version 0.1.0 / versionCode 1, before the initial repository commits. The feature commit bumps the app to 0.1.1 / versionCode 2; its version-only build and lint checks are retained in `build/commit-0.1.1-build.txt`. The physical phone retains the previously validated 0.1.0 APK; this commit does not redeploy it.

## Build and interface checks

- Debug APK, instrumentation APK and Android Lint pass with JDK 17 / Gradle 8.13 / SDK 36 / NDK 27.1.12297006.
- All Kotlin sources pass pinned ktfmt 0.54. Every processor ELF LOAD segment uses 16 KB alignment; APK `zipalign -c -P 16` passes.
- Native libraries are independent ARM64 release candidates consumed only through C ABI. Development source crossbuilds use `--locked`; the manifest installer verifies pinned release artifacts without sibling source dependencies.
- Public source path/credential-pattern scan passed. Toolchains, native binaries, generated artifacts, caches and captures remain ignored outputs.

## Physical device evidence

- Installed only `com.whisperbook.modular.debug`; the existing Whisperbook app and data were not modified.
- Five final nonforeground device checks passed: French/emoji JNI fidelity, explicit transitive grant rejection, pause/seek checkpoint behavior, real installed offline English speech WAV production and public observation export.
- A controlled two-chapter end-to-end test passed in 12.28 seconds: Document/Cast → Conductor → Voice preparation → isolated Android speech worker → four actual WAV takes with timing → adopted playlist → Media3 playback → four exact-take `heard_complete` checkpoints. An earlier run was interrupted before completion; the controlled rerun passed.
- Contract validation subsequently found the Android manual audio producer used the wrong raw audio schema ID. The producer now writes `whisperbook.audio_bytes`. A fresh background-only conformance test passed in 2.798 seconds and generated four real adopted WAV takes across two chapters. This fresh fixture was deliberately not played, preserving the phone's current foreground activity.
- That earlier export contained 36 verified referenced artifacts. The final French export under `build/verification/` contains six takes and 46 referenced artifacts, as recorded below.
- Companion client owner verified four device tests against a real synthetic pinned HTTPS server: exact profile enforcement, encrypted credential reload, wrong-pin rejection, capture/extract/prepare/cast execution and capture resume. Per-import routing additionally binds the expected destination against the same immutable connection used for network operations.

## UI and limits

Root inspected the final reader, active sentence highlighting, voice selector and per-import companion controls on a read-only Android emulator. The final screenshots are retained in the integration workspace's `artifacts/android-ui/`. Changing the narrator to the French (France) voice regenerated all six takes and returned all six passages to ready. Physical-phone screenshots were not accepted because the phone's existing foreground activity repeatedly resumed; no other app was stopped to obtain a capture. Reader, voices, URL import and per-import companion configuration are real Compose controls. Missing offline voices and unsupported input remain explicit errors.

Actual device speech evidence uses an installed Android system voice. No ONNX/model-pack execution or human speech-quality verdict is claimed. Timing is coarse utterance-boundary timing with no forced alignment. Device pipeline fixtures use authored plaintext; binary extraction is covered by the independent Document implementation's tests. SAF binary chooser and public-page URL import were not exercised end to end on the physical device.

The last device preparation worker finished and was not left synthesizing. Agent-owned companion test servers were stopped. The root-owned UI emulator was stopped without saving a snapshot. The final APK was installed without opening the activity, and the installed APK hash was independently matched to the release record.

## Final sample-rate and scheduling regressions

- The emulator's actual French reader exposed a global profile-rate mutation that invalidated earlier takes when later system WAVs used another rate. The adapter now pins its output rate once, normalizes complete PCM with the versioned `pcm16-sinc-hann64-v1` adapter, and never changes the profile in response to one take. No audio is published before transformation completes.
- The pre-fix French regression failed on multiple profile updates. After the fix and Cast's quote-closer correction, the exact authored French sample has six meaningful passages: all six remain adopted and ready, with one profile event. A final rerun passed in 1.788 seconds.
- Signal tests verify 22.05→24 kHz duration/energy preservation, 48→24 kHz suppression of an 18 kHz above-Nyquist test tone, and unchanged samples when rates match. These are DSP checks, not speech-quality claims.
- A dedicated worker regression confirms deferred current audio stays `preparing` rather than reporting whole-book readiness, then refreshes desired work and adopts its replacement after a listening boundary change. It passed in 1.496 seconds.
- Normalized actual Media3 playback of four takes across two chapters passed with all exact-take heard checkpoints in 9.428 seconds on the emulator.
- Final French conformance export contains the public observation, an artifact manifest and exactly 46 referenced objects. Root independently validated all applicable schemas, canonical JSON bytes, hashes and lengths; all six takes use the pinned 24 kHz profile and remain contiguously ready. This conformance fixture was deliberately unplayed; playback is covered by the separate checks above.


## Neural integration — 2026-11-14

The pinned Supertonic 3 int8 pack and Qwen3 4B Instruct 2507 Q4_K_M pack are real local inference inputs, installed through the same exact-byte verification used by the Models import screen. Source assets include manifests only. The official sherpa-onnx 2.0.1 Android C API and ONNX Runtime dependency bytes retain their pinned SHA-256 inside the APK; all six packaged native libraries have 16 KB ELF LOAD alignment. Native processors remain independent C ABI releases; the Android bridge retains library handles for each worker's lifetime.

An ARM64 Android API 37 emulator reports a 16,384-byte page size. With both Wi-Fi and mobile data disabled and `ConnectivityManager.activeNetwork == null`, `NeuralIntegrationTest#offlineNeuralCastAndVoiceEnglishAndFrench` passed in 56.227 seconds: local Cast prepared EN/FR dialogue, local Supertonic produced actual WAVs, Conductor adopted every take, and each output was 44,100 Hz. `neuralVoiceEnglishAndFrenchProducesAdoptedWav` independently passed in 9.949 seconds. These are functional runs, not stable latency benchmarks or voice-quality judgments. The Cast assertions establish executed inference and DTO/adoption compatibility; they do not establish general speaker-attribution accuracy.

A physical Nothing Phone (3) silent probe passed the EN/FR Cast+Voice chain in 100.301 seconds instrumentation time (103.092 seconds including sampled host orchestration). No Activity was launched and no audio was played. The phone had no resumed Activity before and after this probe. One-second sampled peak PSS was 2,908,461 KiB for `:import`, 369,848 KiB for `:preparation`, and 176,982 KiB for the reader process; sampling may miss shorter peaks. Existing current-book, playlist and preparation files were restored byte-for-byte afterward. Model packs remain installed; temporary staging was removed. This initial physical run predates the final Cast candidate-classification refinement.

The visible Models download control also resumed a deliberately partial `tts.json` at byte 4096: the pinned HTTPS source returned HTTP 206 and the completed exact SHA-256 passed before the pack became ready. The imported pack path and this download path do not set readiness without verification. The setup UI uses worker liveness during hashing/import, displays missing packs explicitly, and labels character understanding Experimental with editable speaker proposals.

Local import and speech have separate `:import` and `:preparation` processes, independent watchdogs (660/120 seconds), interruption errors, and model release on service stop. Accepted playback remains independent. Cast's own cooperative bounds are 600 seconds per invocation and 120 seconds per utterance. A process death during import is detected after a five-second startup grace. These are bounded stages, not a streaming or interruptible-native-graph claim.

Artifacts and logs are kept locally under the dated Codex `whisperbook-neural-android` evidence folder and ignored build outputs. The APK remains version 0.1.0 (1); the repository is on initial `main` with no commits or pushes. Source attribution quality review is separate from device execution and is still required before claiming broad accuracy.


### Final v2 package and focused checks

The v2 candidate-classification profile passed the offline EN/FR emulator chain plus actual Cast-local/Document-companion routing check in 73.196 seconds (two tests). The silent physical v2 EN/FR chain passed in 154.000 seconds instrumentation time (156.493 seconds sampled orchestration); sampled peak PSS was 2,914,050 KiB for import, 407,635 KiB for speech preparation, and 182,334 KiB for the reader. Original reader files were again restored exactly and staging removed. The exact v2 probe APK SHA-256 is `2a3ce376d4ef5ce9f775c4956bf40342f91d5e0d44c338b35c7e698c5d83f317`.

The final APK includes the final Cast typed-error/citation-abstention robustness changes and the explicit experimental opt-in policy. After rebuilding it, focused emulator checks passed three tests in 5.635 seconds: a missing selected model returns a normative typed unavailable error without a completed rule fallback; installing Cast does not enable it, while an explicit selection survives verification; selected neural Cast remains local despite an unpaired companion target. The original eight document/grant/checkpoint/PCM/conductor/companion-boundary regression checks also passed. Kotlin formatting, app/test builds and lint passed (existing warnings remain), the native installer rejects tampered dependencies before any mutation, and all six final native libraries retain 16 KB alignment.

Neural Voice defaults on. Experimental neural Cast defaults off when no selection exists; its model download/import does not enable it. A paired import sends Document work to the companion and keeps an explicitly selected neural Cast on-device. A structural Cast profile may be sent to the companion only when that baseline was explicitly selected. CompanionClient remains unchanged. The worker return path waits for the import process to exit before Voice starts.

The existing Reading voices control was exercised with Narrator → Supertonic F2; all four previously default-assigned passages were regenerated and their actual render requests use preset `1`. This fixture had no frozen per-character voice override, so all four default assignments changed together. Voice quality was not scored.

Final APK SHA-256: `2e1c672495035d49435771d1ad525eca2c8417fc75d53e83dd67f53b76c7df06` (40,316,069 bytes), verified equal to the silently installed phone package. The full physical matrix above uses the separate probe APK; it was not repeated for the final wire-error/citation policy and default-selection changes. Both verified packs remain installed, reader/playback state is restored, no inference worker remains running on the phone, and no Activity or playback was started by physical probes. Only generated engine staging symlinks were removed after workers stopped; weight objects remain intact. Branch is initial main, with no commit or push.
