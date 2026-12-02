# Verification — 2026-11-29

## 1.8.22 / code 136 — R8 and native symbol tables for Play's crash reports, 2026-12-02

The release build is shrunk and obfuscated by R8 (`proguard-rules.pro` keeps `NativeBridge`'s native methods and the `NativeDocumentObserver` methods `bridge.cpp` calls by name). Gradle now strips the four processors and the bridge with the NDK's `llvm-strip --strip-unneeded`. Only the pinned sherpa-onnx, onnxruntime and QAIRT libraries are still kept byte for byte, and the app checks them against their pins. The release bundle carries the R8 mapping and the symbol tables of the stripped libraries (`ndk.debugSymbolLevel = "SYMBOL_TABLE"`). `build-native.sh` links the processors with a GNU build ID and keeps their symbol tables, as rune-whisperbook's `build_apk.py` does.

**Why:** Play Console warned, on the 1.8.21 bundle, that it had no deobfuscation file and no native debug symbols. Gradle extracts no symbols from a library it keeps unstripped, so the processors had to be stripped for their symbol tables to reach the bundle.

**Checked here** (scratch worktrees, `build_apk.py --release` signed with a throwaway key, the pinned sherpa-onnx runtime, no QAIRT; 1.8.21 built the same way from `main` for comparison):
- The bundle (35,212,122 bytes, against 36,450,821 for 1.8.21 built the same way) holds `proguard.map` and five `.sym` files under `BUNDLE-METADATA/com.android.tools.build.debugsymbols/arm64-v8a/` (the processors and the bridge). The dex went from 52.8 MB in four files to 4.3 MB in one. The processors shrank from 25.4 MB to 18.6 MB. The bundle's `base/` module comes to 22.1 MB compressed, against 36.4 MB.
- Each shipped processor and its symbol table match `llvm-strip` and `llvm-objcopy --strip-debug` of the verified native bundle, byte for byte. Each has the same build ID as its symbol table.
- `NativeBridge`'s four native methods and the observer's `onEvent` and `isCancelled` keep their names in the dex.
- On a throwaway emulator (API 37, arm64, 16 KB pages, no model packs, deleted afterwards), the minified release (a universal APK from the bundle, signed with a throwaway key) launches. It imports `authored-en.epub` through the document processor and its progress callbacks, and shows its two chapters. Preparing stops at "needs Neural voices", as expected without the pack. The library, settings, offline models and benchmark screens open, and the quick estimate measures the system voice. Logcat for the app's three processes has no `ClassNotFoundException`, `NoSuchMethodError`, `UnsatisfiedLinkError`, JNI error or fatal exception.
- The debug APK (stripped processors with the same bytes) passes `NativeIntegrationTest` (11 tests) on the same emulator. `testDebugUnitTest`: 489 JVM tests, 0 failures.
- `build-native.sh` (QAIRT 2.52 headers) builds the four processors with a build ID, a symbol table and 16 KB segments, and Cast keeps its NPU and GPU paths.

**Not checked:** the quick estimate's probes, which are not in this build; playback and neural voices; a bundle with the QAIRT libraries; an upload to Play Console.

## 1.8.19 / code 133 — the player plays the pause each line's Script plans, 2026-12-01

After each line's take the player now plays the silence the line's accepted Script plans (`pause_after_ms`: the Conductor gives 250 ms at the end of every passage, 0 between the language parts of one sentence). The pause is read from the Script the Conductor names for the line: a window row's `script`, or `script_refs` for the chapter of a whole book. A line whose Script cannot be read, or does not list it, plays with no pause as before; a pause above 5 s plays as 5 s. The take and its pause are one media item, so the line's id, saved place and heard ranges stay the take's own. The silence is a PCM WAV with the take's sample rate and channels (`cache/passage-pauses/`), so the audio output is not reconfigured between them.

**Why:** the Conductor has always planned this pause, but its book state keeps no `pause_after_ms` and the player played takes back to back. With Voice 1.4.0 (1.8.18) a sentence that ends a take gets 400 ms after its speech; measured on the owner's phone, the 15 takes recorded on 1.8.18 all end a sentence and all have 40 ms before and 400 ms after. With this change a passage end (a paragraph's end, or a change of speaker) gets about 690 ms, while a sentence inside a passage keeps Supertonic's own pause (about 290 ms between two short sentences). The phone's Scripts give every line 250 ms (five Scripts read: 149 lines).

**Native libraries (untracked):** unchanged from 1.8.18 (all 13 match its APK; the bridge Gradle builds differs).

**Checked here:** `testDebugUnitTest`: **489 JVM tests, 0 failures**. The 8 new ones (`PassagePauseTest`) cover reading a line's pause from its Script, no Script or an unknown line, one read per Script, the 5 s bound, the silence WAV and its file, and both queues naming each line's Script and channels; the two queue tests failed first. `assembleDebug`, `assembleDebugAndroidTest`. On a throwaway emulator (API 37, arm64, no voice pack, deleted afterwards): the new `PassagePauseSourcesAcceptanceTest` failed with the pause switched off (a 300 ms line lasted 300 ms, not 550) and then passed 3 times out of 3: a 300 ms take with a 250 ms pause lasts 550 ms, keeps its own id, and plays for at least 520 ms before the next line. `WindowPlaybackAcceptanceTest` (4), `StoryRestartAcceptanceTest` (1) and `ListeningSessionAcceptanceTest` (2) pass, and the window playback tests played through the pause (`silence-24000-1-250.wav` was written). `PlaybackAcceptanceTest`'s 4 tests stop at their precondition, "Install the verified English neural pack before this acceptance gate", before any playback. **Not checked:** listening on the phone.

## 1.8.18 / code 132 — a sentence's pause between takes (Voice 1.4.0), 2026-11-30

New imports pin Voice 1.4.0. A Supertonic take whose text ends a sentence keeps 400 ms after its speech; other takes keep 40 ms. A book pinned 1.3.0 runs as 1.4.0, so its next takes get the pause too.

**Why:** after 1.8.17 the owner heard "no stop at dots". Voice 1.3.0 trims each take to 40 ms at both ends and this app plays takes back to back (the plan's `pause_after_ms` never reaches the player), so a sentence ending at a take boundary had about 80 ms of pause, like a comma. Inside a take Supertonic pauses 200 to 480 ms at a period (measured on seven of the owner's Amber takes and on 20 sentence pairs on the Mac).

| Library | Source | SHA-256 |
| --- | --- | --- |
| `libwhisperbook_voice.so` | Voice 1.4.0, `fix/sentence-end-pause` `cb0db64` (on `release/1.1` `8b5f6c0`) | `23c81087df8e4b27` |

**Checked here:** `testDebugUnitTest`: 481 JVM tests, 0 failures (`VoiceRoutingTest` failed first at 1.3.0); `assembleDebug`; the APK's libraries match 1.8.16's except Document, Voice and the bridge. Voice: 84 tests pass, 7 ignored; the ignored real Supertonic EN/FR test passes on sherpa-onnx 2.0.1 with 40 ms before and 400 ms after the speech. The app's neural screen (too long above chars / 7 + 1 s) leaves room for the 0.36 s added. **Not checked:** playback on a device.

## 1.8.17 / code 131 — PDF paragraphs follow the page layout (Document 1.6.0), 2026-11-30

New imports pin Document 1.6.0 (`VoiceRouting.defaultAdapterVersion("document")`). For a PDF, a printed line that starts at the left text margin under a line that reaches the right margin continues that paragraph, whatever that line ends with or this one starts with; extraction records each line against its page's margins (raw book `line_layout`) and the extracted text is unchanged. Books already imported keep their pinned 1.5.0 reading.

**Why:** on the owner's phone (1.8.16, the Amber omnibus PDF) the narration stopped at a period in the middle of a paragraph, and once mid-sentence ("Good enough to hold me up, though⏎I didn't know..."). Up to Document 1.5.0 a PDF line joined its paragraph only when the line above had no closing punctuation and this one began in lowercase, so each such printed line cut the paragraph into separate takes.

**Native libraries (untracked):** only Document changes. Cast and Conductor are the exact files of the 1.8.16 APK on the owner's phone (no build record for them was found; `ebab048411e42f7c`, `7a6f1f96e45eead9`); Voice is unchanged.

| Library | Source | SHA-256 |
| --- | --- | --- |
| `libwhisperbook_document.so` | Document 1.6.0, `fix/pdf-paragraph-geometry` `081e1cc` | `990c72bf598675a6` |

**Checked here:** `testDebugUnitTest`: **481 JVM tests, 0 failures** (`VoiceRoutingTest` failed first with the pin at 1.5.0); `assembleDebug`; the APK's libraries match 1.8.16's except Document and the bridge Gradle builds. Document: 91 tests pass; on the owner's Amber PDF, 1.5.0 pinned reproduces the 39,561 blocks the phone had prepared, and 1.6.0 rejoins 4,560 cuts (39,552 reading blocks become 34,992; 201 chapters). **Not checked:** an import on a device or emulator with this APK.

## 1.8.11 / code 125 — the native build keeps Cast's NPU and GPU paths, 2026-11-29

`scripts/build-native.sh` now builds Cast with `--features htp,gpu`, against the QNN headers of `WHISPERBOOK_QNN_SDK` (default `~/qairt/2.52.0.261104`). It stops before any build if those headers are missing, and it refuses to install a Cast library that carries Cast's own "has no NPU path" or "has no GPU path" text. A shell's `QNN_SDK_ROOT` is not used, because it may name another SDK.

**Why:** the first 1.8.10 install on the owner's phone stopped importing a book with "unsupported: en-speaker-ranker-v1-htp: this build of Cast has no NPU path". The Cast library had been built the way this script built it, without the features. The phone uses the NPU ranker, and no emulator test reaches that path. The Cast library rebuilt with both paths (`0b653b50fe3c0136`, from whisperbook-cast `097330f`) imported the book.

**Checked:** `python3 scripts/test-build-native.py` runs the script against a stand-in `cargo`: 4 tests, all failing before the change and passing after. Its cases are the features and headers Cast gets, missing headers, and a library without its NPU or without its GPU path. `scripts/test-install-native.py` still passes. The guard, run on the real libraries, refuses the plain Cast build (`5d0488d1`) and accepts `0b653b50`. The real script was not run here: its Cargo home is the main checkout's `.toolchain`. No app code changed.

## 1.8.10 / code 124 — a story restart checked over passages, 2026-11-29

`StoryRestartAcceptanceTest`'s book now has two sentences of one speaker in each paragraph. It asserts that each paragraph is one line (a passage), then that a restart keeps the listener's text correction, left-out line and listening position, and remakes the audio. It passed on a throwaway emulator (API 37, arm64, no voice pack, deleted afterwards), with 1.8.9's libraries; the app's code did not change. The final review found that the restart had only been checked on one sentence per paragraph.

## 1.8.9 / code 123 — passages, with the Voice line this app ships, 2026-11-29

Every book is planned in passages: one speaker's consecutive sentences in a paragraph, one take (owner's "3, merged", 2026-11-28; design `rune-whisperbook/docs/plan/2026-11-28-merged-passages-design.md`). 1.8.8 (`2a914f2`) asks for `conductor.passages.v1` on every planning request (`PlanSemantics`), registers windows under plan key semantics v2, and pins Voice 1.3.0 for new books. Its Voice library was built from the wrong line (`feature/passages`, on Voice `main`), which has no voices by gender: 6 device tests failed with "cast_candidates version 2 is not advertised". 1.8.9 bundles Voice rebuilt on 1.1.5, the line 1.8.7 shipped.

**Native libraries (untracked, built offline for arm64 with `scripts/build-native.sh`'s toolchain and NDK):**

| Library | Source | SHA-256 |
| --- | --- | --- |
| `libwhisperbook_cast.so` | Cast 1.8.0, `fix/speech-tags` `097330f` | `5d0488d167bcfe36` |
| `libwhisperbook_conductor.so` | Conductor 1.5.0, `feature/passages` `a348908` | `896504e18a48a606` |
| `libwhisperbook_voice.so` | Voice 1.3.0, `feature/passages-1.1.5` `8b5f6c0` (on 1.1.5 `4660917`) | `f6e31d04812da52b` |

**Checked here:** `testDebugUnitTest assembleDebug compileDebugAndroidTestKotlin` on 1.8.8: **457 JVM tests, 0 failures**. On a throwaway emulator (API 37, arm64, no voice pack, deleted afterwards), with 1.8.9:

- Device tests: `WindowInputRegistrationAcceptanceTest`, `ScriptWindowAcceptanceTest`, `PassageWorkAcceptanceTest`, `WindowPlaybackAcceptanceTest` and `StoryRestartAcceptanceTest` pass (19 tests). `LazyPlanningAcceptanceTest`'s baseline test needs the English neural pack and was not run. `ScriptWindowAcceptanceTest` and `WindowPlaybackAcceptanceTest` now put each generated sentence in its own paragraph, so each stays one utterance as their window ordinals need.
- A text book imported with the system voice (`selection.json` voice off): "He waited by the door. It rained all night. The lamp above the harbour went out at two." is one line, and so are "“Now. Please. Before the tide turns.”" and the last paragraph: 6 lines where one per sentence gives 11. Narration and quotes stay apart. It prepared, played to "The end of the story", and a speaker correction on the merged quote ("The storyteller") changed the whole passage (bytes 20–61) and nothing else.

**Not checked:** the neural voice on a device (Supertonic trimming and passage timing were checked on the Mac: Amber chapters 2–7, 2,631 passages, no duration flag), and the owner's phone.

## 1.8.7 / code 121 — merge: the GPU pack downloads from Hugging Face, 2026-11-28

Brings `feature/gpu-pack-download` (one commit, built there as 1.7.9 / 113, entry below) into `main` at the owner's "merge everything to main". The GPU pack's `encoder.dlc` now has its Hugging Face URL in `assets/models/cast-ranker-gpu.json`, so the pack shows "Download" instead of "Import pack".

**Consequence:** the GPU catalog entry's digest changes again. A phone whose GPU pack was installed by 1.8.0–1.8.6 (the owner's A024 since today's calibration) sees it as not installed after this update; "Download" finds the stored files valid, fetches nothing, and marks it installed again. A phone last on the branch's 1.7.9 build keeps it installed.

**Checked here:** `scripts/build-android.sh testDebugUnitTest lintDebug assembleDebug --offline` on the merge: **455 JVM tests, 0 failures** (`CastRoutingTest.rankerDownloadsArePinnedToOneHuggingFaceCommit` as the branch changed it); lint **0 errors, 8 warnings**. Not run on a device: the change is one catalog URL and the branch's own phone check (below) covers the download.

## 1.8.6 / code 120 — the quick estimate calibrated on the A024, 2026-11-28

Task 8 of benchmark part 2 (rune `docs/plan/2026-11-27-quick-estimate-plan.md`). The owner chose **the A024 only** ("use only the a024"); the OnePlus 6T was not used.

**What changes:** `assets/benchmark/calibration.json` version 2, `calibrated: true`, with the A024's ratios (full benchmark figure ÷ probe median ms, median of three rounds):

| Path | Ratio (SM8735) |
| --- | --- |
| `cast-ranker` (CPU) | 0.072095 |
| `cast-ranker-gpu` | 0.55681 |
| `voice` (Supertonic 3, from the CPU probe) | 0.002472 |
| `npu_measured` | 4.3 s (median of 5.6, 4.3, 4.3) |

No ratio for `voice-fr`: the French pack is not on the phone, so that row still reads "Not calibrated yet". The version moves to 2 so an estimate saved with the placeholder reads as stale. `EstimateJsonTest.the_bundled_calibration_is_a_placeholder` becomes `the_bundled_calibration_is_the_a024s`.

**Setup:** the owner's A024 (SM8735, QTI, Android 17), 1.8.5 (`.targets/app-1.8.5-apk/app-debug.apk` `85a8a799…`, signed `d296b24a`) installed with `adb install -r` over 1.7.9: data, open story and pack selection kept. On the phone already: the CPU, NPU and GPU ranker packs and the English voice. The 1.7.9 on the phone had been built from the unmerged `feature/gpu-pack-download` (its GPU catalog entry carries a download URL), so 1.8.5 read the GPU pack's marker as stale and showed it "Not installed"; the same `cast-ranker-gpu.zip` went in again through `ModelPacks.import` (`RankerAcceptanceTest#provisionRankerPacks`, 1.9 s, the objects already in the store), the test APK uninstalled afterwards, the selection unchanged. A `gpu-pack-download` build would now read the GPU pack as not installed until imported again. On battery throughout (57 % to 53 %), 23–26 °C.

**Rounds:** three, 17:01–17:37. Each: app force-stopped, phone left idle 10 minutes (not rebooted: a reboot turns wireless debugging off), then on the screen Settings → Benchmark → Quick estimate (about 10 s), then Full benchmark (about 75 s), both result files pulled. The taps came from a script that taps only while the app is in front (a first attempt found another app in front and stopped without tapping).

| Round | CPU probe | GPU probe | CPU full | GPU full | NPU full | Supertonic 3 | Phone's voice |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 1 | 124.1 ms | 16.1 ms | 8.84 s | 9.52 s | 5.58 s | 19.06 s for 62.9 s (0.303) | 0.040 |
| 2 | 122.8 ms | 17.6 ms | 8.85 s | 9.65 s | 4.31 s | 19.09 s for 62.9 s (0.303) | 0.039 |
| 3 | 122.3 ms | 16.4 ms | 8.85 s | 9.14 s | 4.31 s | 19.13 s for 62.9 s (0.304) | 0.038 |

The GPU agreed with the CPU on every line (100 %), the NPU on 99.3 %, in all three rounds.

**Acceptance (design: within ±30 %, same suggestions):**
- In-sample, each round with the three-round ratio: worst error 5.9 % (GPU, round 1); every measurement inside its range.
- Leave-one-out, each round with the other two rounds' ratio: worst error 6.7 % (GPU, round 1); every measurement inside its range.
- The NPU's figure against its own rounds: −23 % for round 1 (5.58 s), 0 % for the others.
- With 1.8.6 on the phone, one more quick estimate (not cold, a few minutes after round 3): CPU 9.34 s against 8.85 measured (+5.5 %), GPU 9.50 against 9.14 (+4.0 %), NPU 4.3 against 4.31, Supertonic 3 0.32 against 0.304 (+5.3 %). From the estimates alone the suggestion is the NPU pack (no other range overlaps it) and the neural English voice (≤ 0.5), the same as from the measurements. With everything installed and selected, the screen shows no Suggested block, as designed.
- The quick estimate's own system-voice figure, English and French sentences: 0.060 (round 1), 0.017, 0.014, 0.027 (1.8.6); the full benchmark's, English only: 0.038–0.040. Different texts, both far below 0.5: the same advice.

**What this does not show:** the ratios come from one phone and are checked on that phone, so the errors above are run-to-run variation, not how well the estimate carries to another phone. The GPU probe is 7.5 times faster than the CPU probe here while the full GPU run is slower than the CPU's, so the GPU estimate rests on its ratio alone. Not measured: the French voices, any second phone, a run while charging.

**Checked:** `scripts/build-android.sh testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest --offline`: **455 JVM tests, 0 failures**; lint **0 errors, 8 warnings**. On `emulator-5580`: `EstimateJsonTest` 3 of 3, `QuickEstimateAcceptanceTest` 7 of 7. On the A024: the Benchmark screen after round 3 and after the 1.8.6 estimate, looked at (measured rows, "Not calibrated yet" for French only). `app-debug.apk` `5b0ace4c…`, in `.targets/app-1.8.6-apk/`; it is the build on the A024 now.

## 1.8.5 / code 119 — documentation only: the English neural voice in the full benchmark, 2026-11-28

Same code as 1.8.4 / 118. The owner's "Yes, use them" for the English voice pack's files on this Mac.

**Setup:** the seven files of the English neural pack (Supertonic 3 int8) from the old whisper-book project (`app/src/main/assets/tts/sherpa-onnx-supertonic-3-tts-int8-2026-05-11/`, every SHA-256 matching `models/voice.json`). They were zipped, uncompressed, into this session's scratch folder; the old project was only read. The ZIP was put in the app's `files/model-provision/voice.zip` on `emulator-5580`, and `NeuralIntegrationTest#installPinnedPacks` imported it through `ModelPacks.import`, which checks each file against the catalog, then deleted it. That test then fails on its own last assertion, "Provide both exact French archives…": the French pack is not on this Mac and was not downloaded. The English pack stays installed on `emulator-5580` (`voice.installed`).

**Checked on the emulator:**
- `BenchmarkVoiceAcceptanceTest` **7 of 7**, with `neural_voices_are_timed_when_installed` now run, not skipped.
- `BenchmarkAcceptanceTest` **9 of 9** (120.7 s, each run now timing Supertonic 3 too).
- `QuickEstimateAcceptanceTest` 7 of 7.

**Measured on the emulator** (Apple M5 host, ten English sentences):

| Voice | Audio made | Synthesis time | Real-time factor |
| --- | --- | --- | --- |
| Supertonic 3 (neural) | 62.9 s | 8.04 s | 0.128 |
| Phone's own voice (Google offline) | 51.7 s | 0.72 s | 0.014 |

The voice bench measured Supertonic 3 at 0.10 on the Mac itself with two threads (`bench/voice-engines`), so the emulator figure is in line.

**Not checked:** the French voices (no pack; a 134 MB download not asked for yet), and a phone.

## 1.8.4 / code 118 — voice generation in the full benchmark, 2026-11-28

Task 7 of benchmark part 2 (rune `docs/plan/2026-11-27-quick-estimate-plan.md`).

**What it adds:** after the ranker packs, the full benchmark times each voice.
- **Which voices:** each installed voice pack (`voice`, `voice-fr`), then the phone's own voice, which every phone has.
- **How:** for each, a bundled sample (`assets/benchmark/voice-sample-en.txt` or `-fr.txt`, ten sentences from `bench/voice-engines/texts.json`) is imported as "Benchmark sample", with Cast's rules and only that voice selected. It is prepared to the end through `PreparationService`, as an import's narration is (`BenchmarkRunner.prepareOpenBook`, five minutes at most), then deleted.
- **What is timed:** `PreparationService` now adds up, per preparation, its synthesis time (neural `voice.synthesize`, or the phone's engine writing the WAV) and the audio it made, in both of its paths. It writes them into `preparation.json` as `synthesis_ms` and `audio_ms`: no text, no ids. The result keeps them per voice (`VoiceResult`, in `last.json`'s `voices`); a `last.json` from before reads with none.
- **The library:** the voice samples are listed in `running.json` like the ranker samples, so part 1's restore and recovery cover them. A voice the app died in is recorded "Stopped unexpectedly".
- **The screen** shows a measured voice in place of its estimate, and "Timing this phone’s own voice…" while it runs. The request email lists the measured voices.

**Changed from the plan:**
- The two new seams come before the ranker sample's seam, so the existing tests' trailing lambda stays the ranker import.
- The audio is counted in whole milliseconds (`audio_ms`).
- The phone's own voice runs once, in English.

**Checked here:**
- `scripts/build-android.sh testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest --offline`: **455 JVM tests, 0 failures**; lint **0 errors, 8 warnings**. `app-debug.apk` 67,840,534 bytes, SHA-256 `6dd6c119556ab5d3836b8163d7497a6988d6a42d66f8cd08101b4380d67fc661`.
- **Emulator** (`emulator-5580`, no voice pack installed): `BenchmarkVoiceAcceptanceTest` **7 of 7**, one skipped by its assumption (`neural_voices_are_timed_when_installed`, no voice pack). It covers:
  - the phone's voice measured;
  - the library, open book, `opened_at` and selection unchanged, with no sample import shown;
  - voices after the rankers;
  - recovery after a kill during the voice step;
  - an old `last.json` still parses;
  - a voice result round-trips.
- `BenchmarkAcceptanceTest` **9 of 9**, now with the voice step inside every run.
- **Measured on the emulator:** the phone's own voice (Google offline engine) made **51.7 s of audio in 0.72 s** of synthesis (real-time factor 0.014), and 0.77 s in a second run. The quick estimate had said 0.008 on six shorter sentences.
- **Seen on the screen:** a full benchmark from Settings: CPU 5.3 s measured, "Timing this phone’s own voice…" during the voice step, then "This phone’s own voice · 0.01× real time · Measured".

**Not checked:**
- **The neural voices:** no voice pack is on the emulator. The English pack's seven files are on this Mac (the old whisper-book project, hashes matching the catalog); the French archives are not.
- **A phone.**

## 1.8.3 / code 117 — the Benchmark screen's quick estimate, voices and suggestions, 2026-11-28

Task 6 of benchmark part 2 (rune `docs/plan/2026-11-27-quick-estimate-plan.md`). The listener now sees the quick estimate.

**What changes on Settings → Benchmark:**
- **Two buttons:** "Quick estimate" ("About 15 seconds. Nothing is downloaded, and nothing in your library changes.") and "Full benchmark" ("Times the models installed on this phone, a few minutes…"), which replaces part 1's "About a minute".
- **While an estimate runs,** the screen says what is being timed: the character model's sample, then this phone's own voice. The two runs never overlap (`EstimateSession` and `BenchmarkSession` refuse each other).
- **"Characters (English)":** each ranker row shows a measurement ("Measured", "Measured · Reference", "Measured · 99% same answers") or an estimate ("about 41 s", "Estimate, 33 to 52 s"). A pack that is not installed shows its estimate with "Not installed". Rows with no figure say "Not calibrated yet", "No model for this phone yet", "Not on this phone" or "Failed".
- **"Voice":** the English voice, the French voices and this phone's own voice, each with "about 0.4× real time" or a measured figure, and what it means for listening: keeps well ahead; keeps up, but a chapter may prepare first; slower than listening.
- **"Suggested":**
  - the fastest ranker pack when it is not installed, "Download the …: 325.3 MB." with "About as fast here as the …, and a smaller download." when two ranges overlap, and "Open Offline models" at that pack;
  - per neural voice: the phone's voice for new books when it would not keep up, switching it on when it keeps up but is off, or downloading it.
  - Nothing changes without the tap.
- **The request email** carries the estimate, each row marked "estimate" or "measured", and the probe milliseconds. A failed row says "failed" without its message, which can hold a path.

**Changed from the plan:** an NPU with no model for the SoC reads "No model for this phone yet" even when its pack is not installed, since installing would not help.

**Checked here:**
- `scripts/build-android.sh testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest --offline`: **455 JVM tests, 0 failures**; lint **0 errors, 8 warnings**. `app-debug.apk` 67,206,584 bytes, SHA-256 `352b7a5f6335f017a3c392127c62b55eac47092927eb8272528cb9e4f963c8bf`.
  - New: `BenchmarkEstimateRowsTest` 10 (estimate and measured labels, uncalibrated rows, "no model" and failed rows, voice rows and advice, download and voice suggestions, "about the same"), and `NpuRequestTest` 2 (the estimate in the body, no path; "No quick estimate yet.").
- **Emulator** (`emulator-5580`): `QuickEstimateAcceptanceTest` 7 of 7, `ProbeAcceptanceTest` 5 of 5, `EstimateJsonTest` 3 of 3, `BenchmarkAcceptanceTest` 9 of 9.
- **Seen on the emulator's screen** (1080 × 2400):
  - the debug previews `benchmark-estimate` (light; an SM8650 with the GPU fastest and not installed: "Download the English speaker ranker (GPU): 325.3 MB."), `benchmark-estimate-gpu-loses` (light; a 6T-shaped estimate: the CPU fastest and installed, so no download; the English voice at about 1.3× suggests this phone's voice), `benchmark-mixed` (night; the CPU measured 38.6 s beside the estimates) and `benchmark-estimating` (night; "Timing a small part of the character model…");
  - one real run from Settings → Benchmark → Quick estimate. The estimate was written at the tap (CPU probe 37.7 ms). The screen showed the CPU pack's earlier measurement (4.5 s, "Measured · Reference"), GPU and NPU "Not on this phone", both neural voices "Not calibrated yet", this phone's voice "0.01× real time, Measured", no suggestion, and the faster-model request.
  - Night mode was switched on for the previews and back off.
- Two copy fixes after looking: "Download the … (GPU) (325.3 MB)." became "…: 325.3 MB."; more space between suggestions.

**Not checked:** a phone; a mail app with the estimate in the draft; any real ratio (the table is still a placeholder, so on a real phone every probed row reads "Not calibrated yet" until Task 8).

## 1.8.2 / code 116 — the quick estimate's runner, 2026-11-28

Task 5 of benchmark part 2 (rune `docs/plan/2026-11-27-quick-estimate-plan.md`). The listener still sees nothing new: the screen is Task 6.

**What it adds:** `QuickEstimate.run`.
- It refuses during playback or a preparation, as the benchmark does.
- It runs the CPU probe and, where `CastRouting.gpuDevice` allows, the GPU probe, in one `probeOnWorker` call.
- It times the system voice on `assets/benchmark/voice-sentences.json`: three sentences per language from `bench/voice-engines/texts.json`, a first take per language not counted, the length read from each WAV by `Wav.seconds`.
- It turns the times into rows with `Estimates` and keeps them in `files/benchmark/estimate.json`. The result now holds each probe's median ms (`probe_ms`) even when the table has no ratio, since calibration and the request need them.
- A crash of the worker marks the probed rows failed ("Stopped unexpectedly") and keeps the system voice row.
- `QuickEstimate.recover` runs at launch beside the benchmark's recovery. It clears a marker and run folders left by a screen that died mid-run; there is nothing in the library to put back.

**Changed from the plan:**
- No speech seam: the device tests use the phone's own engine.
- The system voice is one row over the languages it speaks offline, with the seconds in its note.
- `EstimateResult` gains `probe_ms`.

**Checked here:**
- `scripts/build-android.sh testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest --offline`: **443 JVM tests, 0 failures** (new: `WavTest` 3); lint **0 errors, 8 warnings**. `app-debug.apk` 67,761,249 bytes, SHA-256 `fa204bebd6180a6419e7939a9ce655ec7556591c794b4f3d1f2ef13b0f631cf6`.
- **Emulator** (`emulator-5580`): `QuickEstimateAcceptanceTest` **7 of 7** (new):
  - every file under the library's home is unchanged in length and time, with the same open book and `opened_at`, and nothing sent;
  - one row per path, with the CPU probe's time kept;
  - the system voice measured;
  - saved and reloaded, not stale;
  - refused during a preparation, with nothing saved;
  - a worker crash recorded;
  - recovery clears a left run.
- `ProbeAcceptanceTest` 5 of 5, `EstimateJsonTest` 3 of 3 (now with `probe_ms`), `BenchmarkAcceptanceTest` 9 of 9.

**Measured on the emulator** (`ranchu`, not Qualcomm):

| Row | Result |
| --- | --- |
| CPU probe | 37.1 ms |
| CPU ranker, both neural voices | "not calibrated" (placeholder table) |
| GPU | "not on this phone" |
| NPU | "no model" |
| System voice (Google offline engine `20241125.02`), English and French | 0.30 s for 41.9 s of audio, a real-time factor of 0.008 |

The audio length matches six sentences of about seven seconds each; that engine is that fast on the Mac's emulator.

**Not checked:** a phone; any real ratio.

## 1.8.1 / code 115 — the quick estimate's rules and its placeholder calibration, 2026-11-28

Task 4 of benchmark part 2 (rune `docs/plan/2026-11-27-quick-estimate-plan.md`). Nothing the listener sees yet.

**What it adds:** `Estimate.kt`, pure rules from probe times to estimates.
- **A ranker pack's seconds** on the benchmark sample: probe ms × the mean of the reference phones' ratios, within probe ms × [0.85 × the lowest ratio, 1.15 × the highest].
- **The NPU** has no probe: on a SoC in `npu_measured` its figure is the one measured there (SM8735: 4.6 s, the 1.7.6 record); elsewhere "no model".
- **A voice's real-time factor:** the CPU probe, scaled the same way.
- **The system voice** is a measurement.
- **A row the full benchmark measured** replaces its estimate.
- **The suggested pack** is the fastest with a number; when another pack's range overlaps it, the smaller download of the two, "about the same".
- **Voice advice:** a real-time factor of at most 0.5 is the neural voice; at most 1.0, the neural voice with a chapter preparing ahead; above, the system voice.
- **An estimate is stale** when the calibration's or the probes' version changed.

`assets/benchmark/calibration.json` version 1 is a **placeholder** (`"calibrated": false`, no ratios), so every probed path gives "not calibrated" and no number until the owner's phones calibrate it (Task 8). Only the NPU's measured 4.6 s on SM8735 is in it.

**Changed from the plan:**
- `suggestRanker` takes the packs' download sizes, which the runner reads.
- `merge` takes measured voices as rows, since the voice result of the full benchmark does not exist yet (Task 7).
- `stale` takes the saved `EstimateResult`.
- A path this phone cannot run is a `NotOnThisPhone` row the runner makes.
- The JSON tests are device tests (`EstimateJsonTest`), since the JVM tests have no `org.json` and adding it would be a download.
- **The CPU probe runs at Cast's 4 threads for every path,** voices included. A voice engine's own thread count is not passed to the probe; the voice ratio carries the difference, as long as it is the same on every phone. Calibration will show whether it is.

**Checked here:** `scripts/build-android.sh testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest --offline`: **440 JVM tests, 0 failures** (new: `EstimateTest` 14); lint **0 errors, 8 warnings**. `app-debug.apk` 67,143,073 bytes, SHA-256 `3c4b12c79cf067fb6ca44cb283f3ba1cbee48eb2c2f9ac5fb8e68acbcf00189b`. Emulator (`emulator-5580`): `EstimateJsonTest` **3 of 3** (new; the calibration parses, an estimate round-trips, the bundled table is the placeholder), `ProbeAcceptanceTest` 5 of 5.

**Not checked:** any real ratio; there are none yet.

## 1.8.0 / code 114 — the quick estimate's probes run in the import worker, 2026-11-28

Task 3 of benchmark part 2 (rune `docs/plan/2026-11-27-quick-estimate-plan.md`; design approved by the owner on 2026-11-27). Branch `feature/quick-estimate` from `main` 1.7.9.

**What it adds:** nothing the listener sees yet. `NativeBridge.probe` (JNI, `bridge.cpp`) calls Cast's `wb_cast_probe`; a library without it answers `unsupported`. `probeOnWorker` (in `ImportService.kt`, under the same lock as `importOnWorker`) runs probe requests one after the other in the `:import` process through a new `ProbeService` (same process as `ImportService`), and answers `crashed` or `timeout` for any request the worker did not answer. While it runs, `files/benchmark/estimate-running.json` marks it, a file of its own so that part 1's `running.json` recovery never reads it. `ProbeFiles` copies the bundled probes into `files/benchmark/probe/` and checks them against `assets/benchmark/probe.json` (SHA-256 and length); Cast pins the same bytes.

**Changed from the plan:** a separate `ProbeService` in the `:import` process instead of a probe mode in `ImportService`, so the import's own code, records and notices are untouched. The probe files are not in git (the repository ignores `*.onnx` and native libraries); `scripts/install-probes.sh` copies them from whisperbook-speaker-model's work folder and checks them against the manifest.

**The Cast library (not in git) is 1.7.0,** `3f684d4` on whisperbook-cast `feature/probe` (pushed to its private remote): `develop` 1.6.0 plus `wb_cast_probe`. No Cast branch holds code that `develop` lacks, so it carries everything the 1.7.9 library (`e47aeb5abe4a3a92`) did. Built with `bench/cast/build_android.sh`'s settings, `gpu,htp`, against the QAIRT 2.52 headers: sha256 `546b95e528ad8c78…`; exports `wb_cast_call`, `wb_cast_free`, `wb_cast_probe`, `wb_cast_unload_model`, `wb_cast_warm`; NEEDED `libdl`, `libm`, `libc`.

**The probes (not in git):** `probe-cpu.onnx` (26,555 bytes, `8129ab08…`) and `probe_T1024.dlc` (10,725,768 bytes, `795de494…`), from whisperbook-speaker-model `feature/probe` `cd04e79`.

**Checked here:**
- `scripts/build-android.sh testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest --offline`: **426 JVM tests, 0 failures**; lint **0 errors, 8 warnings**. `app-debug.apk` 67,710,706 bytes, SHA-256 `8ce3dfcadfb28eab0ea4f9c3270836e85e6ade105d9310cc1e402cf2ee647eb8`.
- **Emulator** (`emulator-5580`, `adb install -r` + `am instrument`): `ProbeAcceptanceTest` **5 of 5** (new): the CPU probe answers in the `:import` process (another pid, process `com.whisperbook.modular.debug:import`); a refused request comes back as its `invalid_request`; a worker killed on purpose (`debug_abort`, debug builds only) gives `crashed` for its request and the one after, leaves no marker, run folder or process, and the next run works; the GPU probe on the emulator is refused by QNN ("GPU_ERROR_FAILED_CREATION … Invalid OpenCL driver path", `model_inference`) without a crash; a changed installed probe is copied again.
- **Measured on the emulator** (4 cores; median of 5 runs after 2 warm-ups): CPU probe **37.8 ms**, and 40.5 ms in the run right after the crash test.
- **With the new Cast library:** `BenchmarkAcceptanceTest` 9 of 9 (CPU pack installed), `CastWarmAcceptanceTest` 1 of 1. `ImportAcceptanceTest` 7 of 8: `syntheticLargePdfProgressCancelAndRetryPreserveSavedBook` stops at its precondition, "Prepare a saved acceptance book first" (no book open on the emulator); it fails before importing anything. Not re-run at 1.7.9.

**Not checked:** the GPU probe on an Adreno, and anything on a phone.

## Built as 1.7.9 / code 113 on `feature/gpu-pack-download`, merged as 1.8.7 — the GPU pack downloads from Hugging Face, 2026-11-27

The branch's own number, not `main`'s 1.7.9 (pause and resume a story's preparation).

**Change:** the owner decided (2026-11-27) to publish the GPU pack's `encoder.dlc` (converted with QAIRT 2.52) on Hugging Face under the model's MIT licence. It is `gpu-adreno-fp16/encoder.dlc` in `chakibmed/literary-speaker-attribution-ettin-150m`, commit `141a33e3241bf2a721f2e0b022ca30586c362b60`; checked over HTTPS: `X-Linked-Size` 316,589,248 and `X-Linked-ETag` `831cfb87821c831357028453aa6cfc8930a03a951f1c8e507252fab34500879c`, the catalog's pin. `assets/models/cast-ranker-gpu.json` now names that URL, so every file of the GPU pack has a source and the pack shows "Download" instead of "Import pack". Its heads and tokenizer stay at the NPU pack's URLs (commit `12b88f9`).

**Consequence:** the catalog's digest changes, so a phone that already holds the GPU pack (the OnePlus 6T) sees it as not installed after this update; "Download" then finds the stored files valid, fetches nothing, and marks it installed again.

**Checked here, on 1.7.9:** **418 JVM tests, 0 failures** (`CastRoutingTest.rankerDownloadsArePinnedToOneHuggingFaceCommit` now expects the DLC's URL; it failed first); lint **0 errors**; `app-debug.apk` SHA-256 `fddf57d8557fd037d1e88e4641abd065ac7c04897f752a41a45b2aeb91558d92`, signed `d296b24a`.
**On the owner's A024** (no worker running: Amber's preparation paused; 1.7.9 installed over 1.7.8 with `adb install -r`): Offline models showed the GPU pack with "Download"; tapped, it downloaded 325.3 MB in 161 s and ended "Installed and verified · ready offline". All three ranker packs are on; new English books still use the NPU first.

## 1.7.8 / code 112 — documentation only: the benchmark on the OnePlus 6T, 2026-11-25

Same code as 1.7.7 / 111. The owner's "bake the benchmark and tell me what the one plus 6t did".

**Setup:** OnePlus 6T (SDM845, Adreno 630, Android 11), 1.7.7, no story open, charging, 20–24 °C. The CPU pack was downloaded inside the app (Offline models → Download, 605 MB from Hugging Face). The GPU pack has no download link: its ZIP (`whisperbook-speaker-model/work/phase3/app/cast-ranker-gpu.zip`, the three files' SHA-256 matching the catalog) went in through `ModelPacks.import` via `RankerAcceptanceTest#provisionRankerPacks` (the system picker on this phone would not open folders); the test APK was uninstalled afterwards. Both runs started from Settings → Benchmark on the screen.

**Measured:**
| Run | CPU | GPU | GPU same answers | whole run |
|---|---|---|---|---|
| 1 (GPU kernels built on first load) | 24.8 s | 157.7 s | 100 % | 191 s |
| 2 (kernels kept, 236 KB cache) | 25.0 s | 143.9 s | 100 % | 176 s |

On the Adreno 630 the GPU pack is about **5.8 times slower** than the CPU, warm; the benchmark recommends the CPU ("Use the CPU for new books"). NPU: "Not on this phone"; the request section offers "Request an NPU model" (not tapped). Afterwards: no book in the library, no story open, no `selection.json` (no pack on).

**What it means:** the GPU pack is not worth it on this generation of Adreno; on Android 9–11 Qualcomm phones 1.7.7 lets it be chosen, so the benchmark is what tells such a phone to keep the CPU. The run note "About a minute" understates this phone (about three minutes).

## 1.7.7 / code 111 — the SoC on Android 9–11 phones, 2026-11-25

**Change:** `Build.SOC_MODEL` and `Build.SOC_MANUFACTURER` exist from Android 12 only, so on an Android 11 Snapdragon phone the app knew no SoC: no GPU pack, and the request read "faster model … unknown (unknown)". `CastRouting.socModel` / `socMaker` now fall back to the board name upper-cased (`Build.BOARD`, "SDM845") and to "QTI" when `Build.HARDWARE` is "qcom". Android 12+ phones are unchanged unless they report a blank SoC. **Consequence:** on Android 9–11 Qualcomm phones the GPU ranker pack is now offered and, when installed and on, used for new English books (as on Android 12+ Qualcomm phones; measured on SM8735 only).

**Checked here, on 1.7.7:** **418 JVM tests, 0 failures** (new: `CastRoutingTest.soc_facts_fall_back_before_android_12`, failed first); lint **0 errors, 8 warnings**; `app-debug.apk` SHA-256 `a4ee5726b9594a6076d21042db3b2cb846d27029ad4638797758825ea5b56b2d`. Emulator `BenchmarkAcceptanceTest` **9 of 9**.
**Seen on the owner's old OnePlus 6T** (ONEPLUS A6010, SDM845, Android 11, `ro.hardware=qcom`, `ro.product.board=sdm845`; 1.7.7 installed fresh, beside an older `com.whisperbook.app.debug` left untouched): Settings → Benchmark shows "This phone: SDM845 (QTI) · Android 11"; CPU and GPU "Not installed. Install it from Offline models to include it."; NPU "Not on this phone"; "NPU model for this phone" with "Request an NPU model". During the first try the X app and a Google Play update prompt came to the front; neither was touched.

**Not run on the 6T:** a timed run (no ranker pack installed there); the request button (not tapped, to leave no draft in the owner's mail).

## 1.7.6 / code 110 — documentation only: the benchmark on the owner's phone, 2026-11-25

Same code as 1.7.5 / 109. It records the first run on a phone (the owner's "Yes, on my phone").

**Setup:** the owner's A024 (SM8735, QTI, Android 17), 1.7.5 (`app-debug.apk` `36f16370…`, signed with the queue key `d296b24a`, as the 1.6.27 it replaced) installed with `adb install -r`: data and pairing kept. Packs on the phone: CPU and NPU rankers (the GPU pack is not installed). The owner unlocked the phone; the run was started from Settings → Benchmark through the app's own screen (no instrumentation). Open story: *Chronicles of Amber*, chapter 3, "More than two minutes are ready to hear." Battery 71–72 %, 23 °C before and after.

**Measured:** CPU **8.9 s** (reference), NPU **4.6 s** with **99.3 %** of the CPU's answers (141 of 142 lines; the screen rounds to 99%); the whole run 32 s from the tap. GPU: "Not installed". No "Use …" button: new books already use the NPU (`selection.json` unchanged, all three packs on). No request section (SM8735 is a measured NPU).

**Afterwards:** the same book open with the same `opened_at`; no sample book; the home unchanged ("Chapter 3", "More than two minutes are ready to hear.", "Continue the story").

**Not run:** the GPU pack (not on the phone); the request email (not offered on this phone).

## 1.7.5 / code 109 — the benchmark's review fixes, 2026-11-25

A fresh whole-branch review of 1.7.0–1.7.4 found one critical and four important problems; all are fixed here, each with a device test that failed first except where noted.
- **A sample import outliving the UI** (critical): `recover()` now stops the `:import` worker's sample import (`ChapterPipeline.cancelImport`, then waits for the worker to exit) before restoring, and forgets the stopped import's record so the home shows no "Benchmark sample … Try again" card (`NativeComposition.forgetDocumentImport`). Tests `recover_stops_a_live_sample_import` (failed first on both counts).
- **The open story after a crash:** `MainActivity.onCreate` opens no story while a run's marker is left; recovery then opens the listener's. Seen on the emulator (below); no automated test.
- **A rotation cancelled the run:** the run lives in `BenchmarkSession`, for the process, and `recover()` leaves a run in this process alone. Test `recover_leaves_a_run_in_this_process_alone` (failed first).
- **Other actions during a run:** the app stays on the Benchmark page while a run goes, and imports refuse ("Wait for the benchmark to finish."). Seen on the emulator (Back stays on the page); no automated test.
- **A timeout ended the whole run:** a timeout inside one pack's import now fails that pack only. Test `a_timeout_fails_only_that_pack` (failed first).
- **The email for mail apps that ignore the intent's extras:** the subject and body travel in the `mailto:` link too. JVM test `mailto_carries_subject_and_body` (failed first).

**Checked here, on 1.7.5:** **417 JVM tests, 0 failures**; lint **0 errors, 8 warnings**; `app-debug.apk` SHA-256 `36f16370897381b999be0623c4385169bbe1ee290a25d4f7514cb67221b1e0be`. **Emulator** (`emulator-5580`): `BenchmarkAcceptanceTest` **9 of 9** (the cancel test now cancels the run's job). **Seen on the emulator's screen:** Back during a run stays on Benchmark; a rotation about 3 s into a 6.9 s run, and the run still ended Done; the UI process killed 2 s into a run while `:import` kept running, then the app reopened: home shows Harbour open with its `opened_at` unchanged, no sample book or import card, no error notice; the CPU row recorded "Stopped unexpectedly" (the screen shows "Failed").

**Not run:** as for 1.7.0–1.7.4 (GPU and NPU on a phone; the draft in a signed-in mail app).

## 1.7.0–1.7.4 / codes 104–108 — Benchmark under Settings, and the NPU (or faster) model request, 2026-11-25

**Branch:** `feature/benchmark` from `develop` 1.6.36 (`c795b9a`). Design and plan: rune-whisperbook `design/benchmark`, `docs/plan/2026-11-25-benchmark-design.md` and `-plan.md` (the owner approved the design 2026-11-25). Native libraries (untracked) copied from `android-plug-and-play`.

**What it adds:** Settings → App → Benchmark imports a one-chapter sample (*Pride and Prejudice* chapters 1–2) once per installed English speaker ranker pack that runs on this phone, in the `:import` worker, times it and compares its answers with the CPU pack's; offers the fastest for new books; and on a phone whose NPU is not measured offers "Request an NPU model" (Qualcomm) or "Request a faster model for this phone" (other makers) as an email draft. The owner's address comes from `local.properties` `npu.request.email` (a release build fails without it). The open story is closed for the run and reopened with its library place; its playlist and preparation record are cleared (the owner's choice). A run cut short is finished at the next launch from `files/benchmark/running.json`.

**Checked here, on 1.7.4:**
- `scripts/build-android.sh testDebugUnitTest lintDebug assembleDebug --offline`: **416 JVM tests, 0 failures** (new: `BenchmarkTest` 9, `NpuRequestTest` 8, `ui.BenchmarkScreenTest` 5); lint **0 errors, 8 warnings**. `assembleRelease` without the key fails with "Set npu.request.email in local.properties before building a release." `app-debug.apk` SHA-256 `bb7af73bdf1262cf74a2f4a483c3c773b0c84296de44a69ca0996784008d7ba4`.
- **Emulator** (`emulator-5580`, CPU ranker pack provisioned from `whisperbook-speaker-model/work/hf/…/cpu`, hashes matching the catalog): `BenchmarkAcceptanceTest` **6 of 6** on 1.7.3 (library, open book, `opened_at` and selection unchanged after a run; no open book stays none; recovery after a kill; a failed pack does not stop the others; a cancel leaves nothing to recover; the sample is one chapter with 142 decisions). CPU pack: 7.1 s in the test.
- **Seen on the emulator's screen (1.7.4):** Settings → Benchmark ("This phone: ranchu (AOSP) · Android 16"); Run → "Running English speaker ranker (CPU)…" with Cancel → CPU 6.8 s, GPU and NPU "Not on this phone"; afterwards Harbour open again with the same `opened_at`, no sample book left; "Use the CPU for new books" wrote `{"cast-ranker":true,"cast-ranker-gpu":false,"cast-ranker-npu":false}` and said "New books use the CPU."; "Request a faster model for this phone" opened Gmail (on its first-run screen; not signed in, so the draft itself was not seen). The debug previews `benchmark`, `benchmark-done`, `benchmark-running`, `benchmark-nomail` (Qualcomm layouts, the Use button, the no-mail copy fallback) were looked at too.

**Not run:** the GPU and NPU packs (need the owner's phone and go-ahead); the email draft's contents in a signed-in mail app; a release build with an address.

## 1.6.29 / code 96 — documentation only: 1.6.27 on the owner's phone, 2026-11-25

Same code as 1.6.27 / 94 (every commit bumps the version). It records the phone check 1.6.27's entry lists as not run.

**Setup:** the owner's A024 on **1.6.27** (`.targets/app-1.6.27-apk/`, `app-debug.apk` `37fadcfb…`, signed `d296b24a`), installed with `adb install -r` over 1.6.24: data, pairing (`a024-owner`) and licence acceptance kept. Companion 0.2.5 on `127.0.0.1:9443` through `adb reverse`. The owner turned on the server switch and deleted the test book.

**Seen and measured:**
- **`develop`'s screens with the remote engine:** the home ("Shall we go on?", the open book, "Continue the story"); Settings with the "This story / App" tabs, "Offline models" and "Companion server"; the companion panel ("Server: 127.0.0.1", the switch, "Read the Supertonic 3 licence", "You accepted its use restrictions for 127.0.0.1."); with the switch on, Settings says "Next import: character and voice models run on 127.0.0.1." with "Keep this import on the phone" (not seen before the merge's phone run).
- **A routed story stays with its server:** `book_en_12.txt` imported from "Add a story" with the switch on (12:00:48); Cast on the server (book `1aa57427`: 12 segment, 12 mentions, 1 reconcile, 1 attribute); the book page "English · Voices on 127.0.0.1"; from "Prepare narration" (12:01:16) to 12:02:16 the server completed 19 `voice.synthesize` and the phone ran none itself; no "no longer paired", no `invalid_render`.
- **Deletion:** the phone forgot the test book at 12:02:52.6; the server's copy was gone 3.3 s later.

**Not run:** `develop`'s reader features (chapters in sight, the page following the voice) on the phone beyond their JVM tests and the phone's earlier 1.5.43 runs.

## 1.6.28 / code 95 — documentation only: the 1.6.27 entry below, 2026-11-25

Same code as 1.6.27 / 94. The merge commit (`2171fbe`) went out without its entry; this commit adds it.

## 1.6.27 / code 94 — `develop` (1.5.43) merged into the remote engine, 2026-11-25

**Branch:** `feature/remote-stages`, merging `develop` 1.5.43 (`b76168e`: 1.5.42's library apart from Settings, model pages, chapters in sight, the page scrolling with the voice; 1.5.43's native libraries) into 1.6.26 (`772c63e`), so that `develop` can fast-forward to it (the owner's "Yes, merge them", 2026-11-25; the merge queue's rule: new work reaches `develop` fast-forward only).

**Conflicts, resolved:**
- `app/build.gradle.kts`: 1.6.27 / 94, above both sides.
- `ui/SettingsScreen.kt`: `LibraryBook` and `LibraryRows` stay in `LibraryScreen.kt`, where `develop` moved them (both sides already had `deleting`); `OffloadNote` is the remote engine's (`server`, `cast`, `voice`).
- `ui/ReaderHost.kt`: `develop`'s screens (Settings without the library; the library its own screen with "Add a story"; Models a screen, not a panel) with the remote engine's wiring: Settings' offload note and "keep it on the phone" read and clear `nextImportRoute` (`develop`'s `nextImportOffload` no longer exists); "Add a story" gets the remote engine's `server` choice; the companion panel gets the remote engine's parameters (route, offer, owed deletions, licence).
- Merged without conflict: `NativeComposition.kt`, `strings.xml`, `README.md`, `DESIGN.md`, `VERIFICATION.md` (`develop`'s 1.5.42 and 1.5.43 entries moved into version order below; the title line is `develop`'s).
- Native libraries (untracked): this worktree's, Cast `e47aeb5a…`, Voice `1f8862bb…` (both as 1.5.43's) and Conductor 1.4.8 `b742489c…` (the remote engine's).

**Checked here, on 1.6.27:**
- `scripts/build-android.sh testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest --offline`: **381 JVM tests, 0 failures** (365 on 1.6.26 and `develop`'s, among them `ReadingWindowTest` 5 and `ui.ReaderUiTest` 11); lint **0 errors, 10 warnings**. `app-debug.apk` SHA-256 `37fadcfb2dd60437fa04232322bd710e6bf905ae00609d85bd19c3482046a461`, test APK `65ddb5a1…`, both signed `d296b24a…`.
- **Emulator** (`emulator-5580`): `StagesRoutingTest` **19 of 19**, `RemotePreparationTest` **12 of 12**, `RemoteImportTest` **18 of 18**, `VoiceLicenceTest` **3 of 3**, `CompanionClientTest` **12 of 12**.
- **Seen on the emulator's screen:** the home ("Shall we begin?", "Add a story"); Settings with "Offline models" and "Companion server" only; the companion panel's pairing form; "Your library" as its own screen with "Add a story".

**Not run on 1.6.27:** the owner's phone; a routed import or the "Next import: … on SERVER" line in the merged Settings (needs a paired server); `develop`'s reader features (chapters in sight, the page following the voice) beyond their JVM tests.

## 1.6.26 / code 93 — documentation only: check 1 again on the owner's phone, 1.6.24 against 1.5.43, 2026-11-24/25

Same code as 1.6.24 / 91 (every commit bumps the version). Only this entry changed. It records the remote-engine design's check 1 ("unchanged when local": the same audio, the same rate within 5 % as `develop`), run again because 1.6.20 had been 18.5 % slower than 1.5.43 from the same 34 °C.

**Setup:** the owner's A024, **charging** all night (62 % to 92 %; the afternoon's run was on battery, so the rates below compare with each other, not with it). The measured book: "Chronicles of Amber" imported again with the server stopped (no server offered), book `78b21893`, 2,390 pages, in 46 s; `files/verification/large-import-result.json` pointed at it for the run (the original, `f54d0732…`, put back after). A fresh on-phone backup (`bak-ab`, 778 files) restored before every turn, so every turn prepared the same passages from the same state; the owner's own 2026-11-23 backup was renamed aside and put back after (7,096,808 kB, 107,360 files). Each turn: `bench/android/queue_ab.sh` (install, restore, wait for skin ≤ 34 °C, then `prep_rate.sh` for 15 minutes, screen woken, never unlocked). APKs: 1.6.24 `.targets/app-1.6.24-apk/` (`653f1730…`), 1.5.43 `.targets/app-1.5.43-apk/`, both signed `d296b24a`.

**Measured (`work/merge-queue/remote-engine-check1b-2026-11-24/`):**

| Turn | Build | Skin at start | s of audio / s of preparation | Takes | Waits to cool | Rests | Peak `:preparation` |
|---|---|---|---|---|---|---|---|
| B1 23:17 | 1.6.24 | 31.2 °C | **1.25** | 339 | 1 (30.0 s) | 49 (90.9 s) | 1.62 GB |
| A 23:41 | 1.5.43 | 33.9 °C | **1.11** | 313 | 0 | 71 (159.7 s) | 1.60 GB |
| B2 00:06 | 1.6.24 | 33.8 °C | **1.21** | 330 | 0 | 85 (142.5 s) | 1.61 GB |

- **Same audio:** 1.5.43 against 1.6.24, 304 of 304 utterances in both with byte-identical audio; B2 against B1, 321 of 321 (`compare_takes.py`).
- **Rate:** from the same ~34 °C, 1.6.24 made 1.21 s/s against 1.5.43's 1.11 (+9 %); its turn from 31 °C made 1.25. 1.6.24 is not slower; the afternoon's 18.5 % deficit of 1.6.20 (five cool waits) did not recur.
- **Within 5 %:** the same build varies by more than 5 % between turns (1.5.43: 1.30 in the afternoon on battery, 1.11 tonight charging; 1.6.24: 1.25 and 1.21), so single 15-minute turns cannot resolve a 5 % bound in either direction. Verdict: **audio measured-pass; rate: no regression found** (faster in both comparable turns), the literal 5 % bound not resolvable by this method.

**After:** the pointer file and the owner's backup put back; the app left on 1.6.24 with its pairing; the re-imported Amber stays in the library (the owner can delete it).

## 1.6.25 / code 92 — documentation only: 1.6.24 on the owner's phone, 2026-11-24

Same code as 1.6.24 / 91 (every commit bumps the version). Only this entry changed. It records the phone check that 1.6.24's entry lists as not run.

**Setup:** the owner's A024 on **1.6.24** (`.targets/app-1.6.24-apk/`, `app-debug.apk` `653f1730…`, signed `d296b24a`), installed with `adb install -r` over 1.6.21: data, pairing (`a024-owner`) and licence acceptance kept. Companion 0.2.5 on `127.0.0.1:9443` through `adb reverse` over wireless debugging. The owner unlocked the phone, turned on the server switch and deleted the test book.

**Seen and measured:**
- **The companion panel** (licence accepted for this pairing): "Server: 127.0.0.1", the switch on, "Read the Supertonic 3 licence", "You accepted its use restrictions for 127.0.0.1.", then the copy line. The accepted wording had not been seen on a screen before.
- **A routed story goes to its own server** (the real pairing record, not a test fake): `book_en_12.txt` imported with the switch on at 17:32:15; Cast ran on the server (book `abac3e26`: 12 segment, 12 mentions, 1 reconcile, 1 attribute). "Prepare narration" at 17:32:45; by 17:33:54 the server had completed 26 `voice.synthesize` (27 prepare, 26 timing), and the phone ran none itself; no "no longer paired", no `invalid_render`.
- **Deletion:** the phone forgot the book at 17:34:24.8; the server's copy was gone 0.9 s later.

**Not run:** a second server, a certificate change, or a pairing restored from the remembered list on the phone (the emulator and JVM tests cover them).

## 1.6.24 / code 91 — a story's server is the one it was imported with; the panel asks again after a re-pair, 2026-11-24

**Branch:** `feature/remote-stages`, on 1.6.23 (710151b). Android only. The two findings parked at the final whole-branch review (rulings record, "parked — I2 same-name inheritance" and "panel status after same-client re-pair").

**Changed:**
- **A pairing is the device name and the server's certificate** (`Offload.Pairing`, `samePairing`). Pairing again as the same device with the same certificate keeps the pairing id, at any address (the server moved; Companion's `invite` rotation). Another certificate is another server, even at the same address, so it gets a new pairing id and the panel treats it as replacing the pairing (owed deletions are asked for first). Before, the device name alone kept the id, so a different server paired under the same name inherited the stories' routes and owed deletions. The rule ruled at the time ("client id and endpoint or pin") was narrowed after review: another server can answer at the same address, and Companion cannot prove a book is its own (no read-only book request; the pairing answer lists only configured books).
- **Earlier pairings are remembered** (`no_backup/companion/pairings-known.json`: device name, certificate fingerprint, pairing id; no address, no token; the latest 16, one entry per pairing; written before the new connection, so a pairing being replaced stays known). Pairing a server again after another restores its pairing id, so its stories and owed deletions resume (`Offload.pairingIdFor` over the known list and the current pairing). Disconnecting keeps this list, on purpose.
- **A story's stages go only to its own server** (`NativeComposition.routePaired` in `routeStage`). When its route's pairing id is not the current pairing (another server paired since, none, or a record that cannot be read), a phone that can run the step runs it here; one that cannot stops with `RouteUnpaired`: "This story was imported with a server that is no longer paired here (another server was paired since, or its certificate changed). Import the story again, or pair the original server again in Settings, Companion server, with the same device name." Waiting would never end. A remote call also carries its route's pairing id (`StageCall.pairingId`), and `CompanionClient.execute` refuses, on the very pairing record the call uses and before asking or sending anything, a pairing replaced since routing decided; routing then decides again.
- **The panel asks the server again after every successful pairing** (`pairings` key on its status). Before, pairing again as the same client kept the pairing id, so the status stayed "Pair SERVER again".
- **What it costs:** a deliberate change of a server's certificate (for example `dev_cert_names`) is now a new pairing: its routed stories continue here on a phone that runs the models, and stop with the message above on one that cannot (only importing them again helps); copies owed to it under the old certificate cannot be deleted any more; Supertonic's acceptance is asked again (it is kept per pairing). The panel's warning before a replacing pairing now ends "Once you pair as another device or with another server, this phone cannot delete them."

**Checked here, on 1.6.24:**
- Tests first: `OffloadRulesTest` (`pairing_again_as_the_same_client_with_the_same_server_keeps_the_pairing_id`, `a_different_server_under_the_same_device_name_gets_a_new_pairing`, `a_server_paired_again_after_another_gets_its_own_pairing_id_back`, `a_pairing_as_another_client_or_with_another_server_replaces_the_current_one`); on the device `StagesRoutingTest` (`a_story_of_another_pairing_runs_here_and_never_on_the_paired_server`, `a_story_of_another_pairing_stops_when_this_phone_cannot_run_it`, `an_unreadable_pairing_runs_here_or_stops_and_never_waits`), `RemotePreparationTest.a_remote_call_refuses_a_pairing_replaced_since_routing`, `CompanionClientTest.a_server_paired_again_after_another_gets_its_pairing_id_back` (through `savePaired`; the remembered file holds no address and no token).
- The device suites now fake the server's pairing (`"p"`) in `setUp` for the routes they use, whatever the emulator is paired with; their assertions are unchanged.
- `scripts/build-android.sh testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest --offline`: **365 JVM tests, 0 failures** (363 on 1.6.23); lint **0 errors, 15 warnings** (unchanged; one hint of the first build, `mutableStateOf(0)`, fixed). `app-debug.apk` SHA-256 `653f1730771e7dbd3fc2c7292cf68d584c4899d47ec28d09d6f1bad0e4f670d8`, test APK `b7676d64…`, both signed `d296b24a`.
- **Emulator** (`emulator-5580`): `StagesRoutingTest` **19 of 19**, `RemotePreparationTest` **12 of 12**, `RemoteImportTest` **18 of 18**, `VoiceLicenceTest` **3 of 3**, `CompanionClientTest` **12 of 12**.
- **Seen on the emulator against Companion 0.2.5** (first 1.6.24 build, same panel code but the pairing comparison): paired as `emulator-remote-4`; `revoke --client emulator-remote-4` on the server; reopened, the panel said "10.0.2.2 no longer accepts this phone's pairing. Pair 10.0.2.2 again above…"; a new invite, paired again in the same open panel: it asked again and showed the switch and the licence lines. The stale state on the old build was not reproduced here.
- Two independent reviews. The first found that an address match let another server in, that a story stopped for good once another server was paired, a window between the check and the send, and an endless wait on an unreadable pairing record: all fixed above. The scoped re-review of the rework found the check still made on a first read of the record (moved into `CompanionClient.execute`) and the message false after a certificate change (reworded); also fixed: one remembered entry per pairing, written first. Kept as they are: an unreadable pairing record reads as "no longer paired" (rare; the step runs here or stops instead of waiting); the remembered list is read and written outside the credential lock (pairing is the listener's own action).

**Not run on 1.6.24:** the owner's phone; a real second server.

**Known open (pre-existing, from the review):** for a book whose record cannot be read, the owed deletion names the current pairing (`remoteRoute`), so a server it never went to can be asked to delete that id (only the id is sent).

## 1.6.23 / code 90 — the licence link no longer reads as the acceptance (F-P2), 2026-11-24

**Branch:** `feature/remote-stages`, on 1.6.22 (f33c884). Android only.

**Why (phone run 2026-11-24, finding F-P2):** the companion panel's "Supertonic 3 licence" link opens the licence to read. The owner opened it, read it, closed it, and took the licence as accepted. Nothing was saved and the switch stayed off; the acceptance sheet only opens when the switch is turned on.

**Changed:** the link reads "Read the Supertonic 3 licence" (`ServerChoices.LICENCE_LINK`), and under it the panel says either "Reading it accepts nothing. The switch asks you to accept its use restrictions first." or, once accepted for this pairing, "You accepted its use restrictions for SERVER." (`ServerChoices.licenceNote`; `CompanionPanel` asks `VoiceLicenceAcceptances.isAccepted` for the pairing through a new `licenceAccepted` parameter, read again when the chosen route changes). The first wording tried ("Turning this on asks you…") was changed after it was seen on the screen, because the copy line under it also begins "Turning this on".

**Checked here, on 1.6.23:**
- Test first: `ServerChoicesTest.the_licence_link_reads_as_reading_and_says_where_acceptance_happens` (did not compile before `LICENCE_LINK` / `licenceNote` existed).
- `scripts/build-android.sh testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest --offline`: **363 JVM tests, 0 failures** (362 on 1.6.22, 1 new); lint **0 errors, 15 warnings** (unchanged). `app-debug.apk` SHA-256 `f43d85350fac9fc5903391ab5ade6ed63f1ed56515af17e6943c6d2b06ed94f0`, test APK `69987b43…`, both signed `d296b24a`.
- **Seen on a screen** (`emulator-5580`, paired again as `emulator-remote-4` with a new invite to Companion 0.2.5 at `https://10.0.2.2:9443`): the panel shows "Server: 10.0.2.2", the switch, "Read the Supertonic 3 licence", and "Reading it accepts nothing. The switch asks you to accept its use restrictions first." above the copy line, with nothing overlapping.
- Emulator: `VoiceLicenceTest` **3 of 3**, `StagesRoutingTest` **16 of 16**.

**Not run on 1.6.23:** the accepted wording on a screen (it needs the licence accepted, which is the owner's tap; it is JVM-tested); the owner's phone.

## 1.6.22 / code 89 — documentation only: 1.6.21 on the owner's phone, 2026-11-24

Same code as 1.6.21 / 88 (every commit bumps the version). Only this entry changed. It records the phone check of F-P1's fix that 1.6.21's entry lists as not run.

**Setup:** the owner's A024 on **1.6.21** (`.targets/app-1.6.21-apk/`, `app-debug.apk` `c844223b…`, signed `d296b24a`), installed with `adb install -r` over 1.6.20, data, pairing (`a024-owner`) and licence acceptance kept. Companion 0.2.5 on `127.0.0.1:9443` through `adb reverse` over wireless debugging. The owner turned on "Run character and voice models on 127.0.0.1"; `book_en_12.txt` was imported (Cast on the server) and "Prepare narration" tapped at 15:55:24. The phone was charging.

**Measured (logcat, the server's ledger, the phone's take records):**
- After 20 passages voiced on the server, the server was stopped (SIGINT, 15:56:15.789) while it ran `voice.synthesize` for a passage it had prepared at 15:56:15.26.
- 15:56:15.596: "Preparing a passage again: it was prepared at REMOTE and is voiced at LOCAL". The phone prepared that passage itself (`voice.prepare` native 499 ms) and voiced it (`voice.synthesize` native 1,769 ms), then went on with the next passages here. No `invalid_render` anywhere in the run's log; the book page said "Preparing the next passage" with no error and no tap.
- 29 passages were voiced here. After the restart (15:56:56) the first server synthesis came at 15:57:05.7 (10 s). The interrupted server execution ended `worker_lost` and was never adopted.
- **No duplicates:** at 15:58, 74 takes, 74 adoptions for 74 distinct passages, none with more than one take, all in book `3616f236`.
- The owner deleted the book on the phone at 16:06:14.9; the server's copy (book row and grants) was gone 2.6 s later.

**Verdict:** F-P1 fixed on the phone: check 7's phone half passes on 1.6.21 (continues here with the same profile, resumes on the server, no duplicate takes). **Not run:** the held render request case (`voiceHeld`) with real Voice; it needs a seek or correction between a passage's registration and adoption at the moment of a switch.

## 1.6.21 / code 88 — a passage the server prepared is never voiced by this phone's Voice (F-P1), 2026-11-24

**Branch:** `feature/remote-stages`, on 1.6.20 (dd60bd1). Android only.

**Why (phone run 2026-11-24, check 7, finding F-P1):** the server was stopped between a passage's `voice.prepare`, which ran on the server, and its `voice.synthesize`. `invoke` decides each call alone, so the synthesis fell back to this phone with the server's render request, and this phone's Voice refused it: `invalid_render`, "Render does not match frozen script, voice library and current intended normalization". Preparation stopped until "Try preparing again". Voice's `synthesize` prepares the passage again itself and requires the render request to be byte for byte its own (whisperbook-voice `src/lib.rs`, `synthesize`); the server runs Voice 1.1.5, this phone 1.1.0. `voice.timing` makes no such check.

**Changed:**
- **A passage's place (`PassagePlace`).** Its first Voice step records where it ran; its synthesis runs there too (`StageRouting.continuing`): on the server, or waiting for it (a phone that cannot run Voice, as before); a passage prepared here stays here even when the server is back.
- **A passage that must move starts again (`PassageMoved`, `PassagePlace.voiced`).** When a server-prepared passage's synthesis cannot run on the server (it cannot be reached, it holds nothing now, or it refuses the pairing) and this phone can run Voice, `invoke` throws `PassageMoved` instead of running it here; the passage is prepared again here from `voice.prepare`, then synthesized here. At most 2 restarts per passage, then "This passage kept moving between this phone and the server. Try again." Both preparation paths do it (the windowed loop's `voiceWork`, and the per-chapter loop).
- **A restart runs where the passage moved** (this phone): its first step is not tried on the server again, so a link that fails only one way (prepare gets through, synthesis does not) still ends here.
- **A render request the Conductor already holds** (registered before the take was adopted, e.g. the listener moved on while a passage was voiced; where it was made is not known) is synthesized where synthesis runs now; if that Voice refuses it as another's (`invalid_render`), the passage is prepared again there and that is voiced (`PassagePlace.voiceHeld`). The Conductor accepts the new render request in place of the held one (Conductor `authority.rs`: accepting a render request replaces it and re-derives the passage's wanted key, which `adopt_take` then uses).
- **Unchanged:** a book with no route (no place is consulted: `continuing(null, …)` is the step's own decision); `voice.timing` (not constrained: it does not check the render request against its own preparation).

**Checked here, on 1.6.21:**
- Tests written before the code: `StageRoutingTest.a_step_runs_where_its_passage_input_was_made`, `PassagePlaceTest` (7, four of them for the held render request), and on the device `StagesRoutingTest`'s `a_passage_records_where_its_first_step_ran`, `a_server_prepared_passage_is_never_synthesized_here`, `a_server_prepared_passage_moves_when_its_pairing_is_refused`, `a_passage_prepared_here_stays_here_when_the_server_is_back`, `a_server_prepared_passage_is_synthesized_on_the_server`. Not run red separately: without the new types they do not compile.
- `scripts/build-android.sh testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest --offline`: **362 JVM tests, 0 failures** (354 on 1.6.19, 8 new; the last, added after the device runs, is a JVM test only, so the APKs did not change); lint **0 errors, 15 warnings** (the same 15 as 1.6.19, none in the changed files). The APKs the device tests ran, both signed with the queue key `d296b24a…`: `app-debug.apk` SHA-256 `c844223bb65b4bd6b236ae7f31c2b3ade7e3bf1ac70bc8cc436508b8c7d72b3a`, test APK `69987b43…`.
- **Independent review** (a fresh reviewer on the diff): no critical finding; the fix closes F-P1 on every path it targets (the fallback after an unreachable server, `PairAgain`, capabilities that cannot be fetched, the look-ahead lane, the per-chapter loop, `ServerWait`'s retries); `PassageMoved` escapes nowhere and is not swallowed; nothing is registered twice; books with no route are unchanged. Its two findings are fixed above (the held render request: Important; the restart's place: Minor). A third, kept as is: on a restart the per-chapter loop's grant list keeps the abandoned render request (harmless: that list gathers every render request). A scoped re-review of the two fixes approved them; of its minor notes, two small cases were added to `PassagePlaceTest` (a move and a second refusal pass through `voiceHeld`), and one is accepted: a held render request prepared again on this phone, in a passage expected on the server, is not heat-paced (heat pacing is decided once per passage, before it runs).
- **Emulator** (`emulator-5580` only): `StagesRoutingTest` **16 of 16** (5 new), `RemotePreparationTest` **11 of 11**, `RemoteImportTest` **18 of 18** (their live tests skip without runner arguments). The emulator's 1.6.19 had been signed with another key (`a97cf56b`), so `install -r` was refused: the app was **uninstalled on the emulator** and 1.6.21 installed fresh. Its old pairing (`emulator-remote-4`), licence record and test books are gone; pair it again for the next run against the server.

**Not run on 1.6.21:** the real switch with real Voice on both sides (the emulator holds no packs, so these tests use fake stages); the owner's phone; the live tests; the full device suite.

**Known open:** the server and this phone still run different Voice versions (1.1.5 and 1.1.0), so a passage moved between them sounds as its new Voice makes it; whether the two make the same audio is check 3, not run.

## 1.6.20 / code 87 — documentation only, 2026-11-24

Same code as 1.6.19 / 86 (the owner's rule is that every commit bumps the version). No code changed and nothing was re-run for it; the 1.6.19 test results below stand for this code. Only VERIFICATION.md changed: the waiting-note timing, the qualification of the full device suite's failures, what was seen on a screen, and the known open items, all in the 1.6.19 entry.

## 1.6.19 / code 86 — the final fix wave: the server offered on any phone, no orphaned server copies, re-pair errors stop, 2026-11-24

**Branch:** `feature/remote-stages`, on 1.6.18 (23f68fe). Android only: the final fix wave after the whole-branch review of the remote-engine work.

**Changed:**
- **The offer (I1).** The companion panel offers the server for what it holds (English: Cast, and Voice when held; French: Cast only), whatever this phone's own packs (`RemoteImport.offer`, `held`). "Add a story" offers it only for the stages this phone cannot run (`Offer.forImport`), and always shows a route already chosen in the panel. `ServerChoices.stale` compares a chosen route with what the server holds, so a route chosen on a phone that holds the packs stays.
- **No orphaned server copies (I2).** Pairing again as the same `client_id` (Companion 0.2.5's `invite` rotation: the same client, its books kept, a new token) keeps the pairing id, so books' routes and owed deletions carry over (`Offload.pairingIdFor`, `CompanionClient.savePaired`). Before a disconnect, or a pairing as another device, the panel asks the server now for every owed deletion (`LibraryDeletion.sendOwed`, `NativeComposition.sendOwedDeletions`); if some cannot be sent it says how many deleted stories' copies remain on SERVER and waits for "Disconnect anyway" / "Pair anyway" or "Keep this pairing". The switch notes (panel and `server_switch_note`) and README now say the copy is deleted when the story is deleted here while that server is paired.
- **A failed job is not pinned (I3).** A failed execution that is not retried (not retryable, or out of attempts) or a cancelled one is forgotten (its `jobs` and `controls` rows, `forgetJob`), so the next try submits a new execution; no output existed, so no take is duplicated. The attempt a retry was just sent for, seen failed again, is thrown as before and kept.
- **One connection load per call (I4).** `execute` reads and decrypts the pairing record once and computes the server's resident model files once, and passes them to validation, upload, `materialize` and the retry control. The decrypted record is reused across calls while its file is unchanged (inode, modification time, length), so routing's questions within a passage add no decryption.
- **Check 1, literally (M1, M2).** A local import's fingerprint keeps 1.5.x's key `"target": null`, so an import cut short on 1.5.x resumes its book id. `LibraryDeletion.resume` takes the library lock for owed copies only when `pending-remote-deletions` exists; `importOnWorkerLocked`'s `finally` calls `endAttempt` only for an import with a remote route.
- **Errors that need a re-pair (M3).** HTTP 401 (token revoked or replaced) and a certificate the pinned trust refuses (`SSLPeerUnverifiedException`, or a `CertificateException` cause: the pin, the hostname, the validity) are `PairAgain`: "SERVER no longer accepts this phone's pairing. Pair SERVER again in Settings, Companion server." In a stage (`RemoteErrors.map`) and in routing (`serverHolds`), a phone that cannot run the step stops with it, never "Waiting for SERVER"; one that can runs the step here with the same profile. `settleRoute` says "Pair SERVER again" for those, "SERVER refused this import (code)" for another 4xx, and "Cannot reach SERVER" only when the server did not answer. The panel says when the server refuses the pairing.
- **The book page (M4).** "English · On this device" stays only for a book with no route. A routed book reads "English · Voices on SERVER" (Voice routed) or "English · Characters on SERVER" / "French · Characters on SERVER" (Cast only), then "SERVER keeps a copy of this story's text. Deleting the story here while SERVER is paired deletes that copy." (in place of "Voices come from SERVER"). The header follows the book's route, so it never shows "On this device" while the server's name loads.

**Checked here, on 1.6.19:**
- TDD, each finding's test first. Failed before the fix: I1, I2, I3's rule, M3 and M4 did not compile (no `offer` / `forImport`, `pairingIdFor` / `replacesPairing` / `sendOwed` / `copiesLeft`, `afterFailure`, `RemoteErrors.kind`, `StoryPlace`); on the emulator, `a_forgotten_failed_job_gives_the_next_try_a_new_execution` with `NoSuchMethodException` (`forgetJob`), `one_connection_load_per_remote_call` with "expected:<1> but was:<7>", and `an_interrupted_local_import_from_1_5_keeps_its_book_id` with a new book id; on the JVM, `a_resume_with_nothing_owed_to_a_server_takes_no_library_lock` with "expected:<0> but was:<1>". All pass after.
- `scripts/build-android.sh testDebugUnitTest lintDebug`: **354 JVM tests, 0 failures** (339 on 1.6.18, 15 new); lint **0 errors, 15 warnings** (15 on 1.6.18 too). `assembleDebug assembleDebugAndroidTest`: built; the APKs the device tests ran: `app-debug.apk` SHA-256 `f3a1ae2b762d43371bf90029c15ca7b34ae12d83216f079a27589d23d9419857`, test APK `a2d46913…`.
- **Emulator** (`emulator-5580` only, `adb install -r` + `am instrument`; the app was not uninstalled): `CompanionClientTest`, `RemoteImportTest`, `RemotePreparationTest`, `StagesRoutingTest`, `StageRouteJsonTest`, `VoiceLicenceTest`, `BookDeletionAcceptanceTest`: **58 tests, 53 passed, 0 failed, 5 skipped** by assumption (the two live tests, without runner arguments; the opt-in licence screenshot; `BookDeletionAcceptanceTest`'s two opt-in tests). Run twice, the same both times. Among them the new `a_forgotten_failed_job_gives_the_next_try_a_new_execution`, `one_connection_load_per_remote_call`, `an_interrupted_local_import_from_1_5_keeps_its_book_id`, `before_the_pairing_goes_what_is_owed_is_sent_or_counted`, `a_pairing_replaced_after_the_listeners_yes_drops_the_entry_and_sends_nothing`, `a_book_id_is_sent_after_pairing_again_as_the_same_client_and_not_as_another`, `a_refused_pairing_stops_with_pair_again_and_a_capable_phone_runs_here`, and the 401 and certificate cases of `remote_errors_map_by_what_they_mean`.
- The emulator's own state: during the runs its real pairing (`emulator-remote-4`) was moved aside, so no test could reach the real server; afterwards the pairing record (SHA-256 prefix `c96a7484a523`), the licence acceptance and the open book's files (`current-book.json`, `playlist.json`, `preparation.json` of book `7434f224…`) were put back byte for byte. `RemoteImportTest` now deletes the books it makes (by the names it gives them); the library again holds only `book_en_12` and `harness_copy`.

**Not run on 1.6.19:** the live opt-in tests and any run against the real server; Companion 0.2.5's rotation and `revoke` were not met by the app (the pairing-id rule is JVM-tested and tested on the device's encrypted record, without a server). The panel's confirmation, its "pair again" line and the book page's new lines were not looked at on a screen (the project has no Compose UI tests; their decisions and the confirmation's wording are JVM-tested). Nor the full device suite (last run on 1.6.10, below).

**Seen on a screen, after the 1.6.19 commit:** the controller looked at the companion panel (the server line, the "Run character and voice models on 10.0.2.2" switch, the "Supertonic 3 licence" entry, the copy-deletion note) and a routed book's page ("English · Voices on 10.0.2.2" and the copy line) on `emulator-5580`, against the real Companion 0.2.5 server. The disconnect confirmation and the "Pair SERVER again" line were not seen.

**Known open** (found by the final review; not fixed in this branch):
- Re-pairing keeps the pairing id when only the client name matches, so a different server paired under the same name inherits the previous server's routed books and owed deletions.
- After a re-pair that keeps the pairing id, the companion panel keeps showing "Pair SERVER again" until it is closed and reopened.

**What ran across this branch** (from the entries below and the controller's progress log; "not recorded" where neither says):

| Version | JVM tests | Device tests (emulator-5580) |
|---|---|---|
| 1.6.0 / 67 | 290 | `StageRouteJsonTest` 1/1 |
| 1.6.1 / 68 | 290 | `StagesRoutingTest` 5/5 |
| 1.6.2 / 69 | not recorded | `StagesRoutingTest` 10/10 |
| 1.6.3 / 70 | 296 | `CompanionClientTest` (live tests skipped) |
| 1.6.4 / 71 | not recorded | not recorded |
| 1.6.5 / 72 | 299 | `GrantDiscoveryAcceptanceTest` 13/13 |
| 1.6.6 / 73 | not recorded | `GrantDiscoveryAcceptanceTest` 17/17 |
| 1.6.7 / 74 | 301 | `RemotePreparationTest` 5/5, `StagesRoutingTest` |
| 1.6.8 / 75 | 302 | 25 tests |
| 1.6.9 / 76 | 310 | 31 tests (`RemoteImportTest` 5, `RemotePreparationTest`, `StagesRoutingTest`, `StageRouteJsonTest`, `CompanionClientTest`) |
| 1.6.10 / 77 | 315 | `RemoteImportTest` 9; the **full suite**: 194 tests, 28 failures (below) |
| 1.6.11 / 78 | 316 | 31 tests (`RemoteImportTest` 11, `BookDeletionAcceptanceTest`, `CompanionClientTest`, `RemotePreparationTest`) |
| 1.6.12 / 79 | 321 | `VoiceLicenceTest` 3/3 |
| 1.6.13 / 80 | 323 | `RemoteImportTest` 12, `VoiceLicenceTest`, `RemotePreparationTest`, `BookDeletionAcceptanceTest`, `CompanionClientTest`: 0 failures |
| 1.6.14 / 81 | 325 | `CompanionClientTest`, `RemoteImportTest`: 18 OK (live tests skipped) |
| 1.6.15 / 82 | 326 | 19 OK |
| 1.6.16 / 83 | 331 | `RemoteImportTest`, `CompanionClientTest`, `StagesRoutingTest`, `RemotePreparationTest`: 40 OK, 2 live tests skipped |
| 1.6.17 / 84 | 335 | 47 tests, 43 passed, 4 skipped |
| 1.6.18 / 85 | 339 | 3 named tests OK |
| 1.6.19 / 86 | 354 | 58 tests, 53 passed, 5 skipped |

- Lint: 0 errors wherever recorded; 15 warnings wherever a count is recorded (from 1.6.9 on).
- **The full device suite last ran on 1.6.10:** 194 tests, 28 failures, attributed to the environment: `ReleaseFlowTest` 8 (asserts the emulator is offline; it was not), `NeuralIntegrationTest` 9 and `PlaybackAcceptanceTest` 4 (the neural English packs are not installed), `ProgressiveAcceptanceTest` 3 (the English Supertonic pack is not installed), `LazyPlanningAcceptanceTest` 1 (English neural voice pack), `NativeIntegrationTest` 3 (system voice engine). Only these 3 were re-run at the base commit 36c44c1 (the same failures); the other 25 were attributed to the environment from their assertion messages. Not run since.

**End to end against the real server** (task D2: the debug app on `emulator-5580`, AVD `wb-remote-engine-36`, no model packs, the Mac's Companion at `https://10.0.2.2:9443`; none of these runs used 1.6.19):
- **Run 1, 1.6.13 / 80 (`e0211c8`), Companion 0.2.3:** pairing through the panel, the offer and Supertonic's licence gate worked; the app refused every remote Cast and Voice request before sending it (F1, the 64 MiB cap on server-held model files); both live tests failed (they were Document tests, and the pinned one stale for own books).
- **Run 2, 1.6.15 / 82 (`51e4959`), Companion 0.2.3:** 12 `cast.segment` and 12 `cast.mentions` ran on the server, byte-identical to the phone replay; Companion refused `cast.reconcile`'s version-2 candidates (F4). With the server stopped, the import said "Waiting for 10.0.2.2" and resumed 34–38 s after the restart, 25 jobs each once. A stop mid-request failed the import (F5). Both live tests failed (adapter version 0.1.0, F2b).
- **Run 3, 1.6.17 / 84 (`b1d93a0`), Companion 0.2.4:** **check 2 at app level: 1,206 of 1,206 Cast decisions equal to Cast's `en-speaker-ranker-v1` phone replay** (489 unknown, 473 narrator, 244 candidate; 0 different, none missing). **"Delete for good" removed the server's copy in under 0.35 s** (its book row, 58 executions, 93 grants, 183 events). Voice was refused on the phone (F6), the chapter step's wait was not shown (F7), a `worker_lost` job was never retried (F8). The own-book live test passed; the pinned one failed (F2c, test-only).
- **Run 4, 1.6.18 / 85 (`23f68fe`), Companion 0.2.4, installed over run 3's data:** Voice end to end: takes from the server, played in the reader. Check 7 passed during Voice preparation and during the chapter step: the screens said "Waiting for 10.0.2.2" (within 2 s (≤ 1.6 s with a job in flight)), ready audio kept playing through the Voice-phase stops, and a job cut off mid-run (`voice.synthesize`, and a chapter's `cast.attribute`) was retried as **attempt 2 of the same execution**. **Exactly one take per passage: 202 passages with a take, 0 with more than one** (203 `voice.synthesize`, one of them an attempt 2; no `render_request` sent twice). **Both live tests passed.** Run 4 did not repeat the 1,206 comparison or the deletion timing (both are run 3's).

**Not run on this branch:** anything on the owner's phone, so checks 1 (unchanged when local), 3 (same voice) and 4 (speed), and the phone half of check 7.

## 1.6.17 / 84, fixed in 1.6.18 / 85: nested model references, the chapter step's waiting note, retrying interrupted jobs

- Cause (D2 third run, F6-F8): `materialize` applied the 64 MiB cap to references nested in a downloaded JSON output, so `voice.prepare`'s `render_request` (which names the profile's 78 MB vector estimator) was refused; the chapter step's wait wrote `waiting` only to the import's own status, and the screens read the preparation's; a job a server restart interrupted is reported `failed`, `retryable: true`, and the phone never sent `control(retry)`; the pinned live test read its receipt without the book (F2c).
- Now: a nested reference that is a model file of the request's profile held by the server (the same resident set as `declaredInputs`) is shape-checked and neither capped nor downloaded (`Offload.nestedReference`, `CompanionClient.materializeWith`); every other nested reference keeps the cap and is downloaded and verified. The chapter step's `ServerWait` (`ChapterPipeline.chapterWait`) writes `waiting` / "Waiting for SERVER" to the preparation status and returns to "Understanding the next selected chapter…" when the stage resumes. When the observed execution is `failed` with `retryable: true` and fewer than `limits.max_attempts` attempts have run (attempt read from `attempt_id`), the client sends `control(retry)` (command key `retry-<attempt>`, expected revision from the server's latest snapshot) and keeps observing the same execution; a failed attempt seen again after its retry, a non-retryable failure and a cancel surface as before. The live test passes the book to `savedReceipt`.
- Ran: `scripts/build-android.sh testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest` (339 JVM tests, 0 failures; lint 0 errors, 15 warnings).
- Ran on emulator-5580 only, by `am instrument` after `adb install -r` (the app was not uninstalled; its pairing and book 7434f224 are intact): `CompanionClientTest#a_nested_held_model_file_is_neither_capped_nor_fetched_but_other_large_ones_are_refused` (a 78,400,833-byte held model file nested in a render request: one fetch, the file neither fetched nor capped; unheld, refused), `RemotePreparationTest#the_chapter_step_shows_the_waiting_note_and_goes_back_when_the_server_answers`, `RemotePreparationTest#a_connection_that_ends_mid_request_is_waited_for_in_preparation`: 3 tests OK. The chapter test makes and deletes its own book.
- Not run: the retry loop against a real server (the rules are JVM-tested; D2 must see a restart-interrupted job retried), the rest of the device suites, the live tests.

## 1.6.16 / 83, fixed in 1.6.17 / 84: a retry after a deleted copy, owed copies of cancelled imports, interruptions

- Cause (review of 1.6.16): `CompanionClient.deleteBook` cleared the upload journal but not the saved executions (`jobs`) and controls, so a retry of the same import resumed an execution the server had deleted and failed at its first poll (observation cursor ahead of the new execution); the deletion was owed only when the worker raised an exception, so a cancel, a kill or the 30-minute timeout left the server copy; "unexpected end of stream" was tested only at the mapping function; an interruption (`InterruptedIOException` other than a timeout, `FileLockInterruptionException`) counted as the server being away; and the server name was read inside the catch.
- Now: after the DELETE (or a 404) the client also removes the book's `jobs` and `controls` rows (`forgetBookState`). A routed import owes its server copy before its first stage, as an entry marked active for its attempt (`id<TAB>pairing<TAB>attempt`); the sender never sends a marked entry; the saved book's record removes it (`settle`); a failure releases it from the worker (`endAttempt`), a cancel, kill or timeout from `importOnWorkerLocked`'s finally, and any attempt that no longer runs at the next resume; a retry marks the same entry again, nothing is dropped; an entry whose book record exists is never sent. `RemoteErrors.map` turns an interruption into a `CancellationException` (interrupt flag restored) before anything else; the server name is read before the call.
- Ran: `scripts/build-android.sh testDebugUnitTest lintDebug assembleDebug assembleDebugAndroidTest` (335 JVM tests, 0 failures; lint 0 errors, 15 warnings).
- Ran on emulator-5580 only: `RemoteImportTest`, `CompanionClientTest`, `StagesRoutingTest`, `RemotePreparationTest`, `BookDeletionAcceptanceTest`: 47 tests, 43 passed, 0 failed, 4 skipped (the two live tests and `BookDeletionAcceptanceTest`'s two opt-in tests; an earlier "51 run" counted the skipped ones twice), including `a_cancelled_routed_import_leaves_an_owed_deletion_and_a_retry_clears_it`, `an_attempt_that_was_killed_owes_its_copy_at_the_next_resume`, `a_copy_already_deleted_does_not_stop_the_same_import_from_succeeding`, `a_deleted_book_leaves_no_saved_execution_to_resume`, `a_connection_that_ends_mid_request_is_waited_for_in_preparation`, `a_failure_reading_a_local_input_is_not_waited_for_and_not_sent_elsewhere` and "unexpected end of stream" in `transport_failures_wait_when_not_capable`.
- Seams: the retry-after-deletion fix is proved at the database (the saved execution is gone after `forgetBookState`, so the same stage key gets a new execution) plus an import-level test against the stand-in server; no HTTPS server with a pinned certificate was built. Not run: the live tests against the server, the D2 end-to-end rerun, a real kill of the import worker (the killed attempt is simulated by an entry whose attempt does not run).

## 1.6.15 / 82, fixed in 1.6.16 / 83: version-2 references, dropped connections, live tests' version, a failed import's server copy

- Cause (D2 rerun F4 phone side, F5, F2b, server copies): the client refused any reference whose `schema_version` was not 1 (a gendered book's `cast_candidates` and `voice_library` are 2); a server stopped mid-request ended with OkHttp's "unexpected end of stream" (a plain `IOException`), which counted as a failure and not as "cannot reach the server"; the live tests asked for adapter 0.1.0; and a failed or cancelled import left its book on the server with nothing here to delete it.
- Now: a reference's `schema_version` is valid when it is an integer of 1 or more (`Offload.schemaVersionOk`; the only check that required 1 was `validateReference`, which request validation, materialize, downloads and uploads all use; every other reference check stays). `RemoteErrors.map` counts every transport `IOException` as `ServerUnreachable` (EOF, protocol, socket, SSL, timeouts), except HTTP answers, remote execution failures and the tagged local file/store failure, which propagates as it is. Preparation uses the same mapping. The live tests take the adapter version from the server's capabilities, else the catalog Cast profile's. An import with a remote route that ends in failure or cancellation without a book record owes the server its removal (`pending-remote-deletions`, with the pairing id); the same import started again (same fingerprint, same book id) takes the entry back before it is sent, and one already sent is made again by the next stage (`createBook`).
- Ran: `scripts/build-android.sh testDebugUnitTest lintDebug` (331 JVM tests, 0 failures; lint 0 errors, 15 warnings), `assembleDebug assembleDebugAndroidTest`.
- Ran on emulator-5580 only: `RemoteImportTest`, `CompanionClientTest`, `StagesRoutingTest`, `RemotePreparationTest`, 40 tests OK, 2 skipped (the live tests, no runner arguments), including `a_failed_remote_import_queues_its_server_copy_for_deletion` and `a_version_two_reference_passes_the_clients_own_check`.
- Not run: the live tests against the server, and the D2 end-to-end rerun (stopping a real server mid-request).

## 1.6.14 / 81, fixed in 1.6.15 / 82: server-held model files, live tests for own books, licence view

- Cause (D2 F1): every request reference was capped at 64 MiB, so the pinned ranker (603 MB) and Supertonic's vector estimator (78 MB) failed with "Invalid portable artifact reference" before anything was sent. Now the cap applies to every reference except a model file of the request profile that the server holds (checked in the request, the send and the result's materialize, by one rule); a reference that is in the profile's `model_assets` and held by the server (`holds`) needs only a positive `byte_length`. Uploading a model file stays impossible.
- Ran: `scripts/build-android.sh testDebugUnitTest lintDebug` (325 JVM tests, 0 failures, including `resident_model_reference_has_no_size_cap` and `uploaded_artifact_over_64_mib_is_refused`; lint 0 errors, 15 warnings) and `assembleDebug assembleDebugAndroidTest`.
- Ran on emulator-5580 only: `CompanionClientTest` and `RemoteImportTest`, 18 tests OK. The two live tests (now own-book, `cast.reconcile`, skip with a message when the server lacks it) skip without runner arguments. A new on-device assertion covers a 603,161,133-byte held model file passing and the same file refused as an upload.
- Not run: the live tests against the server (no arguments given), and the end-to-end remote import (the D2 rerun). The licence view changes (full licence reflowed like Attachment A, a bottom fade while the restrictions scroll, "Read the full licence" as an underlined link) were not looked at on a screen.

## 1.6.13 / code 80 — the licence sheet is readable and the gate also holds for resumed imports, 2026-11-24

**Branch:** `feature/remote-stages`, on 1.6.12 (35c317d). Android only (C7 fix round 1).

**Changed:**
- `ServerLicenceSheet`: Attachment A is reflowed for display only (`VoiceLicence.pieces`: lines join unless the next is blank or starts "(x)"; headings, the lead line, 13 items with a hanging indent; the words and the asset are untouched). The restrictions scroll in their own region; accept and decline stay below it. "Read the full licence" opens `ServerLicenceFullSheet` (its own sheet), so reading it never moves the buttons. `WbSheet` gained `scrolls` (default true).
- `NativeComposition.settleRoute`: a route with Voice and no recorded acceptance for its pairing and the bundled licence hash stops the import with a message naming the server, before anything is sent. That covers a route resumed from `imports/<id>/request.json`.
- Dismissing the sheet (back, scrim, swipe) leaves the route as it was; only "Not now" writes the Cast-only route and only "I accept" writes the Voice route. A failed save of the acceptance shows a message and declines instead of crashing.
- Companion panel: a "Supertonic 3 licence" entry (when the server offers Voice) opens the full licence.
- `licence_sheet_screenshot` runs only with `-Pandroid.testInstrumentationRunnerArguments.screenshots=true`.

**Checked here:**
- TDD: `RemoteImportTest.a_resumed_voice_route_without_acceptance_stops` failed on the emulator before the `settleRoute` check; the JVM reflow tests did not compile before `VoiceLicence.pieces`. Both pass after.
- `testDebugUnitTest`: **323 tests, 0 failures** (new: `attachment_a_reflows_into_headings_a_lead_and_whole_items`, `reflow_keeps_every_word_of_the_bundled_licence`). `lintDebug`: 0 errors, 15 warnings. `assembleDebug assembleDebugAndroidTest`: built.
- **Emulator** (`emulator-5580`): `RemoteImportTest` (12 tests, acceptance recorded in setup), `VoiceLicenceTest`, `RemotePreparationTest`, `BookDeletionAcceptanceTest`, `CompanionClientTest`: 0 failures (the skips are tests that assume a real server or an installed pack, and the opt-in screenshot). A screenshot of the reflowed sheet with its footer (`c7-licence-sheet-2.png`) was taken on the emulator and read: headings, indented items, accept and decline visible.

**Not run:** anything on a phone; the accept, decline, dismiss and full-licence taps were not driven on a screen (no Compose UI tests), and the full-licence sheet and the panel entry were not looked at. No real Companion server.

## 1.6.12 / code 79 — Supertonic 3's use restrictions and licence before a server's Voice is used, 2026-11-24

**Branch:** `feature/remote-stages`, on 1.6.11 (2bc5321). Android only (C7).

**Changed:**
- `assets/licences/supertonic3-openrail-m.txt`: Supertonic 3's OpenRAIL-M licence, byte for byte the file in `whisperbook-voice/models/` (15,007 bytes, SHA-256 `0d944a91…2275e9f`, equal to Voice's pin; `cmp` showed no difference).
- `VoiceLicence` (decision, Attachment A extraction, licence hash) and `VoiceLicenceAcceptances` (one line per pairing id and licence hash in `noBackupFilesDir/companion/voice-licence-accepted.txt`, not in the encrypted credentials).
- `ui/ServerLicenceSheet`: names the server, says the voice is Supertonic 3 under OpenRAIL-M, shows Attachment A verbatim, "Read the full licence", accept / decline. `ReaderHost.chooseRoute` is the one way the add-story switch and the companion panel choose a route: a route with Voice asks first when this pairing and licence hash were not accepted; accept stores and chooses; decline (or an unreadable licence) leaves Cast only, or no route if the route was Voice only. `ServerChoices.stale` no longer drops a route that is a subset of the offer (Voice declined). A route without Voice, no route, and a never-paired phone are unchanged.

**Checked here:**
- TDD: `VoiceLicenceTest` (JVM) did not compile before `VoiceLicence` existed ("Unresolved reference 'VoiceLicence'") and passes after.
- `testDebugUnitTest`: **321 tests, 0 failures** (new: `voice_route_needs_accepted_licence`, route-without-voice, decline, Attachment A extraction, `a_route_with_voice_declined_is_still_offered`). `lintDebug`: 0 errors, 15 warnings. `assembleDebug assembleDebugAndroidTest`: built.
- **Emulator** (`emulator-5580`), class `VoiceLicenceTest`: 3 tests, 0 failures: `licence_asset_matches_pin` (SHA-256 written into the test), `accepting_once_per_pairing` (another pairing or hash is not accepted; a new store reads the file), and `licence_sheet_screenshot` (composes the sheet over `MainActivity` and runs `screencap`).
- The sheet's screenshot was read on the emulator (title, note, Attachment A text; buttons are below the fold of the scrolling sheet and the full-licence toggle was not tapped in the shot).

**Not run:** anything on a phone; the screen was not looked at on a phone. The accept and decline taps were not driven on a screen (no Compose UI tests); their logic is the JVM decision function and the store. (1.6.12 note, corrected in 1.6.13: `settleRoute` did not re-check the acceptance, so a resumed import could bypass the sheet.) No real Companion server.

## 1.6.11 / code 78 — choosing the server at import, the book page, deleting the server's copy, 2026-11-24

**Branch:** `feature/remote-stages`, on 1.6.8 (36c44c1). Android only; the last Android task of the remote-engine work (C6).

**Changed:**
- `RemoteImport`: the Cast model a remote route pins is taken from what the server holds (English: `en-speaker-ranker-v1` / `cast-ranker`, else Qwen `cast`, else none and the rules stay local; the NPU and GPU rankers never). A French route never contains Voice.
- `NativeComposition.remoteOffer` / `settleRoute`: the server is offered only when it lists `client_books`, this phone cannot run the models and the server holds them; at import the server is asked again, a changed pairing, an unreachable server, or a server that no longer holds the stages the listener chose stops the import with a message naming the server, before anything is sent (only French Voice is dropped, by rule). `importDocument` takes `chosenRoute`; the route is in the book's first persisted record.
- Add-story sheet and companion panel: the switch “Run character and voice models on SERVER”, off until tapped, naming the server and what is sent. The legacy configured-book chips, “Use for the next import”, `OffloadTarget`, `importDocument`'s `offload` and `MainActivity.nextImportOffload` are removed (now `nextImportRoute: StageRoute?`, in the import request and fingerprint).
- Book page: “Voices come from SERVER” or “Characters come from SERVER”, only for a book with a route.
- `LibraryDeletion.Host.forgetRemote`: deleting a routed book deletes the server's copy; a failure is kept in `pending-remote-deletions` and retried at the next `resume()` (`sweepIfPending`).
- `CompanionClient`: a failed capabilities ask is kept for 60 s (then asked again); each import with a route also asks again.

**Checked in the first pass (1.6.9 / 76, `a2dc535`), not on 1.6.11:**
- New JVM tests `LibraryDeletionTest.delete_calls_forget_remote_once` and `forget_remote_failure_is_retried_on_resume` did not compile before the change and pass after; `RemoteImportRulesTest` (6 tests) covers the Cast choice and `french_route_never_contains_voice`.
- `testDebugUnitTest`: **310 tests, 0 failures**. `lintDebug`: 0 errors, 15 warnings. `assembleDebug assembleDebugAndroidTest`: built.
- **Emulator** (`emulator-5580`, `ANDROID_SERIAL` pinned), classes `RemoteImportTest` (5 tests: `server_offer_only_after_tap_writes_route`, `french_route_never_contains_voice`, a server that cannot own books, a server that holds nothing, the 60 s failure time-to-live), `RemotePreparationTest`, `StagesRoutingTest`, `StageRouteJsonTest`, `CompanionClientTest`: 31 tests, 0 failures. The server there is a fake (`ServerFacts` and a stand-in `Stages`).
- `BookTitleAcceptanceTest`, in this pass: it failed on that emulator at the base commit 36c44c1 with `cast.candidate_gender.v1 is not honoured` (its native library predates the feature), so `RemoteImportTest` clears that required feature for its local rules. In the wider run on the 1.6.10 build (below) it passed. Why the two runs differ was not established.

**Fix round 1 (1.6.10 / 77, `5e1a36d`):** local deletion never waits on the server (the book's route and pairing id are noted in `pending-remote-deletions`, the local delete and sweep finish, then the server is told on a background thread outside the deletion lock; a retry sends only to the pairing the book went to and drops the entry otherwise); the add-story sheet shows a chosen route (with the server's name, and without "stay on this device" lines) and drops one the server no longer offers; an import whose chosen stages the server no longer holds stops with a message naming it; the chosen server's name is read once per choice off the main thread. Checked: JVM 315 tests, 0 failures (new `LibraryDeletionTest` cases incl. `local_deletion_never_waits_on_the_server`, `ServerChoicesTest`); lint 0 errors / 15 warnings; emulator `RemoteImportTest` 9 tests, 0 failures (host `forgetRemote`: unrouted never sent, unpaired no call, failed send retried, changed pairing dropped; unheld chosen stage stops the import).

**Wider emulator suite** (`emulator-5580`, full `connectedDebugAndroidTest`, 194 tests, run on the 1.6.10 build; not re-run for 1.6.11 or since): **28 failures** (the runner's "There was 28 failure(s)"; an earlier count of 29 was a grep miscount). By class: `ReleaseFlowTest` 8 (asserts the emulator is offline; it was not), `NeuralIntegrationTest` 9 and `PlaybackAcceptanceTest` 4 (the neural English packs are not installed), `ProgressiveAcceptanceTest` 3 (the English Supertonic pack is not installed), `LazyPlanningAcceptanceTest` 1 (English neural voice pack), `NativeIntegrationTest` 3 (`backgroundPreparationExportsSchemaConformantArtifacts`, `workerPreparesAllChaptersAndAdoptsActualSpeech`, `frenchSampleRetainsEveryAdoptedTake`; system voice engine). Only the last 3 were re-run at the base commit 36c44c1, where they fail the same way; the other 25 were not run at base, and their causes are read from their assertion messages. In this run `BookDeletionAcceptanceTest`, `BookTitleAcceptanceTest`, `ImportAcceptanceTest` and the remote classes pass. The add-story sheet and companion panel changes are covered by JVM tests of their decision function only (the project has no Compose UI tests); not looked at on a screen.

**Fix round 2 (1.6.11 / 78, `2bc5321`):** the background telling survives a failed list write (logged, list unchanged); a routed record that cannot be read is still sent, with the current pairing; `CompanionClient.deleteBook` checks the pairing under the credential lock, so a re-pair in between sends nothing; the book page's server name is read off the main thread; the companion panel shows a chosen route (turn-off possible) and clears it only when the server answered with another offer or none. Checked: JVM 316 tests, 0 failures; lint 0 errors / 15 warnings; emulator `RemoteImportTest` (11 tests, with `a_routed_record_that_cannot_be_read_is_still_sent` and `a_book_id_is_not_sent_to_a_server_paired_since`), `BookDeletionAcceptanceTest`, `CompanionClientTest`, `RemotePreparationTest`: 31 tests, 0 failures.

**Not run:** anything on a phone; anything against a real Companion server. No UI screenshot was taken of the new switch or the book-page line.

## 1.5.43 / code 67 — 1.5.42 with 1.5.41's native libraries again, 2026-11-24

**Branch:** `feature/reader-ui`, on 1.5.42. No app code changes.

**Found:** 1.5.42's APK was built with stale native libraries. The worktree's `jniLibs` (not in git) held 1.5.27's set, the same files as the `android-develop` worktree's:

| Library | 1.5.41 (`develop` `0744392`) | 1.5.42 |
|---|---|---|
| Cast | 1.6.0 `e47aeb5abe4a3a92` | 1.5.4 `31e5111e864ec780` |
| Conductor | 1.4.7 `1739c95500c74ae3` | `f3d0bac` `ac77abe469af103f` |
| Voice | 1.1.5 `1f8862bba0c7dc91` | 1.1.2 `b794413044fe3a84` |
| Document | 1.5.0 `e4e7c41c658139f0` | the same |

- 1.5.42's Cast has no `cast.candidate_gender.v1` and no `storyteller_gender` (`strings`), and its Voice no `storyteller_gender`. 1.5.41's have them. So 1.5.42 dropped voices by gender (1.5.38/1.5.39) and Voice 1.1.4's single stored passage (1.5.36).
- QAIRT, ONNX Runtime and sherpa-onnx were the same files in both.

**Changed:** the 12 files of `app/src/main/jniLibs/arm64-v8a/` are copied from the `android-delete-fix` worktree (1.5.41's build), still not in git, and the version is 1.5.43, code 67.

**Checked here:**
- Every file in `jniLibs` has the SHA-256 of the same library in 1.5.41's `app-debug.apk`.
- `testDebugUnitTest`: **303 tests, 0 failures**. `lintDebug`: 0 errors and 15 warnings, as 1.5.42.
- **The new APK's libraries:** the same 14 files as 1.5.41's, and 13 of them byte-identical, Cast `e47aeb5abe4a3a92`, Conductor `1739c95500c74ae3`, Voice `1f8862bba0c7dc91` and Document `e4e7c41c658139f0` among them. Its Cast has `cast.candidate_gender.v1`.
  - The 14th, `libwhisperbook_bridge.so`, is built by the app's CMake from `app/src/main/cpp`, unchanged since 1.5.41. It is 1.5.42's file (`8e95e4b59ce6e1c5`): the same size and exports as 1.5.41's (`999d8c7343e4b60f`), which differs by the worktree path written into it.
- **APKs**, signed with the queue's debug key (`d296b24a…`, the phone's), `versionName` 1.5.43, `versionCode` 67: `app-debug.apk` `80d3c6e715a7ed8d…` and `app-debug-androidTest.apk` `bb69f037fe94b3ab…` (unchanged from 1.5.42), in `wb-worktrees/.targets/app-1.5.43-apk/`.

**Not checked:** the phone and the emulator. The phone runs 1.5.42; installing 1.5.43 waits for the owner's go-ahead. Whatever 1.5.42 prepared on the phone was made with the older Cast, Conductor and Voice, and is not looked at here.

**For later builds:** the `android-develop` worktree's `jniLibs` are stale the same way (1.5.27's). A build from it, or from any worktree, should check its libraries against the last verified APK first.

## 1.5.42 / code 66 — library apart from Settings, model pages, chapters in sight, the page scrolls with the voice, 2026-11-23

**Branch:** `feature/reader-ui`, on `develop` 1.5.41. The owner's five requests: library and settings apart; the reading page scrolling slowly instead of the line being read sitting at the top; the chapters visible, a tap starting there; a shorter hold for the sentence's menu; the model settings in a window of their own, ready for plugins as in Tachiyomi.

**Changed:**
- **Library:** its own page (`LibraryScreen`, `Screen.Library`), reached from a library icon beside Settings on the shelf. It holds what the foot of Settings held: storage, every book with Delete, archived books behind their switch, plus "Add a story". Settings keeps the models and the companion.
- **Offline models:** the bottom sheet (`ModelPanel`) is gone. `Screen.Models` lists the packs like extensions: on this phone, available, not for this phone. Each row shows kind, languages and size, with its state or a one-step Download. A row opens the pack's own page (`Screen.ModelPack`): description, install state, setup progress, the switch for new books, Download or Resume, Import, the import hint and the licence. Each pack describes itself with `PackFacts` and its own `PackWords` (`ModelPackFacts` reads them from the pinned catalog with the sheet's former wording), so a pack arriving as a plugin would give the same facts. Settings opens the pages over itself (`Navigation.push`), so back returns to Settings and then to wherever Settings was reached from.
- **Chapters on the reading page:** a row of chips under the top bar, built from the same rows as Contents. The listener's chapter is filled and kept in view; a left-out chapter is struck through and inert. A tap is Contents' "start from this chapter", with Undo. A chip says the number once (`ChapterChips.label`: "3 · The Crossing", but "Chapter 3").
- **Hold for the menu:** 250 ms on the reading page's text (`ShortPress`, through `LocalViewConfiguration`), instead of the system's 400–500 ms. Moving the finger still scrolls.
- **The page scrolls with the voice:**
  - Each paragraph reports where its spoken sentence starts and where the next one starts (`SpokenSpot`). While playing, a frame loop moves the page so that the spoken point sits on a reading line 30% down the page. The point moves from the sentence's line to the next sentence's line as its recording plays (`Follow.point`, from the player's position and duration), and the page eases towards it (time constant 450 ms).
  - Scrolling by hand stops the follow; it resumes 3 s after the finger lifts.
  - With animations turned off, the page moves once per sentence.
  - At rest on the reading line it looks again every 50 ms instead of on every frame; moving, it steps every frame.
  - The jump to the top is kept only for opening the page (now with the place on the reading line) and for a picked line under the sheet.
- **The long-book window behind the jump:** the reading page's window of a long book started at the line being played. Every checkpoint re-read it from there, so the line being read was always the first row. `WindowReader.readingStart` now starts the reading page's window 12 lines earlier, and keeps it while the voice moves through it. It moves on only when the voice is within the last quarter (at least 4 lines) or leaves it. Only `UiReaderPolling` passes a lead; every other reader of the window (playlist, preparation, playback) keeps the place as its first row. The windowed playlist already looks the place up inside the window.

**Checked here:**
- `testDebugUnitTest`: **303 tests, 0 failures**, 16 of them new:
  - `ReaderUiTest` (11): navigation of the new pages, pack states and grouping, sizes, the spoken point, progress, an even glide whatever the frame rate, chip labels.
  - `ReadingWindowTest` (5): the window's start, kept and moved on.
  - `LibraryRowsTest` now builds a `LibraryModel`.
- `lintDebug`: 0 errors and the same 15 warnings as 1.5.41, none in the changed files.
- **Preview screens** (`PreviewActivity`, new names `library`, `library-archived`, `library-archived-shown`, `library-delete`, `models`, `model-pack`, `model-pack-working`): looked at on the emulator, in `wb-worktrees/.targets/app-1.5.42-screens/`.
- **On the emulator** (`emulator-5554`, its test data; the app data was backed up first, 15,268 files, then 1.5.42 installed over 1.5.35):
  - The shelf shows the library icon beside Settings. The library lists the emulator's books with their storage (2.68 GB).
  - Offline models lists the real packs: English voices in use; French voices, Character understanding and the English ranker available; the NPU and GPU rankers under "Not for this phone" (the emulator has no Qualcomm SoC).
  - On "Authored bounded playback", the chip "Chapter 1" started that chapter with "Starting from Chapter 1." and Undo, which was then used.
  - On "Large PDF import measurement" (a long, windowed book):
    - Before the change, the line being read was the window's first row; after one line, the window moved and the next line was at the top.
    - With 1.5.42 the page opened with the text before the place above it. Narration was prepared for about 3 minutes and then played.
    - One paragraph's top moved 1532 → 1323 → 1097 → 887 → 733 → 501 px over about 25 s. A 40 s recording shows the spoken line staying on the reading line while the text slides up (`reading-follows-voice.gif`).
    - A hand scroll left the spoken line at the foot of the page; 6 s later it was back on the reading line.
    - Playback ran past the first window without a jump.
    - The final build (the 50 ms rest check) was played again for 20 s, with the same result.
- **APKs**, signed with the queue's debug key (`d296b24a…`): `app-debug.apk` `0e7f40b6f17622db…` and `app-debug-androidTest.apk` `bb69f037fe94b3ab…`, in `wb-worktrees/.targets/app-1.5.42-apk/`.

**Not checked:**
- The phone.
- TalkBack on the new pages.
- The follow on a short (whole-book) story with long paragraphs.

**Left as it is:** the emulator runs 1.5.42 with the data the test changed: about 3 minutes of narration prepared for the long PDF book and its place moved on. Wiping the app's data before restoring was stopped by a safety check, so the 1.5.35 data was not put back. The backup is `wb-worktrees/.targets/emulator-backup-1.5.35/data.tar` (662 MB, 15,268 files).

## 1.5.41 / code 65 — a book being deleted is never the open one, 2026-11-23

**Branch:** `fix/delete-open-long-book`, on 1.5.40.

**1.5.40 on the phone** (the owner's "Yes, install it"; installed over 1.5.39 with the data kept, `app-debug.apk` `dace7cbb27249411…`):
- On its first start, `resume` finished the leftover delete: `current-book.json` and `books/e16ada25.json` are gone, and no sweep is pending.
- The store went from 482 objects (1,418,340 KB) to 22 (1,310,172 KB). No crash was logged.
- But the home screen still showed `book_not_found: e16ada25-…`. The activity had opened the leftover book at start, before `resume` removed it, and kept the error from reading it. The book itself was no longer shown.

**Changed:**
- `LibraryDeletion.openBookDeleted()`: the open book's id, read as `delete` reads it, has a tombstone.
- `NativeComposition.current()` returns null for such a book, so nothing opens a book being deleted. That covers the start-up after any deletion cut short.
- `ensureCurrentBookSaved` no longer writes a tombstoned book's record back from its open-book file.
- 1.5.40's start-up refresh in `MainActivity.sweepIfPending` is reverted. With `current()` above it is not needed, and `MainActivity` is `develop`'s again.

**Checked here:**
- New `LibraryDeletionTest.aBookBeingDeletedIsNoLongerTheOpenOne`. It did not compile before the change, and passes after.
- `testDebugUnitTest`: **287 tests, 0 failures**. `lintDebug`: 0 errors and 15 warnings, as before.
- **On the emulator** (`emulator-5554`, test data):
  - Its app data was backed up first (15,265 files, 650,375,050 bytes), then 1.5.41 installed over 1.5.35.
  - Its open book `cf819b65`, also a long one (12,645,536-byte open-book file), was given a tombstone by hand, as a delete cut short right after its tombstone would leave it.
  - On start, the home screen showed no open book and no error, at 3 s and at 23 s.
  - `resume` removed `current-book.json` and the record and swept the store (15,187 → 5,778 objects). 35 books stayed listed, and no crash was logged.
  - Then 1.5.35 was reinstalled and the data restored: the same 15,265 file names and 650,375,050 bytes. The backup was removed.
- **APKs**, signed with the queue's debug key (`d296b24a…`): `app-debug.apk` `d95b3187a6be7570…` and `app-debug-androidTest.apk` `696e5bd2c2af399b…`, in `wb-worktrees/.targets/app-1.5.41-apk/`.

**Not checked:** 1.5.41 on the phone. The phone's leftover is already gone, so it would only show that 1.5.41 starts.

## 1.5.40 / code 64 — deleting the open long book removes it from the screen too, 2026-11-23

**Branch:** `fix/delete-open-long-book`, on `develop` 1.5.39. The owner: "there is a bug when we try to delete a non existing book".

**Seen on the phone, 1.5.39 (read only):**
- At 20:07:35 the owner opened their own book `e16ada25` (201 chapters). At 20:07:42 they deleted it, and then the three other books by 20:08:09.
- `books/e16ada25.json` was removed and the Conductor forgot the book. But `current-book.json` (12,613,780 bytes) stayed.
- After the app restarted (20:08:25), the home screen showed the book as "Not ready yet", with `book_not_found: e16ada25-…`. At 20:08:27, `ensureCurrentBookSaved` had copied `current-book.json` back to `books/e16ada25.json`.
- The store kept 482 objects (1.4 GB), with no sweep pending.

**Cause:** `LibraryDeletion.finish` decided whether the book was the open one with `field(current-book.json, "id")`. `field` reads only files up to 1 MiB, and a long book's open-book file is larger (12.6 MB here). So `current-book.json`, `playlist.json` and `preparation.json` stayed. The host tests and the 1.5.33–1.5.35 runs deleted small or archived books, never an open long one. `delete` itself already stopped the preparation through `host.currentBookId()`, which reads the file at any size.

**Changed:**
- `finish` asks `host.currentBookId()` (the app's streaming `JsonReader`) whether the book is the open one.
- `resume` owes a sweep whenever it finishes a book. Before, it swept only if a sweep was still pending, and the earlier sweep had kept what the leftover files named.
- On start, `MainActivity.sweepIfPending` drops the book shown when `resume` finished it. Before, the first screen kept it until the next start.

**Checked here:**
- Two new tests in `LibraryDeletionTest` failed before the change and pass after:
  - `deletingAnOpenLongBookRemovesItsOpenBookFiles`: an open book whose file is over 1 MiB, with a nested `id` before its own.
  - `anOpenLongBookLeftBehindByAnEarlierDeleteIsRemovedOnResume`: the phone's state, with no sweep pending. It first failed on `current-book.json`, then on the missing sweep.
- `testDebugUnitTest`: **286 tests, 0 failures**. `lintDebug`: 0 errors and 15 warnings, as 1.5.39, none in the changed files.
- **APKs**, signed with the queue's debug key (`d296b24a…`): `app-debug.apk` `dace7cbb27249411…` and `app-debug-androidTest.apk` `696e5bd2c2af399b…`, in `wb-worktrees/.targets/app-1.5.40-apk/`. Native libraries: 1.5.39's.

**Not checked:** the phone. Installing 1.5.40 there waits for the owner's go-ahead. On its first start, `resume` should remove `current-book.json` and `books/e16ada25.json`, then sweep, and the home screen should show no open book.

## 1.5.39 / code 63 — voices by gender with Voice 1.1.5, which also stores a passage once, 2026-11-23

**Branch:** `feature/gendered-voices-rebased`, on 1.5.38. The owner's "Yes, combine them": 1.5.38 carried Voice 1.1.3, which still stored every 0.2 s of a passage as its own object, while the phone already runs Voice 1.1.4 (1.5.36, `fix/voice-1.1.4-no-chunks`), which does not.

**Changed:**
- **Voice 1.1.5** `4660917` (whisperbook-voice `feature/gendered-voices-rebased`): 1.1.3's `voice.suggest` by gender (`9eb613c`) replayed on 1.1.4 (`fix/no-chunk-objects` `12d1587`). Only the version lines, the release paragraphs and one test's formatting conflicted. `PRIOR_VERSIONS` stays 1.1.0 to 1.1.2, as on both parents.
- README: the Voice paragraph says what 1.1.4 and 1.1.5 change, as 1.5.36's did for 1.1.4.
- No app code changes since 1.5.38.

**Checked here:**
- **Voice 1.1.5 on the host:** 70 tests pass, 7 ignored. That includes `tests/gender.rs` (5).
  - The ignored storage test (`tests/chapter_storage.rs`, macOS `say`, `CHAPTER_PASSAGES=30`) passes: 30 passages added 150 objects (take, WAV, timing and two preparation artifacts each), and the chunk share is 0.0 of bytes and of objects.
- **The Voice library:** `libwhisperbook_voice.so` `1f8862bba0c7dc91`, built with `scripts/build-native.sh`'s toolchain, NDK and settings. It has the same three exports (`wb_voice_call`, `wb_voice_free`, `wb_voice_release_models`), the same NEEDED libraries (`libdl`, `libm`, `libc`) and the same 16 KiB LOAD alignment as 1.5.36's 1.1.4 (`160cf46324d3adfa`).
  - Rebuilding 1.1.4 here gave `a9a7957e6cf608b5`, not 1.5.36's hash. Rust writes the source path into the library, and this build ran from another folder, so the hashes do not prove the two builds alike. Only the comparison above does.
- `testDebugUnitTest`: **284 tests, 0 failures**. `lintDebug`: 0 errors and 15 warnings, as 1.5.38.
- **APKs**, signed with the queue's debug key (`d296b24a…`, the phone's): `app-debug.apk` `5b5e7fdf1a28f6a1…` and `app-debug-androidTest.apk` `696e5bd2c2af399b…`, frozen in `wb-worktrees/.targets/app-1.5.39-apk/`.

| Library | Built from | SHA-256 prefix |
|---|---|---|
| Conductor | 1.4.7 `ea3bba8` | `1739c95500c74ae3` |
| Cast | 1.6.0 `f901562` | `e47aeb5abe4a3a92` |
| Voice | **1.1.5 `4660917`** | `1f8862bba0c7dc91` |
| Document | 1.5.0 `71a0c46` | `e4e7c41c658139f0` |

**Not checked:** the phone and the emulator. No preparation has run with Voice 1.1.5 on a device, and the voices were not heard.

## 1.5.38 / code 62 — a version-2 artifact the app writes is referenced as version 2; voices by gender measured on the phone, 2026-11-23

**Branch:** `feature/gendered-voices-rebased`, on 1.5.37. This is 1.5.32 (`91bcfdf` on `feature/gendered-voices`) replayed and renumbered on `develop` 1.5.35. The phone run below was made with 1.5.31/1.5.32 on 1.5.30, at the owner's "Yes, run on phone". The checks of this rebuilt build are under "Rebuilt on develop".

**Found on the phone with 1.5.31:** preparation of a newly imported book failed right after `voice.suggest`, with `invalid_artifact: Schema envelope mismatch`.
- `NativeComposition.put` gave every artifact the app writes a version-1 reference. The voice library is version 2 since 1.5.31, so its reference named version 1, and Voice refused it, as it should.
- The host tests did not catch this: the engines' tests and the host chain write their own references.

**Changed:** `putJson` references a JSON artifact under the version it states (`NativeComposition.jsonVersion`). Bytes from a companion are stored under the version their reference names. A unit test covers the version rule.

**Checked here:**
- `testDebugUnitTest`: 272 tests, 0 failures.
- `lintDebug`: 0 errors and the same 8 warnings.
- APKs: `app-debug.apk` `6845eabfc6e68e93…` and `app-debug-androidTest.apk` `05d61af48a36668f…`, in `wb-worktrees/.targets/app-1.5.32-apk/`. They hold the same native libraries as 1.5.31.

**Measured on the phone** (A024, wireless adb, on battery at 87 %, screen woken every 10 s, never unlocked), 16:20–16:35:
- **Before**, read from the phone without changing it: the queue's measured copy of the owner's Amber PDF (`ab1213a8`, 201 chapters, imported and prepared under 1.5.x).
  - Candidates version 1 (25,402); the storyteller is on preset 0.
  - Each of the 20 leads below is on female presets in 30 % to 62 % of their chapters, men and women alike. For example, Random 28 of 73, Corwin 29 of 75, Flora 10 of 25 and Deirdre 13 of 21.
- **The app's data was backed up on the phone first** (7.47 GB, `bak-gender`).
- **A fresh import** of the same PDF, staged in `files/verification` (`ImportAcceptanceTest#measureExplicitlyStagedLargePdf`, 1.5.31): 50 s, 201 chapters, cast profile `en-speaker-ranker-v1-htp`.
  - `cast.reconcile`, with the gender pass, took 3.06 s. The queue measured 3.2 s for 1.5.21's reconcile after an import, without the pass.
  - Candidates version 2: `storyteller_gender` `male`. Of 25,402 candidates, 4,251 are male, 724 female and 20,427 unknown.
  - Every one of the 20 leads has the right gender. Male: Random, Eric, Corwin, Bleys, Julian, Caine, Benedict, Gerard, Brand, Oberon, Merlin, Luke. Female: Flora, Deirdre, Fiona, Llewella, Moire, Dara, Julia, Coral.
- **Two minutes of preparation** (`measurePreparationRateOfExplicitLargeBook`, `prep_minutes` 2):
  - Under 1.5.31 it failed as above.
  - Under 1.5.32 it passed: 8 passages and 18.2 s of audio; `voice.suggest` took 1.25 s.
  - The narrator is preset 5 (Hugo), and the book records voice "5".
  - Each of the 12 male leads is on M presets in every one of their chapters, and each of the 8 female leads on F presets.
  - The four newest render requests use preset 5.
- **Afterwards:**
  - The app's data was put back from the backup: 117,479 files, equal in names and sizes. 1.5.30 was reinstalled from the APK that was installed (`8cafc28acb8f92db…`), and the backup removed. The phone is as before the run: 1.5.30, the owner's current book, and the queue's measured book.
  - At the owner's word ("you can delete the parsed books if we dont need them"), three test copies of the import measurement are archived with the app's own marker: `611af07b`, `69e9157c` and `98cd11e4`. Their files stay, and they can be restored from the shelf.
  - Kept: the queue's measured copy `ab1213a8`, which `prep_rate.sh` uses, and `e09618f7`, an older 36-chapter import under the book's own name.

**Not checked:**
- **Listening:** the voices were not heard.
- **The owner's own book (`e16ada25`):** not touched. It keeps its voices, and the owner's chosen storyteller voice "1".

**Rebuilt on develop** (this build, 1.5.38 on 1.5.35):
- `testDebugUnitTest`: **284 tests, 0 failures**. That is 1.5.35's 279 plus the 5 of `VoiceGendersTest`.
- `lintDebug`: 0 errors and 15 warnings: the 8 of 1.5.30 plus the 7 version checks lint adds when it can reach the network, as in 1.5.33.
- Only `VERIFICATION.md` and the version conflicted. In `NativeComposition`, the gendered `requiredFeatures` and the versioned `put`/`putJson` merged beside Delete's `put` (the touch of a reused object) without conflict.
- **Native libraries** (not in git): 1.5.32's set with the Conductor rebuilt.

| Library | Built from | SHA-256 prefix |
|---|---|---|
| Conductor | 1.4.7 `ea3bba8` (`feature/gendered-voices-rebased`: 1.4.5's change on 1.4.6), with `scripts/build-native.sh`'s toolchain and NDK | `1739c95500c74ae3` |
| Cast | 1.6.0 `f901562`, unchanged from 1.5.32 | `e47aeb5abe4a3a92` |
| Voice | 1.1.3 `9eb613c`, unchanged from 1.5.32 (without 1.1.4's single store of a passage) | `19093657730cc9eb` |
| Document | 1.5.0 `71a0c46`, unchanged | `e4e7c41c658139f0` |

- Conductor 1.4.7 on the host: 320 tests pass, 4 ignored. That is 1.4.6's 318 plus 1.4.5's 2.
- **APKs**, signed with the queue's debug key (`d296b24a…`, `wb-worktrees/.android-user-home`, the same as the phone's): `app-debug.apk` `fac463af62128e2e…` and `app-debug-androidTest.apk` `696e5bd2c2af399b…`, frozen in `wb-worktrees/.targets/app-1.5.38-apk/`.
- **Not checked with this build:** the phone and the emulator. The gender measurements above are 1.5.31/1.5.32's. Delete's are 1.5.33–1.5.35's.
- **Voice:** this build carries Voice 1.1.3, so it saves the 0.2 s chunks again. Voice 1.1.4 (`fix/no-chunk-objects`) is a separate commit on `release/1.1`; joining the two means a Voice with both changes.

## 1.5.37 / code 61 — voices follow the characters' gender and the storyteller's, 2026-11-23

**Branch:** `feature/gendered-voices-rebased`, on `develop` 1.5.35 (Delete, with Conductor 1.4.6). This is 1.5.31 (`74736f6` on `feature/gendered-voices`) replayed and renumbered at the owner's "rebase gendered voices onto develop": 1.5.31 to 1.5.36 are taken. Only the version and this file conflicted. The checks below were made on the 1.5.31 build, on 1.5.30. The rebuilt checks are in 1.5.38.

**Why:** the owner asked whether characters get voices by gender; they did not. `voice.suggest` gave the storyteller the library's first voice, Supertonic preset 0 (a female voice), and the characters the other presets in turn, by candidate id. So the male first-person narrator of *Nine Princes in Amber* was read by a woman, and men and women of the cast got voices of either gender.

**What changed, across four repositories (each on `feature/gendered-voices`, pushed):**
- **whisperbook-contracts** `62dc49e` (on `main` `f39bc90`): `cast.candidate_gender.v1`. cast_candidates version 2 gives each candidate a `gender` (female, male or unknown) and the book a `storyteller_gender`, from the book's text only. voice_library version 2 gives each voice a `gender`. `protocol.md`, "Voices by gender", states the `voice.suggest` rule; `conformance/candidate-gender.json` holds its vectors.
- **whisperbook-cast** 1.6.0 `f901562` (on `develop` 1.5.4): `cast.reconcile` emits version 2 when the request requires the feature. Cues: titles and kin nouns before a name ("Mrs.", "my brother"), appositions ("Flora, his sister,"), and subject pronouns after a name that opens its sentence. Cues are pooled per written name, so a name has one gender in every chapter. Mixed explicit cues give unknown.
- **whisperbook-voice** 1.1.3 `9eb613c` (on `release/1.1` 1.1.2): `voice.suggest` reads the genders.
  - The storyteller gets the first voice of their gender, else preset 0 as before.
  - Women and men take voices of their own gender in turn.
  - Everyone else takes the other voices in turn.
  - With every gender unknown, the output is 1.1.2's byte for byte.
- **whisperbook-conductor** 1.4.5 `1463008` (on `develop` 1.4.4): accepts version 2 of both artifacts, a window book included; it reads no gender.

**Changed in the app:**
- **The voice library is version 2** (`PreparationService`, `VoiceGenders`):
  - Supertonic presets 0–4 are `female` and 5–9 `male`: Supertonic's own F/M labels, which the pitch measured for 1.5.29 confirms (`VoiceNames`).
  - Piper's French voices are `unknown`: their catalog states no gender and none was measured.
  - An Android system voice has a gender only where its name says `#female`/`#male`.
- **Candidates with genders:** the import's `cast.reconcile` requires `cast.candidate_gender.v1` whenever the app's own Cast runs it. A companion's Cast may predate the feature, so an import offloaded to one keeps version-1 candidates and the old voices. Accepting characters later reconciles at the same version as the book's candidates.
- **The storyteller's voice:**
  - The listener's own choice still wins (a requested voice, the narrator's voice in This story, or the book's recorded voice).
  - Without one, the book takes the voice Voice suggests instead of always preset 0, in both the whole-Script and the window path.
  - Per-character voices the listener sets are the Conductor's overrides, as before.
- **Books already prepared keep their voices:** their stored library and assignment are reused. A book imported before this but not yet prepared has version-1 candidates, so it gets the old assignment.

**Checked here:**
- `testDebugUnitTest`: **271 tests, 0 failures** (267 before). The 4 new ones are in `VoiceGendersTest`: preset genders, system voice names, the listener's choice winning over the suggestion, and companion imports keeping version 1.
- `lintDebug`: 0 errors, the same 8 warnings as 1.5.30.
- **Engines, host tests:**
  - Contracts: 3,215 checks (3,139 before).
  - Cast: 132 tests, 2 ignored.
  - Voice: 70 tests, 6 ignored (the speech-model ones).
  - Conductor: 314 tests, 4 ignored.
- **The chain on the host, on a copy of the owner's *Nine Princes in Amber*:** Cast's and Voice's own CLIs, 10 chapters, whole-book import path. The PDF's text was read into the scratchpad only, and nothing of it is in git.
  - **Before:** the storyteller had preset 0 (Claire, female). Random was on female presets in 3 of his 6 chapters, and Flora on male ones in 3 of 4.
  - **After:** the storyteller is `male` and has preset 5 (Hugo).
    - Random, Eric, Corwin, Bleys, Julian, Caine and Benedict are `male` and on M presets in every chapter.
    - Flora, Deirdre and Moire are `female` and on F presets in every chapter.
  - The gender pass adds about 6 ms to a 64 ms reconcile on the host.
- **The same Cast on 87 LitBank excerpts** (`whisperbook-speaker-model/data/litbank`): 3 storytellers are gendered, all male first-person narrators (*King Solomon's Mines*, *Allan Quatermain*, *To Have and to Hold*). No third-person excerpt gets one.
- **The APKs build:** `app-debug.apk` `34d6cd257d360661…` and `app-debug-androidTest.apk` `712365f8da294589…`, frozen in `wb-worktrees/.targets/app-1.5.31-apk/`. Native libraries (not in git), the 1.5.30 set with three replaced:

| Library | Built from | SHA-256 prefix |
|---|---|---|
| Cast | 1.6.0 `f901562`, with `htp` and `gpu` against QAIRT 2.52's headers, as `bench/cast/build_android.sh` builds it | `e47aeb5abe4a3a92` |
| Voice | 1.1.3 `9eb613c` | `19093657730cc9eb` |
| Conductor | 1.4.5 `1463008` | `8f26e154955dc0ae` |
| Document | unchanged, 1.5.0 `71a0c46` | `e4e7c41c658139f0` |

**Not checked:**
- **The phone:** a chapter-start run (`bench/android/queue_ab.sh`) comparing 1.5.30 and 1.5.31 on the Amber book needs the owner's go-ahead.
- **Not heard:** the voices themselves.

**Known limits:**
- **Per-chapter voices:** whole-book mode keeps one candidate per chapter and name, and the app binds each to its own character. So a character's voice can change from chapter to chapter, now always within their gender. That was so before.
- **Setting nouns:** whole-book mode takes some setting nouns for names, and those can get a gender ("Amber", "Shadow").

## 1.5.35 / code 59 — after the delete, the remaining books open and the current book plays, 2026-11-23

**Branch:** `feature/delete-book`, on 1.5.34. The merge queue asked for the space freed, that the owner's remaining books still open, and that the current book still plays.

**Changed:** one opt-in, read-only instrumentation test, `BookDeletionAcceptanceTest#currentBookPlaysSilently` (`play_current_silently`). It:
- loads every saved book as opening it loads it (`savedBook`: its record and its reading view), without making it the open book;
- builds the open book's queue as the app does (`ReaderLibrary.playlist`, `playbackStart`) and verifies each take's audio;
- plays the queue from the saved place for a few seconds in a standalone Media3 player at volume 0. That is the player's own gain, not a device setting. Nothing is heard, nothing is written to the Conductor, and the listening place does not move.

The app's code is 1.5.33's.

**Emulator first** (1.5.35): all 36 books loaded. The open book's one ready passage played to its end, 2.2 s.

**On the phone** (A024, wireless adb, never unlocked, nothing playing, no Whisperbook process running), after the 1.5.34 run:
- Installed `app-debug.apk` `9b094082db7fc92c…` and `app-debug-androidTest.apk` `95bd5e3f1df593eb…` (queue key) over 1.5.34, data kept. Frozen in `wb-worktrees/.targets/app-1.5.35-apk/`.
- **Every remaining book loads:** `e09618f7` (36 chapters), `41f052f4`, `ab1213a8` and `e16ada25` (201 chapters each).
- **The open book `e09618f7` plays:** a queue of 36 ready passages (12.0 MB of audio, every object verified) from its saved place, the first passage at 2,852 ms. It played 3,180 ms with no player error.
- **Storage:** the store is 3.49 GB, the library 3.8 GB. Before the 1.5.34 run they were 7.08 GB and 7.6 GB.
- **The backup is gone:** `files/bak-delete-1534`, left by the 1.5.34 run, was removed at the owner's word ("Yes, remove it"). The phone has 105 GB free, against 102 GB before that run. The 1.5.34 entry's "Left on the phone" line no longer holds.

**Not checked:** the app's own player, `PlaybackService`, was not started, so the place-saving path did not run. Nothing was heard.

## 1.5.34 / code 58 — the three archived Amber copies deleted on the phone, 2026-11-23

**Branch:** `feature/delete-book`, on 1.5.33. The owner's "Yes, run on phone".

**Changed:** one opt-in instrumentation test, `BookDeletionAcceptanceTest#deleteExplicitArchivedBooks`. It runs only with `delete_archived_prefixes`, deletes through the app's own `deleteBook` only books that are archived, one per prefix, never the open one, and checks every other book before and after. The app's code is 1.5.33's.

**On the phone** (A024, wireless adb, on battery at 63 %, never unlocked; nothing was playing and no Whisperbook process ran), 18:00–18:15:
- **Before:** 1.5.30. Seven books: the three archived copies `611af07b`, `69e9157c`, `98cd11e4`; `e09618f7` (open), `ab1213a8`, `e16ada25`, `41f052f4`. 121,870 objects, 7.08 GB in the store; the library 7.6 GB.
- **Backup:** the app's library was copied whole on the phone to `files/bak-delete-1534`: 121,951 files, equal in names and sizes (one digest over the sorted name-and-size lists). Hard links were tried first; Android refuses them in app storage, so that attempt left only empty folders, which were removed.
- **Installed:** `app-debug.apk` `0422f5eac0b54b94…` and `app-debug-androidTest.apk` `e3f9c821e4b9c107…` (queue key), over 1.5.30, data kept. Frozen in `wb-worktrees/.targets/app-1.5.34-apk/`.
- **Run:** `-e delete_archived_prefixes 611af07b,69e9157c,98cd11e4`, 305 s, passed.
  - The three copies are gone: no record, a tombstone each, `book_not_found` from the Conductor.
  - The four other books: the Conductor read each before and after. Every object their records name (followed through JSON) and every object the remaining Conductor rows named before is still there.
  - Sweeps: the first, 171 s, deleted 93,730 objects (3.41 GB) and kept 40,729 marked; the second and third, 34 s and 14 s, deleted 407 and 414 (89 MB and 91 MB). None was put off, none kept for being recent.
  - **After:** 27,323 objects, 3.49 GB in the store; the library 3.8 GB. 1.5.34 installed.
- **What was swept**, from a sample of 316 of the 94,547 deleted objects, read from the backup into the scratchpad and removed after:
  - 264 raw PCM blocks, nearly all 17,640 bytes. Voice's `voice.synthesize` commits each 0.2 s of a passage as its own `audio/pcm` object, announced only in the execution's events, and then writes the whole WAV and the take, which names only the WAV (Voice `release/1.1` `src/lib.rs`, the chunk loop). So each prepared passage was stored twice, and the chunks were never referenced afterwards.
  - 44 `command_receipt` artifacts, the copies `command_bounded` publishes for its reply. The Conductor keeps each receipt in its own table and publishes it again on a replay.
  - 8 unadopted Cast results (segmentation, mentions, attribution).
  - None of the deleted digests appears in `files/verification`.

**Not checked:**
- **Listening:** no book was played after the run.
- **The UI on the phone:** the phone stayed locked; the screens were checked on the emulator (1.5.33).

**Left on the phone:** the backup `files/bak-delete-1534` (7.6 GB), so the run could be undone. Removed later at the owner's word; see 1.5.35.

**Seen, not changed:** Voice's PCM chunks will keep accumulating with every preparation; this delete's sweep only runs after a book is deleted.

## 1.5.33 / code 57 — Delete instead of Archive: a book goes for good and gives its storage back, 2026-11-23

**Branch:** `feature/delete-book`, on `develop` 1.5.30. With Conductor 1.4.6 (`feature/delete-book`, `a27fd50`, on Conductor `develop` 1.4.4). 1.5.31/1.5.32 and Conductor 1.4.5 are `feature/gendered-voices`; this branch has neither.

**Why:** the owner asked for "add delete option instead of archive" after a phone run left three archived test copies of the Amber book. Archive only wrote `books/<id>.archived`; it freed nothing.

**Changed:**
- **Settings → Your library:** each book has **Delete** in place of Archive. A dialog says the book leaves the phone for good, that its space is given back except what another book or a voice still uses, and that it cannot be undone ("Delete for good" / "Keep book"). The row reads "Deleting…" until it is gone.
- **Archived books** (archived before 1.5.33) stay under **Show archived books**, which shows only when one exists. Tap restores as before; each also has Delete. `NativeComposition.archiveBook` stays for the instrumentation tests that use it; nothing in the app calls it.
- **What a delete removes** (`LibraryDeletion`, pure file work, host-tested):
  - the open book's player stops, and its preparation is stopped and awaited (15 s, else the delete is refused and nothing is removed);
  - an import that makes or prepares this book is cancelled and awaited;
  - a tombstone `books/<id>.deleted` is written first, then the Conductor forgets the book (`forget_book`), then the files go: `current-book.json`, `playlist.json`, `preparation.json` (open book), `paused-preparation.json`, `sessions/<id>.json`, `pending-import.json`, the `imports/<attempt>/` folders whose `status.json` or `request.json` names the book (and `requested-import.json`/`active-import.json` if they name one of those), `books/<id>.archived` and, last, `books/<id>.json`. A delete cut short is finished on the next start. `persist` refuses to write a tombstoned book again, and the library never lists one.
- **The store sweep** (mark and sweep of `store/objects`):
  - Marks: every lone run of 64 lowercase hex characters in every JSON file under `library/` except the objects (other books' records, archived ones included, the open book, preparation, playlist, sessions, imports, model selection, store profiles); in the companion's job cache (`no_backup/companion`, read raw); every digest the Conductor's remaining rows name (`referenced_digests`); every file of every model catalog, installed or not. Marks are followed through every marked object that is JSON.
  - Deleted: only files in `store/objects` named by a digest, unmarked, and older than 15 minutes. `NativeComposition.put` now touches an object it reuses, so the grace period covers reuse too.
  - Not while a preparation, an import or a model setup runs, or was asked for in the last two minutes: the sweep is then put off (`sweep-pending`) and runs at the next start of the app or visit to Settings. Workers are checked again, under the library lock, every 256 deletions. One deletion or sweep runs at a time in a process.
- **Conductor 1.4.6** (`libwhisperbook_conductor.so` `a7d7073236a0b196`, built here from `a27fd50` with the toolchain and NDK of `scripts/build-native.sh`; 16 KB LOAD alignment, the same two exported symbols): `forget_book` and `referenced_digests`, advertised as `conductor.forget_book.v1`. The app checks the token before either call. Document, Cast and Voice are the 1.5.30 APK's, byte for byte.
- **README:** the storage paragraph describes Delete and the sweep; "no automatic eviction or destructive garbage collection" is gone.

**Checked here:**
- `testDebugUnitTest`: **279 tests, 0 failures** (267 on `develop`). New: `LibraryDeletionTest` (10) and `LibraryRowsTest` (2):
  - deleting one of two copies of the same book keeps every object the other plays from (its record and its Conductor rows, followed through JSON), and frees exactly what only the first used;
  - model objects survive: a catalog's file, an asset a store profile names and what that asset names; a partial download is untouched; an object nothing names within the grace period stays;
  - deleting the open book stops its preparation before anything is removed and before the Conductor forgets it; a preparation that does not stop leaves the book whole;
  - the deleted book's id is gone from the (fake) Conductor; the real Conductor's side is `whisperbook-conductor` `tests/forget_book.rs`;
  - while another worker runs, the book is deleted and the sweep waits; a delete cut short is finished on resume; the import that makes the book is stopped and its files go; an object the companion cache names survives; the digest scan's rule.
- `lintDebug`: 0 errors. The 8 warnings of 1.5.30, plus 7 version checks (`GradleDependency` ×5, `NewerVersionAvailable`, `AndroidGradlePluginVersion`) that lint reports only when it can reach the network; Gradle ran online because its offline cache lacked `kotlin-stdlib` 2.0.21.
- **APKs**, signed with the queue's debug key (`d296b24a…`, `wb-worktrees/.android-user-home`, the same as 1.5.30's): `app-debug.apk` `46f5d4d06a531949…`, `app-debug-androidTest.apk` `632bcd352cad0fc7…`, in `wb-worktrees/.targets/app-1.5.33-apk/`.
- **Emulator** (Pixel_10_API_37, headless; the phone was not used):
  - `PreviewActivity` screens `settings`, `settings-archived`, `settings-archived-shown` (top and scrolled) and `settings-delete`, looked at: no switch without an archived book; the switch with one; archived rows "Archived · tap to restore" with Delete; a "Deleting…" row without an action; the dialog's text and two buttons. Screenshots in `wb-worktrees/.targets/app-1.5.33-screens/`.
  - `BookDeletionAcceptanceTest` (new), real Conductor 1.4.6, Document and structural Cast, no speech, on the emulator's own library (36 test books, 15,187 objects, backed up first): two imports of the same text share their reading; the first is deleted. It is then `book_not_found` to the Conductor and gone from the library; the second's head reads back byte for byte the same; every object the second, every other book and every remaining Conductor row named is still there; installed model objects are still there; **all 37 other books the Conductor could read before, it still reads**. The sweep deleted 7,888 objects nothing named (89 MB, left by earlier test runs) and kept 8,547 marked ones. A third, different book was then deleted: the 8 objects only it named were swept. Passed three times (17–18 s), the last with the APKs above. The emulator's library was put back from its backup afterwards (15,187 objects, 36 books), and the backup removed.

**Not checked:**
- **The phone:** nothing was installed or run there. The first delete on the phone also sweeps every object nothing names, as the emulator's first sweep did (there, 89 MB of 600 MB); a backup of the app's data before that first delete, as for the gender run, is the owner's call.
- **Deleting the open book while it prepares,** on a device: covered by the host tests only.
- **Listening** to the other copy after a delete: its head, objects and readability were checked, not its playback.

**Known limits:**
- A worker that starts between the sweep's last check and a deletion could rely on an old object nothing named yet; the window is one batch of at most 256 unlinks, under the library lock that `beginImportAttempt` takes.
- Exact copies share everything except their Conductor rows and records, so deleting one of two exact copies frees little; the space comes back when the last copy goes.

## 1.5.30 / code 54 — the drawn cover no longer splits a word, and its title stays clear of the ribbon, 2026-11-23

**Branch:** `ui/settings-and-preparation`, on 1.5.29.

**Why:** on the phone with 1.5.29, the owner's current book showed "Chronicl / es of Amber, The - Roger Z…" on its cover. The title was set at a fixed 17 dp in 76 dp, so a word longer than the line was split, and the first line ran under the ribbon. The owner said "Yes, fix it".

**Changed (`BookCover`, `CoverTitle` in `Components.kt`):**
- The title is set at the largest size from 17 dp down to 11 dp where its longest word fits a line and the whole title fits five lines. Both are measured with `rememberTextMeasurer`. Below 11 dp, the end is cut with an ellipsis, as before.
- With a ribbon, the title's area starts below it. A short title such as "The Long Road" keeps 17 dp and sits a little lower.

**Checked here:**
- `testDebugUnitTest`: 267 tests, 0 failures (2 new for `CoverTitle`).
- `lintDebug`: 0 errors, the same 8 warnings.
- The APKs build: `app-debug.apk` `8cafc28acb8f92db…`, with the same native libraries as 1.5.29.
- **Seen:** on the emulator through the preview's new `home-long-title` and `home`. Then on the phone, installed over 1.5.29 with the owner's data: the cover reads "Chronicles / of Amber, / The - Roger / Zelazny", below the ribbon. No crash was logged.

## 1.5.29 / code 53 — Settings always in reach and split in two, preparation shown as a card, voices named, 2026-11-23

**Branch:** `ui/settings-and-preparation`, on `develop` 1.5.27. It skips 1.5.28 / code 52, the merge queue's P7 build, which is not merged. These are the owner's remarks after looking at 1.5.27 on the phone. They kept the ported 1.2.7 UI (D2) and asked for this:

1. **"When we have multiple books settings is hidden … and we should split global settings / current book settings."**
   - The shelf's foot held "Add a story · Settings", so a long shelf pushed Settings out of sight.
   - Settings is now a button at the top of "Your stories", beside the greeting (`SettingsButton`). "Add a story" sits at the head of the shelf; it stays at the foot only when there is no shelf.
   - Settings has two tabs (`SettingsTabs`): **This story** (the story's own page, `BookScreen`) and **App** (`SettingsScreen`).
     - The tabs appear only while a story is open.
     - Switching tabs swaps the top screen (`Nav.switchTo`), so back still leads where the listener came from: the shelf or the reading page.
     - When the story closes, its page still falls back to the shelf, as before.
2. **"For preparation we are only putting text so the user doesn't know … widgets to catch their attention, and don't use the same font and accent on everything."**
   - **`WorkCard`** replaces `CountLine` on the shelf (current story and a story arriving) and on This story.
     - It is tinted toward a new work hue.
     - A ring fills as chapters or pages are done, with the count in figures inside it: "4/8"; a share for pages or past 99.
     - Beside the ring: a pulsing "GETTING READY", the step in the preparation's own words, and the time left.
     - Without a count, the ring turns slowly.
     - With the system's animations off, nothing moves.
   - **Colour:** a cool work hue (`Palette.work`, `workTrack`, `workTint`, day and night) apart from the amber `accent` of the place in the book. Contrast is tested: text at least 4.5:1, and the ring against its track at least 3:1.
   - **Type:** two families (`Type.Family` and `Type.Ui`).
     - The serif stays for the book: its text, titles, chapters and people.
     - The interface moves to the platform sans: labels, buttons, links, states and figures, with tabular digits.
     - New roles: `Eyebrow`, `Tab`, `Stage`, `Figure`, `FigureCompact` and `FigureNote`.
3. **"Give the voice models proper names and descriptions."**
   - Supertonic's ten presets are shown as Claire, Maya, Elise, Lucie, Nora, Hugo, Adrian, Simon, Marc and Leon (`VoiceNames`). Each comes with what was measured: "Female voice · mid pitch · even pace".
   - Piper's voices keep their own names, without "Piper". Books keep their recorded labels; the name is given when a voice is shown, so older books get it too.
   - **The descriptions are measured, not written by ear.** Takes of the owner's English book were read from the phone's store, read-only: 1 to 6 takes per preset, 4 s each. For each take: the median pitch of the voiced frames, by autocorrelation, and characters per second.
     - Presets 0–4 measured 172–219 Hz, and 5–9 measured 93–124 Hz. This agrees with Supertonic's F and M labels.
     - Presets 3 and 7 had only two and one short takes, so no pace is claimed for them.
     - The table is in `VoiceNames.kt`. The copied audio was deleted after measuring.

**Measured along the way, not changed here (the owner's third question):** no voice is chosen by gender.
- Voice's `voice.suggest` (identical on `release/1.1`) gives the storyteller the first voice, preset 0, measured as a female voice at 190 Hz. It gives the characters presets 1 to 9 in turn, by candidate id.
- Cast's candidates carry no gender. So a first-person male narrator, as in *Nine Princes in Amber*, gets a female voice unless the listener changes it.
- Fixing that spans Cast, Voice and the contracts, so it is proposed as its own piece of work.

**Checked here:**
- `testDebugUnitTest`: **265 tests, 0 failures** (250 before).
  - New: 6 in `VoiceNamesTest`; 6 in `SettingsAndWorkTest` (tabs keep the way back, the ring's figures and sizes); 2 contrast checks in `ThemeContrastTest`, with 5 new pairs.
- `lintDebug`: 0 errors and 8 warnings, the same 8 as before. My first build added a locale read inside a composable and an unused string; both were fixed.
- `assembleDebug` and `assembleDebugAndroidTest` build. `app-debug.apk` is `6961ac8ef87f9b98…`. It holds Voice `b794413044fe3a84…`, Cast `31e5111e864ec780…`, Conductor `ac77abe469af103f…` and Document `e4e7c41c658139f0…`, as 1.5.27 does.
- **Seen on the emulator** (Pixel 10, API 37), through the debug `PreviewActivity`, by day and by night. Screens: `home-many` (a shelf of eight), `home-preparing`, `arriving`, `book`, `settings`, `settings-nostory` and `voices`.
  - That review fixed three things: "11/36" overflowed the ring (now a smaller size past four characters); "This story" was said twice on the story's page; and the line under the step repeated the ring's count (it now gives the time left).

**Not checked:** the phone, and the screens with a real book. The emulator shows the preview's authored samples only.

## 1.5.27 / code 51 — once the import has ended, the warm-ups still running get normal priority, 2026-11-23

**Branch:** `perf/warm-ups-on-demand`, on 1.5.26. The merge queue's P5, continued.

**1.5.26 on the phone,** recorded here as promised (2026-11-23, screen woken, on battery, each run from 31 °C; 1.5.25 and 1.5.26 each started from the same copy of the app's data; `whisperbook-speaker-model` `docs/merge-queue.md`):

| Seconds from the import's start to the first take | 1.5.25 | 1.5.26 |
|---|---|---|
| Chapter 14, new characters | 52.2 | 49.3 |
| Chapter 15, new characters | 69.7 | 67.3 |
| Chapter 18, no new character | 41.0 | 35.2 |
| — from the import's end | 23.7 | **20.7** |

- **It passes the queue's mark:** quicker with no new character, and no slower with new characters. `develop` was fast-forwarded to it.
- **Less than expected at chapter 18:** the worker went on 0.3 s after the import instead of 8.8 s, but gained only 3.0 s.
  - The closure warm-up took 23.7 s at background priority and ended 9 s after the import.
  - The worker's first check after its plan, the next part's grants, waited 6.0 s for it through `GrantDiscovery`'s lock.

**Changed:**
- **`WarmUps.hurry()`:** gives the threads of the warm-ups still running their normal priority back, for the rest of each task.
  - `start` records each task's thread while it runs.
  - Raising goes through `android.os.Process.setThreadPriority(tid, THREAD_PRIORITY_DEFAULT)`. `atBackgroundPriority` gives the thread back its own priority when the task ends.
- **`PreparationService`** calls it once the chapter is attributed. The import no longer needs the cores, so they are not kept from it any more.

**Checked here:** `testDebugUnitTest` **250 tests, 0 failures**. The 2 new ones in `WarmUpsTest` did not compile before `hurry` existed. `lintDebug` 0 errors, the same 15 warnings as 1.5.26, none in the files this changes. The APKs build: 1.5.27, code 51, Voice `b794413044fe3a84…`.

**Not checked:** the phone. The next run compares it with 1.5.26 at chapter 18, from the copy of the app's data the phone keeps from before it.

## 1.5.26 / code 50 — the worker waits for the warm-ups only before it accepts new characters, 2026-11-23

**Branch:** `perf/warm-ups-on-demand`, from `develop` at 1.5.25. The merge queue's P5 (`whisperbook-speaker-model`, `docs/merge-queue.md`; the owner: "Yes, do P5").

**Why:** on the phone (1.5.21, `docs/phase-4.md`, step 5), each of the two warm-ups started beside a chapter's import took about 20 s at background priority, against the import's 15 s, and the worker waited for both. With new characters, the start was 3.8 s quicker than 1.5.20's. With none, it was 8.1 s slower: 7.2 s of it went on waiting for work that chapter did not need.

**Changed:**
- **`WarmUps`** (new): starts the closure check and Cast's warm-up side by side in the service's scope, so they outlive the wait for the import and the run that started them.
  - It starts no second set while the last one still runs.
  - A failing warm-up ends alone.
  - `await()` waits for those still running.
- **`PreparationService`:**
  - Once the chapter is attributed, the worker goes on at once.
  - It calls `warmUps.await()` only before `acceptCharacterProposals`, the step that reads what both warm, and logs how long it waited.
  - A check the worker makes in the meantime still waits for the warm one, through `GrantDiscovery.discover`'s lock (already `@Synchronized`), and then finds its caches warm.

**Not changed:**
- The two warm-ups themselves, their priority, Cast, and the native calls.
- The other half of P5, the app and Cast both checking the same files: each verifies the bytes it reads itself. Removing one means trusting the other's check, a contract decision for the owner.

**Checked here** (development machine, `scripts/build-android.sh`):
- `testDebugUnitTest`: **248 tests, 0 failures**. The 5 new ones are in `WarmUpsTest`; they failed to compile before `WarmUps` existed.
- `lintDebug`: 0 errors and 15 warnings, none in the files this changes. They are dependency versions, the manifest, `CompanionClient`, `ModelPacks` and `NativeComposition`. This count includes `GradleDependency` and `NewerVersionAvailable`.
- The debug and test APKs build. The APK's Voice library is 1.1.2, `b794413044fe3a84…`.

**Not checked:** the phone. P5's runs there compare this build with 1.5.25 at the same chapters, from the same copy of the app's data.

## 1.5.25 / code 49 — Voice back to 1.1.2, after the phone's A/B of 1.5.21, 1.5.22 and 1.5.23, 2026-11-23

**Branch:** `develop`. 1.5.24 with the Voice library of 1.5.22.

**Measured on the phone** (merge queue P2/P3, `whisperbook-speaker-model` `docs/merge-queue.md`; screen woken, charging at 100 %, 15 min each, every build started from the same copy of the app's data):

| Build (Voice) | From 31 °C, newest first | Forward order, from 27.7 / 33.9 / 33.9 °C | `voice.prepare` + `voice.synthesize` + `voice.timing` per take |
|---|---|---|---|
| 1.5.21 (1.1.1 `2098948`) | 1.38 s of audio per second, 334 takes | 1.54, 379 | 0.15 + 1.48 + 0.085 s |
| 1.5.22 (1.1.2 `1db4f74`) | 1.40, 337 takes | 1.26, 296 | 0.15 + 1.47 + 0.084 s |
| 1.5.23 (1.2.0 `80e15b2`) | 1.21, 275 takes | 1.10, 248 | 0.57 + 1.96 + 0.022 s |

- Every utterance two builds both recorded has byte-identical audio (334 of 334, 275 of 275, 296 of 296, 248 of 248).
- No take was flagged or recorded again: each build made one `voice.synthesize` call per recording.
- The forward order ran 1.5.21 first on a cool phone, so its speed is not comparable. From the same start, 1.1.2 is as fast as 1.1.1, and 1.2.0 is 12 % slower in both orders, from its own calls.
- `:preparation`'s peak is 1.66 to 1.71 GB, with thermal status at most 1. At its first plateau, 1.1.2 holds 861 MB against 871 MB for 1.1.1, so the 320 MB saving claimed on the host does not show on the phone.

**Changed:** the Voice library is 1.1.2 again, sha256 `b794413044fe3a84…`, the same file as 1.5.22's. No app code changes.

**Checked here:** `testDebugUnitTest` 243 tests, 0 failures; the debug and test APKs build; the APK's Voice library is `b794413044fe3a84…`.

**Not checked:** 1.5.25 itself on the phone. Its 15 min against 1.5.22 is P4's run for regressions.

## 1.5.24 / code 48 — a story's own page, and long steps say how far they are, ported from 1.2.7, 2026-11-23

**Branch:** `port/book-settings-progress`, from `develop` at 1.5.23. It ports `7a44245` (1.2.7 / code 18 on `handoff/book-settings-progress`, written on 1.2.5 and never merged). That commit's own entry is not carried here: it records a 1.2.5-based build, and its number collides with 1.3.0 / code 18. It stays on its branch.

**Came over:**
- **This story** (`ui/BookScreen.kt`): the open book's narration, chapters read aloud, changes, cleanup review, people and long-book parts, reached from the reading page beside Contents and People. Settings keeps the models, the companion and the library. The section moved unchanged; develop had not touched it.
- **The reader's count:** "Chapter 4 of 8 · about forty-five minutes left" over a thin line on the arriving story, the open story on the shelf, the player and This story (`ui/Progress.kt`, `CountLine`). The time left appears once one unit has finished and twenty seconds have passed, measured from where the count began.
- **Opening another story while one is getting ready** says so on the next page; the stopped story's preparation starts again by itself when it is opened again (`MainActivity.openLibraryBook`, `paused-preparation.json`). Opening the story already open, from the library list, only shows it again.

**Adapted to develop:**
- **The import** already wrote "chapter i of N" and pages (1.5.0). It now also writes when the count began (`count_started_at`, `count_started_done`) in `NativeComposition.reportDocumentImport`. Its `count_done` keeps develop's meaning, the chapter being worked on, from one; `StateReader` reads it so.
- **Preparation** counts as develop's notice does: the chapter among the chosen chapters of a long book, else the whole book, with the share of a long chapter already planned. 1.2.7 counted every chapter of the book, which would give "chapter 57 of 201" and hours left for a one-hour listening session.
  - `PreparationService.status` and `ChapterPipeline.report` write it in new fields (`count_index`, `count_total`, `count_within`, `count_started_*`), from the notice's own place.
  - A step that names no chapter keeps the last one (`PreparationCount`). The chapter step of the import passes the place `ImportService` already computed for its notice.
  - `chapter_index` and `chapter_count` keep develop's meaning, the chapter in the whole book, which Contents reads. 1.2.7's change to carry them over was not taken.

**Dropped, and why:**
- **1.2.7's notices** (`WorkNotification`, its step and bar in both workers): 1.5.0 already does this, paced to one update a second and opening the book on a tap. Develop's are kept as they are.
- **"1 passage ready":** develop already says it (`WorkProgress.passagesReady`).
- **1.2.7's `ChapterPipeline.chapterPlace`:** it counted the whole book. `ChapterPipeline.attemptNext` names no place, so it adds no Conductor read at a chapter boundary.

**Unchanged:** native calls, the Conductor, Cast and Voice payloads, retries, heat pacing, the warm-ups and the workers' timing. The workers' only new work is one read of the small `preparation.json` before each status they write.

**Checked here** (development machine, Gradle offline, `scripts/build-android.sh --offline`):
- `testDebugUnitTest`: **243 tests, 0 failures** (231 for 1.5.23). The 12 new ones are 1.2.7's 7 in `ScreenModelsTest` (count, time left, the new screen's place), 1 for a long chapter's share of the line, and 4 in `PreparationCountTest`. The 5 written here were not seen failing first.
- `lintDebug`: 0 errors, 8 warnings, as before. `assembleDebug` and `assembleDebugAndroidTest` build.
- `scripts/format-kotlin.sh --dry-run` (ktfmt has no other check mode): 96 of 130 files would change, develop's own included. The new files are clean.

**Not checked:** the phone, an emulator, the screens themselves and the instrumentation tests.
- On the phone: the reading page's three links at a narrow width; This story; the player and the shelf while a long book gets ready; the arriving story during a long import.
- Also there: leaving a story that is getting ready for another, then coming back to it.

## 1.5.23 / code 47 — Voice 1.2.0, Voice's main line, 2026-11-23

**Branch:** `develop`. A candidate beside 1.5.22: the merge queue's P3 decides between them on the phone (`whisperbook-speaker-model`, `docs/merge-queue.md`).

**Changed:**
- **The Voice library is 1.2.0,** `80e15b2` on `fix/main-verify-memory-1.2.0` (whisperbook-voice, pushed): Voice's `main` plus three commits that read one block of the reading book instead of all of it. Built like 1.5.22's: sha256 `375e518a0e0afd4a…`. Same three exports, NEEDED libraries and 16 KiB alignment.
- **What differs from the 1.1.x line the app has shipped** (Voice's commits, read, not measured here):
  - 1.2.0 runs profiles pinned 1.1.0 or 1.1.1 as its own, so the app's books need no pin change.
  - Its reading policy `enfr-reading-v1` is byte for byte unchanged; v2 is opt-in, and the app does not ask for it.
  - Its per-take duration screen is tighter: a take is flagged above 7 characters per second plus one second, or below 28, and short lines are no longer exempt. More takes may be flagged, and the host retries them as before.
  - It verifies only the references an operation reads, never the whole closure.
- No app code changes.

**Checked here:** the app's unit tests pass; the debug and test APKs build, and the APK's Voice library is `375e518a0e0afd4a…`.

**Not checked:** the phone, and whether the tighter screen changes which takes are kept. That is P3.

## 1.5.22 / code 46 — Voice 1.1.2: a reading book's blocks are read from its bytes, 2026-11-23

**Branch:** `develop`, not `main`. `main` is 1.5.20 (`whisperbook-speaker-model`, `docs/merge-queue.md`, P1).

**Owner:** "Keep 1.1.2", as reported by the voice-timing session (not seen by the merge-queue session), and "merge after every pass" for the merge queue's P2.

**1.5.21 on the phone,** recorded here as promised (2026-11-23, screen off, charging; `whisperbook-speaker-model` `docs/phase-4.md`):
- Both chapter-start tests pass. Cast's reconciliation after the import takes 3.2 s instead of 15.6 s.
- From the import's start to the first recording: 49.9 s for a chapter with new characters (53.7 s with 1.5.20), and 36.6 s for one without (28.5 s). The worker waits for both warm-ups, about 20 s each at background priority, while the import takes 15–16 s.

**Changed:**
- **The Voice library is 1.1.2,** `1db4f74` on `fix/one-block-read-1.1.2` (whisperbook-voice, pushed). It is built with the app's toolchain and `scripts/build-native.sh`'s settings, offline: sha256 `b794413044fe3a84…`.
  - It replaces `2098948` (1.1.1, `baba17a868c293b1…`). The same build of `2098948` gives that library's bytes again, so the toolchain reproduces it.
  - It has the same three exports, the same NEEDED libraries and the same 16 KiB LOAD alignment.
  - Profiles pinned 1.1.0 or 1.1.1 run as 1.1.2, so books the app made keep working with no pin change (Voice's release notes).
- No app code changes.

**Checked on the host by Voice (its release notes, not rerun here):** render requests and audio byte-identical to `91c9036` for books of 1, 7 and 3,000 blocks. The first settled `voice.prepare` uses 2.11 MB instead of 10.05 MB above the start on a 2.9 MB closure.

**Checked here:** the app's unit tests pass; the debug and test APKs build, and the APK's Voice library is `b794413044fe3a84…`.

**Not checked:** the phone. That is the merge queue's P2.

## 1.5.21 / code 45 — Cast 1.5.4: Cast is warmed for the chapter's reconciliation while the import runs, 2026-11-22

**Owner:** "Yes, build it", for step 5's fourth part in `whisperbook-speaker-model` (`docs/phase-4.md`).
- That covers Cast 1.5.4 on 1.5.3, which brings 1.5.3's two-second rule into the app.
- It also covers a warm-up that reads what its named roots lead to without a grant list.

**Why (measured on the phone, 1.5.20, chapter 11):**
- From the import's end to the first recording took 39.0 s. The largest step was the first `cast.reconcile` in the process, 15.6 s.
- A warm one took 4.2–4.9 s with 1.5.14. Cast keeps its verified files and the decoded reading book per process (read, Cast `src/store.rs`, `src/inputs.rs`).

**1.5.20 on the phone,** recorded here as promised:
- **Chapter 10:** the closure check ran beside the import, 441 files in 14.2 s, and finished 0.6 s before it (14.8 s). The chapter brought no new character. From the import's end to the first recording: 13.7 s.
- **Chapter 11:** that check after the import took 15 ms instead of 11.1 s (chapter 9, 1.5.18). From the import's end to the first recording: 39.0 s, against 55.6 s.

**Changed:**
- **The Cast library is 1.5.4,** `aa1a384` on `fix/settled-files` (whisperbook-cast, pushed to its private remote). It is built with the NPU and GPU paths by `whisperbook-speaker-model`'s `bench/cast/build_android.sh`: sha256 `31e5111e864ec780…`.
  - It has the same exports and NEEDED libraries as 1.5.2's `cd2653ef…`, plus `wb_cast_warm`.
  - It includes 1.5.3's two-second rule.
- **`bridge.cpp`** has a JNI `warm(module, path, request)` that resolves `wb_<module>_warm`. A library without it answers `unsupported`.
- **`NativeComposition`:**
  - `warmCastReconcile(bookId)` sends Cast the payload that `acceptCharacterProposals` will send, built by one shared `reconcilePayload`: the book's mention sets and the accepted cast.
  - It writes nothing; the cast snapshot is taken from the head, never written.
- **`PreparationService`,** while it waits for the import:
  - It runs that warm-up beside 1.5.20's closure check.
  - Both run at background thread priority. At normal priority, on the 4-core emulator, they made the import itself 7–9 s slower.
  - The worker goes on once both have ended. A failure is logged, not raised.

**Checked:**
- **Cast 1.5.4:** 112 host tests pass (1 ignored), including 5 new ones.
  - A warmed process reads the reading book once across the warm-up and the reconciliation. A placeholder warm-up that read nothing failed this test.
  - The warm-up writes nothing; a warm-up context refuses to write.
  - The reconciliation after it still needs every grant.
  - Only `cast.reconcile` can be warmed, and a missing input is an error.
  - The C function answers in JSON, and null only for null arguments.
- **A test fixed in Cast 1.5.4:** the 36-chapter attribution test now waits for its files to settle. At 1.5.3 it failed in 2 of 8 runs. clippy is clean.
- **`CastWarmAcceptanceTest`,** a new device test through the real library:
  - The warm-up answers `ok` and writes no object into the store.
  - The acceptance after it reconciles once and binds every character.
  - Built with the old Cast library, it fails: `unsupported`, "This processor library has no warm-up".
- **Totals:** `testDebugUnitTest` 231 tests, 0 failures. `lintDebug` 0 errors, 8 warnings, as before.
  - 25 device tests pass on `emulator-5554`, including `CharacterBatchAcceptanceTest`, `ScriptWindowAcceptanceTest` and `WindowPlanningInputsAcceptanceTest`.
- **`ChapterHandoverAcceptanceTest` on the emulator,** from the snapshot `pre-step3` (chapter 5), alternating 1.5.20 and 1.5.21 with background priority, two runs each:

| Emulator, 4 cores | 1.5.20 | 1.5.21 |
|---|---|---|
| Cast warmed during the import | — | 201 mention sets, 8.3 and 9.2 s |
| The import | 5.4 and 4.7 s | 7.8 and 9.2 s |
| `cast.reconcile` after the import | 3,652 and 3,499 ms | 1,036 and 1,064 ms |
| From the import's start to the first recording | 45.5 and 44.5 s | 44.4 and 44.8 s |

- **On the emulator, the two even out.** The reconciliation gains about 2.5 s; the import loses about 3.4 s on 4 cores. The emulator's cold reconciliation is 3.5 s, against 15.6 s on the phone.
- **Raw files:** `whisperbook-speaker-model` `work/phase4/chapter-start-emu-1.5.2*-r*/`.

**Not run here:** the phone, which decides it; a release build.

## 1.5.20 / code 44 — the waiting worker checks the chapter's character files while the import runs, 2026-11-22

**Owner:** "Yes, start it", for "do the new worker's cold work while the import runs" in `whisperbook-speaker-model` (`docs/phase-4.md`).

**Why (measured, 1.5.18 on the phone, chapter 9):**
- From the import's end to the first recording took 55.6 s.
- The first step after the import was the closure check of the book's character candidates and accepted cast. That is the first `acceptCharacterProposals` grant discovery: 11.1 s, cold in this process. A warm one takes about 0.56 s.
- The worker had sat idle for the import's 14.3 s just before.
- Voice loading is not a separate cost: the first `voice.prepare` took 1.4 s in both 1.5.14 and 1.5.18.

**Changed:**
- **While `awaitChapter` waits,** the worker runs `composition.closure` on an IO thread over `ChapterHandover.warmRoots`: the book's candidates and, once a cast is accepted, its snapshot.
- **Why that warms the next check:** the verified-object hashes (`VerifiedObjects.process`) and the parsed references (`GrantDiscovery`) are per process. The import adds only the new chapter's files, so the check after it finds the rest known.
- **Its result is only warm caches.**
  - A failure is logged, not raised: the acceptance's own check reports it.
  - It is logged as "Checked N files for the chapter's characters in M ms, while it was attributed".
- **The import, the acceptance and everything after are unchanged.**

**Checked:**
- **`ChapterHandoverTest`,** 2 new unit tests: the candidates and the accepted cast are checked; with no accepted cast, only the candidates.
- **Totals:** `testDebugUnitTest` 231 tests, 0 failures. `lintDebug` 0 errors, 8 warnings, as before.
- **On `emulator-5554`, `ChapterHandoverAcceptanceTest`, the same chapter (5) from the snapshot `pre-step3` in both runs:**

| | 1.5.19 | 1.5.20 |
|---|---|---|
| Checked during the import | — | 411 files, 2,060 ms |
| The first closure check after the import | 1,604 ms | 6 ms |
| `cast.reconcile` | 2,946 ms | 2,862 ms |
| Import end to the first recording | 34.5 s | 33.1 s |
| The first take | 143,533 frames | 143,533 frames |

- **Raw files:** `whisperbook-speaker-model` `work/phase4/chapter-start-emu-1.5.19/` and `chapter-start-emu-1.5.20/`.

**Not run here:** the phone, where that check took 11.1 s; a release build.

## 1.5.19 / code 43 — the chapter-start test waits for the first recording; 1.5.16–1.5.18 measured on the phone, 2026-11-22

**Owner:** "Charged, unplugged now", after "Tell me when the phone is charged and unplugged, and I'll run 1.5.16, then 1.5.18".

**Changed (test only; the app's code is 1.5.18's):** `ChapterHandoverAcceptanceTest`.
- **It read the book while the worker wrote it.** Its page-by-page read could see the book change between two pages, and threw `WindowReader.RevisionChanged`: on the phone, 79 s into its first run. The read is now tried again on the next turn.
- **It ended too soon.** It stopped once the chapter's coverage was above 0, which was reached on chapter 8 with no recording at all. It now ends once the chapter's first included passage has its take: what a listener waits for at the boundary.

**Measured on the phone** (Nothing Phone (3), unplugged, screen off; raw files in `whisperbook-speaker-model` `work/phase4/`, each with `notes.txt`):
- **1.5.16, pacing alone (the kept APKs), chapter 6, 26.2 °C skin at the start:**
  - The chapter was finished after 9.4 minutes. The power button was pressed at 8.1 minutes, ending the screen-off part.
  - Thermal status 1 at most; skin 40.9 °C at most. 15 rests, 31 s in all.
  - 1.93 s of audio per second of preparation. Too short to judge the heat.
- **1.5.18, 15 minutes on chapter 7, 31.1 °C skin at the start:**
  - **Thermal status 1 at most in all 84 samples, every 10 s;** skin 42.7 °C at most. 1.5.15 on chapter 6 reached status 2 in 11 of 96 samples, and 44.1 °C.
  - **Speed:** 1.37 s of audio per second of preparation (1,170.9 s of audio over 852 s), 1.40 from the first take on. 1.5.15 gave 1.78.
  - **Pacing:** 47 rests (108 s) and 5 long stops of 20–30 s (130 s), 28% of the time. The long stops came from the 10-second forecast reaching the moderate headroom, at a 41.5–42.3 °C skin, not from the status.
  - Peak 1.94 GB; at least 7.72 GB available.
- **1.5.18 at a chapter start, `ChapterHandoverAcceptanceTest`:**
  - **The process stays,** three times out of three (chapters 7, 8 and 9): it went on 0.3–1.1 s after the import exited.
  - **From the import's end to the first recording, chapter 9:** 55.6 s.
    - In that time: the closure check 11.1 s, one `cast.reconcile` 15.0 s, the acceptances and voices about 14 s, then the plan and the first passage.
  - **1.5.14 at chapter 6, the old path:** about 102 s, with five reconciliation rounds of about 15 s each after the first.
  - **Where the gain comes from:** the 46 s saved come from 1.5.17's single reconciliation. Keeping the process (1.5.18) shows no gain at a run's start: the first process had loaded nothing before the handover, so the closure check and the first reconciliation are paid after it in both versions. Its gain, when the worker crosses into a new chapter with warm caches, was not measured.

**Checked:**
- **The changed test passed on the phone,** on chapter 9 above. Its APK was built with 1.5.18's version, and its code is the same as this commit's. The app APK it ran with was 1.5.18's: its code is unchanged here.
- **Totals:** `testDebugUnitTest` 229 tests, 0 failures. `lintDebug` 0 errors, 8 warnings, as before.

**Not measured:** a release build; a mid-run crossing into an unattributed chapter.

## 1.5.18 / code 42 — the preparation worker waits in its process while the next chapter is attributed, 2026-11-22

**Owner:** "Yes, start it", for step 5's second part in `whisperbook-speaker-model` (`docs/phase-4.md`), while the phone charged.

**Why (read):**
- At a chapter that had no attribution, the windowed preparation worker started the import worker and exited.
- The import waited for it to be gone (up to 15 s), attributed the chapter, and started a new preparation worker.
- That new worker loaded its voices again, with every per-process cache empty: Voice's verified record, the Conductor's kept states, Cast's readings.

**Changed:**
- **`ChapterPipeline.attemptNext(..., preparationStays = true)`** starts the import with `preparation_stays` and returns the attempt. If an import is already running, it gives nothing, and the worker hands over as before. `startNext` is unchanged for its other callers.
- **The import worker,** for such a request, neither waits for preparation to exit nor starts it again afterwards.
- **The windowed preparation worker** waits in its process instead of exiting.
  - It shows "Understanding who speaks in the next chosen chapter" and keeps its wake lock renewed.
  - It goes on once the chapter's plan is saved: it starts its run again in the same process, from the saved book, as a restart always did.
  - **`ChapterHandover`** decides each second:
    - go on once the chapter is planned;
    - stop with the import's message if the import reports an error or a cancellation;
    - stop if the attempt ended without a plan, or if the import worker has been gone for 10 s without one;
    - otherwise wait.
- **The whole-book path's handovers are unchanged.**

**Checked:**
- **`ChapterHandoverTest`,** 5 new unit tests: wait, go on when planned, fail with the import's message, fail when ended, and fail when the worker has been gone for 10 s.
- **`ChapterHandoverAcceptanceTest`,** a new opt-in device test on the measured long book:
  - It prioritises the first chapter without a plan and starts preparation.
  - The import worker must run while the same preparation process stays.
  - The chapter must then be planned and covered by that process.
- **Results of that test on `emulator-5554`,** from the snapshot `pre-step3`:
  - **With 1.5.18:** it passes. Preparation (pid 8230) stayed while the import attributed chapter 5 in 4 s, then went on in the same process 0.2 s after the import exited.
  - **With the new path turned off:** it fails. The preparation process died when the import started.
- **Totals:** `testDebugUnitTest` 229 tests, 0 failures. `lintDebug` 0 errors, 8 warnings, as before.
- **The other device tests** pass on the emulator: `CharacterBatchAcceptanceTest`, `ScriptWindowAcceptanceTest`, `HeatPaceAcceptanceTest`, `PassageWorkAcceptanceTest`, `KeepAwakeAcceptanceTest` and `WindowPlanningInputsAcceptanceTest`, 24 tests.

**Not measured:**
- **The time saved at a chapter start.** It needs the phone, where the import uses the NPU ranker.
- **Memory with both workers alive.** On the phone, preparation's resident memory was 0.8–1.2 GB between its peaks, and at least 4.9 GB remained available.
- A release build.

## 1.5.17 / code 41 — a chapter's new characters are accepted from one reconciliation, 2026-11-22

**Owner:** "Yes, start it", for step 5's first part in `whisperbook-speaker-model` (`docs/phase-4.md`), while the phone charged.

**Why (measured, 1.5.14 on the phone):**
- At chapter 6's start, preparation accepted the chapter's five new characters one by one.
- Each acceptance ran `cast.reconcile` over the mention sets of the whole book: 11.5, 4.2, 4.7, about 6 and 6 s, about 30 s in all.

**Read (Cast 1.5.2, `src/lib.rs`):** `cast.reconcile` builds its candidates from the mention sets alone. The accepted cast is only checked, then recorded as the proposal's `base_cast`. One reconciliation therefore gives the same candidates as one per character.

**Changed:**
- **`NativeComposition.acceptCharacterProposals`** accepts every candidate of a list that the book has not bound, from one reconciliation:
  - one `accept_artifacts` of that proposal;
  - one `accept_cast` naming all of them, as a book's first chapter already does;
  - then each character's suggested voice.
- **Already-bound candidates** are answered from their bindings. The bindings are read once per attempt instead of paged again for each character.
- **`acceptCharacterProposal`** is that call for one candidate; the reader's single acceptance is unchanged.
- **Preparation** (windowed and whole-script) accepts a chapter's unbound characters in one call.
- **`castReconciles`** counts reconciliations, for tests.

**Checked:**
- **`CharacterBatchAcceptanceTest`,** a new device test. It imports a short book in which four characters speak, twice, through the real Cast and Conductor:
  - **One by one:** 4 reconciliations and 4 cast revisions.
  - **Together:** 1 reconciliation and 1 cast revision.
  - **The same cast:** each candidate is bound to `character-<candidate>`, with the same aliases and voices. These books have no voice assignment yet, so the voices compare empty.
  - **Asking again** for bound candidates reconciles nothing.
  - **A placeholder** that looped over the old one-by-one call failed it: 4 reconciliations instead of 1.
- **`ScriptWindowAcceptanceTest`** (3 tests, one accepting a proposal) and the earlier device tests pass on `emulator-5554`: 24 tests.
- **Totals:** `testDebugUnitTest` 224 tests, 0 failures. `lintDebug` 0 errors, 8 warnings, as before.

**Not run here:**
- The phone, at a chapter start with new characters. The emulator has no ranker pack, so its chapters do not go through the import worker.
- A release build.
- 1.5.16's own phone run is still pending. Its APKs are kept in `wb-worktrees/.targets/app-1.5.16-apk/`.

## 1.5.16 / code 40 — preparation slows down gradually as the phone warms, 2026-11-22

**Owner:** "Yes, build it". This is step 3c's second try in `whisperbook-speaker-model` (`docs/phase-4.md`).

**Why (measured, 1.5.15 on the phone):**
- The long pauses held the speed at 1.78 s of audio per second with the screen off, but each began with a 2–3 °C jump of the phone's skin reading as the CPU stopped. The thermal status went to 2, once 3, in 11 of 96 samples.
- Busy-to-idle samples changed the skin reading by +1.34 °C on average, against +0.17 °C for busy-to-busy.

**Changed:**
- **`HeatPace.rest`:** before each passage is voiced, a rest that grows with Android's 10-second headroom forecast.
  - There is no rest below 0.10 of headroom under the moderate status, about 40 °C of skin on the owner's phone.
  - The rest grows linearly to 6 s at 0.02 under it.
  - A reading refused as too frequent reuses one under 2 s old, as before.
- **Where the rest happens:** a passage voiced ahead rests on the voice lane, so the Conductor's work for the last one goes on. A passage voiced in the loop rests before it. Each rest is logged under `WhisperbookPreparation`.
- **The last resort:** `HeatPace.hot`, the long wait of 1.5.15, now applies only at the moderate status or its headroom. It used to start 0.03 before.

**Checked:**
- `HeatPaceTest`, 10 unit tests (2 new, 8 updated for the new thresholds):
  - no rest while cool;
  - the rest grows linearly;
  - only moderate stops;
  - the stop waits until well below;
  - the status alone stops;
  - a phone that tells nothing is never paced;
  - the assumed threshold;
  - five minutes at most;
  - the fallbacks.
- **Totals:** `testDebugUnitTest` 224 tests, 0 failures. `lintDebug` 0 errors, 8 warnings, as before.
- **On `emulator-5554`:** `HeatPaceAcceptanceTest`, `PassageWorkAcceptanceTest`, `KeepAwakeAcceptanceTest` and `WindowPlanningInputsAcceptanceTest` pass, 20 tests.
- **On the emulator, 3 minutes from the snapshot `pre-step3`:**
  - **Its fake thermal HAL reads high:** it puts the moderate status at a 32 °C skin and reports 30.1 °C. That is a headroom of about 0.90, inside the rest zone.
  - **So it rested 2,750 ms before every passage** (52 times), as those readings call for, and made 51 recordings.
  - **The same audio:** byte-identical with 1.5.14's and 1.5.11's on all 51 passages.
  - **Emulator speed figures are paced from this version on.**
  - Raw files: `whisperbook-speaker-model` `work/phase4/prep-rate-emu-1.5.16/`.

**Not run here:** the phone, which is at 18% and needs charging first; a release build.

## 1.5.15 / code 39 — preparation waits while the phone is hot, 2026-11-22

**Owner:** "Yes, start 3c". This is step 3c of phase 4 in `whisperbook-speaker-model` (`docs/phase-4.md`).

**Why (measured, 1.5.14):**
- With the screen off, preparation made 2.40 s of audio per second, more than twice the check's 1.0.
- The phone reached thermal status 2 after 9 minutes; the check asks for at most 1. Nothing paced preparation for heat.

**What the phone reports (read, `dumpsys thermalservice`, Android 17):**
- Its thermal status follows the skin temperature: 1 at 39 °C, 2 at 43 °C, 3 at 44 °C.
- It publishes the headroom of each status: 0.833 for 1, 0.967 for 2, 1.0 for 3. One degree of skin temperature is about 0.033 of headroom.

**Changed:**
- **`HeatPace` paces by heat:**
  - **When to wait:** the phone is hot when Android's 10-second headroom forecast is within 0.03 of the headroom of status 2 (about 1 °C), or when the status is already 2 or more.
  - **How long:** it then waits, checking every 10 s, until the headroom is 0.07 below that point (about 2 °C) and the status is at most 1, or 5 minutes have passed.
  - **Other phones:** without published thresholds, it assumes 0.967. Without a headroom, it goes by the status. A phone that reports neither is never paced.
  - **Android's rate limit:** Android gives no headroom to an app that asks again within a second, so a reading under 2 s old is reused.
- **The windowed loop:**
  - Before voicing a passage that was not voiced ahead, it waits while the phone is hot. It shows "Letting the phone cool down", and logs each wait under `WhisperbookPreparation`.
  - It voices nothing ahead while the phone is hot.

**Checked:**
- `HeatPaceTest`, 8 new unit tests:
  - a cool phone never waits;
  - a forecast near moderate waits until the headroom is well below it;
  - the moderate status waits without a headroom;
  - a phone that tells nothing is never paced;
  - the assumed threshold;
  - five minutes at most per pause;
  - an unreadable forecast falls back to the current headroom;
  - a refused reading reuses the last.
- `HeatPaceAcceptanceTest`, 2 new device tests: the device's readings are in range, and a cool device does not wait.
- **Totals:** `testDebugUnitTest` 222 tests, 0 failures. `lintDebug` 0 errors, 8 warnings, as before.
- **On `emulator-5554`:** `HeatPaceAcceptanceTest`, `PassageWorkAcceptanceTest`, `KeepAwakeAcceptanceTest` and `WindowPlanningInputsAcceptanceTest` pass, 20 tests.
- **On the emulator, 3 minutes from the snapshot `pre-step3`:**
  - No wait was logged; the emulator's thermal status stayed 0.
  - The takes are byte-identical with 1.5.14's on all 199 passages, and with 1.5.11's on 174.
  - It made 199 recordings, against 243 for 1.5.14 earlier in the day. 1.5.14 run again just after made 183, with the Mac's load average at 8.4. The host was slower, and the pacing costs nothing measurable.
  - Raw files: `whisperbook-speaker-model` `work/phase4/prep-rate-emu-1.5.15/` and `prep-rate-emu-1.5.14-again/`.

**Measured on the phone** (the owner's "Yes, run it"; 15 minutes, screen off, not charging, started at a 31.4 °C skin; chapter id `chapter-6`, 2026-11-22 16:48–17:04):

| Screen off, not charging | 1.5.14 (to the pickup, 7 min) | 1.5.15 (15 min) |
|---|---|---|
| Audio per second of preparation | 2.40 s | **1.78 s** |
| Time spent waiting for the phone to cool | none | 190 s in 4 pauses (21%) |
| Samples at thermal status 2 or more | from 9 minutes on | 11 of 96 (2 at status 3) |
| Skin temperature, at most | (not recorded) | 44.1 °C |

- **The pacing works, but does not keep the status at 1.** Each pause began with a jump of the skin reading, from about 41.5 to 43.5–44.1 °C within 10 s, with the CPU idle. The status went to 2, once 3, for 20–40 s, then back to 1.
- **This jump follows the load dropping (measured; the mechanism is unknown).** Over the run, the skin reading changed by +1.34 °C on average when the CPU went from busy to idle between two samples (7 times, up to +3.1). It changed by +0.17 °C between two busy samples (67 times). The phone's skin temperature looks like an estimate that reads higher when the CPU stops.
- **The speed is still above the check:** 1.78 s of audio per second, against 1.0.
- **The run itself:** no error. The screen was woken by the system at the start (`Wake-up from dozing`) for about 2 minutes, then stayed off; there was full Doze from 16:53. The battery went from 28% to 19%.
- **Raw files:** `whisperbook-speaker-model` `work/phase4/prep-rate-phone-1.5.15-screen-off/`, with `notes.txt`.

**Not run here:** a release build.

## 1.5.14 / code 38 — Conductor `f3d0bac`: an unchanged book is decoded once, not on every head, page and command, 2026-11-22

**Owner:** "Yes, start it", for step 3b's second part in `whisperbook-speaker-model` (`docs/phase-4.md`).

**Why (measured):**
- On the phone with 1.5.13, the voice lane took about 1.74 s per recording and the loop's Conductor calls about 1.6 s.
- Of those Conductor calls, heads took 0.51 s and pages 0.55 s, mostly decoding the book's whole stored state again. The loop decodes about nine times per recording, plus once per command.

**Changed:** no app code.
- **The Conductor library** (not in git) is built from `f3d0bac` (branch `perf/command-cost`, on `ad52c88`, still version 1.4.3) with the app's toolchain: sha256 `ac77abe469af103f…`. It has the same exports, NEEDED libraries and 16 KB alignment, and a symbol table. The library it replaces (`889b77a2a94e1029…`) is kept beside the worktrees.
  - The process keeps the last two book states it decoded or stored, each with the exact stored row it is.
  - A head, page, work view or command whose row is that row, byte for byte, takes the kept state instead of decoding it. A command keeps the state it stored, with the row it wrote.
  - A kept state's reading is unloaded first, so a reuse is what decoding the row gives, and still reads and verifies the reading when it needs it.
- **README:** a long book needs a Conductor built from `f3d0bac`.

**Checked:**
- **Conductor host tests:** 312 pass, 4 ignored.
  - A head, two pages and a head of an unchanged book decode it once; they decoded it 4 times before.
  - A head after a command decodes nothing; it decoded once before.
  - A row changed by another connection is decoded, and its change seen.
  - In tests every reuse is checked against decoding its row again, across the whole suite.
  - Clippy has the same three findings as before.
- **App:** `testDebugUnitTest` 214 tests, 0 failures. `lintDebug` 0 errors, 8 warnings, as before.
- **On `emulator-5554`:** `PassageWorkAcceptanceTest`, `KeepAwakeAcceptanceTest` and `WindowPlanningInputsAcceptanceTest` pass, 18 tests.

**Measured (`emulator-5554`, 3 minutes, from the same snapshot as 1.5.11–1.5.13):**

| | 1.5.13 | 1.5.14 |
|---|---|---|
| Conductor `head`, five per recording | 0.016 s | **0.005 s** |
| `page (work)`, two per recording | 0.013 s | **0.002 s** |
| `page (chapters)` | 0.020 s | 0.010 s |
| `page (utterances)` | 0.051 s | 0.044 s |
| `command_bounded`, two per recording | 0.060 s | 0.046 s |
| All Conductor calls, 3 minutes | 72.5 s | **43.7 s** |
| The same 174 passages took | 118.1 s | 115.9 s |
| Recordings | 238 | 243 |
| `:preparation` peak | 1.32 GB | 1.26 GB |

- **The same audio:** byte-identical takes on every passage made also by 1.5.11 (174), 1.5.12 (236) and 1.5.13 (238). No passage has a second take, and the playlist is the same.
- **Synthesis is the slower lane on this emulator** (79% of the time), so the rate moves little.
- **Memory:** this emulator has 2.5 GB of memory. One sample caught a spike, the preparation process at 1.16 GB with 0.13 GB of memory available. Every run here has such spikes: its peak is 1.26 GB, against 1.30 and 1.32 GB for 1.5.12 and 1.5.13.
- **Raw files:** `whisperbook-speaker-model` `work/phase4/prep-rate-emu-1.5.14/`.

**Measured on the phone** (the owner's "Yes, unplugged now"; the Nothing Phone (3), 15 minutes, screen on with the app in front, not charging, the same chapter after 1.5.13's run, 2026-11-22 15:42–15:58):

| Screen on, not charging, chapter 5 | 1.5.13 | 1.5.14 |
|---|---|---|
| Audio per second of preparation | 1.79 s | **1.93 s** |
| Recordings in 15 minutes | 417 | 512 |
| One recording | 2.16 s | 1.76 s |
| Conductor `head`, five per recording | 0.102 s | **0.022 s** |
| `page (work)`, two per recording | 0.086 s | **0.011 s** |
| `page (utterances)` | 0.252 s | 0.190 s |
| `command_bounded`, two per recording | 0.219 s | 0.155 s |
| `voice.synthesize` | 1.50 s | 1.35 s |
| Thermal status while preparing, at most | 2 (from 13 minutes in) | **1** |

- **The loop's Conductor calls now take about 0.8 s per recording, against about 1.6 s.** The voice lane, about 1.58 s, sets the pace.
- **The run itself:** no work ahead was dropped, and there was no error. Two passages with nothing to read were left out.
- **Heat:**
  - Thermal status stayed at 1 in every sample while the worker ran. It reached 2 in the four samples just after it stopped, then went back to 1.
  - The battery reached 40 °C, against 41 °C for 1.5.13.
- **Battery:** 50% to 41%, as with 1.5.13 (52% to 43%), for 8% more audio.
- **Passage lengths:** the passages were shorter than in 1.5.13's run, 3.38 s of audio each against 3.85 s. Audio per second takes that into account; recordings per minute do not.
- **Raw files:** `whisperbook-speaker-model` `work/phase4/prep-rate-phone-1.5.14-screen-on/`.

**Measured on the phone, screen off** (the owner's "Yes, run it"; 15 minutes, not charging, started at 16:13 once the battery had cooled to 31 °C; chapter id `chapter-6`, chosen in the app just before):
- **The rate with the screen off: 2.40 s of audio per second.** That is 204 recordings, 1012 s of audio in 7 minutes, from the first recording to the moment the phone was picked up.
  - The import attributed the chapter first, with the screen off and `whisperbook:import` held.
  - The phone was in full Doze from 16:14:20.
- **Heat with the screen off is not within the check:** thermal status reached 1 after about 4 minutes and 2 after 9 minutes (16:22:35). The prime core ran at 3.2 GHz until then.
- **At 16:22:36 the phone was picked up** (`NODOZE pickup`), and the screen stayed on to the end with the phone in use.
  - From then on: 1.76 s of audio per second, and thermal status 3 from 16:26:25.
  - The battery reached 42 °C, and went from 38% to 29%.
- **The run itself:**
  - Over the whole run, chapter start included: 1.88 s of audio per second.
  - No error state. The test wrote its result file, but its runner's "OK" line was lost when adb dropped.
- **Why heat is not managed (read):** the app never reports the thermal state to the Conductor (`set_conditions`). The Conductor stops handing out work only at "critical". Preparation runs at full speed until the phone is hot.
- **Raw files:** `whisperbook-speaker-model` `work/phase4/prep-rate-phone-1.5.14-screen-off/`, with `notes.txt`.

**Not run here:** a release build.

## 1.5.13 / code 37 — Conductor `ad52c88`: a passage's render request no longer rebuilds the whole book, 2026-11-22

**Owner:** "Yes, start 3b". This is step 3b of phase 4 in `whisperbook-speaker-model` (`docs/phase-4.md`).

**Why (measured):**
- On the phone with 1.5.12, a Conductor command took 0.41 s alone and 0.54 s beside a synthesis, against 0.22–0.30 s earlier in the book. The Conductor had become the slower lane.
- A profile on the emulator (`simpleperf`, 90 s of preparation) showed why. Of a command's time, `rebuild_overlays` took 54% and `refresh_wanted` 41%. They recompute every line of the book, three keys (canonical JSON and SHA-256) per line, on each passage's render registration.

**Changed:** no app code.
- **The Conductor library** (not in git) is built from `ad52c88` (branch `perf/command-cost`, on `f57c7d2`, still version 1.4.3) with the app's toolchain: sha256 `889b77a2a94e1029…`. It has the same exports, the same NEEDED libraries, the same 16 KB alignment and a symbol table, like the library it replaces (`d9f9b796d1dec4ac…`, kept beside the worktrees).
  - An `accept_artifacts` whose artifacts are all render requests no longer rebuilds the overlays or the script projection: neither reads a render request.
  - `refresh_wanted` computes its two legacy keys only when the wanted key changed.
  - The rebuild finds each line's earlier copy through an index, not a search of the whole list.
- **README:** a long book needs a Conductor built from `ad52c88`.

**Checked:**
- **Conductor host tests:** 310 pass, 4 ignored (308 and 4 before).
  - A render-only acceptance does not rebuild. The test fails against the old behaviour: two rebuilds for two takes.
  - Two books given the same 13 steps, one through the full rebuild, keep the same state and receipts after each step. The steps are takes, playback, a heard line, a correction, a later window, a restart, an undo and a voice change.
  - Under `cfg(test)` the readings cache is per test thread. Shared, the new test's book made other tests read their reading again.
  - Clippy has the same three findings as before.
- **App:** `testDebugUnitTest` 214 tests, 0 failures. `lintDebug` 0 errors, 8 warnings, as before.

**Measured (`emulator-5554`, 3 minutes, from the same snapshot as 1.5.11 and 1.5.12):**

| | 1.5.12 | 1.5.13 |
|---|---|---|
| Conductor `command_bounded`, two per recording | 0.118 s | **0.060 s** |
| The same 174 passages took | 119.2 s | 118.1 s |
| Recordings in 3 minutes | 236 | 238 |
| `voice.synthesize`, share of the wall time | 77% | 78% |

- **The same audio:** byte-identical takes for all 236 passages 1.5.12 also made, and for all 174 that 1.5.11 made. The playlist is the same.
- **On this emulator, synthesis is the slower lane,** so faster commands hardly change the rate. On the phone, the Conductor was the slower lane.
- **Raw files:**
  - the runs: `whisperbook-speaker-model` `work/phase4/prep-rate-emu-1.5.13/`;
  - the profile: `work/phase4/conductor-profile-emu/` (taken with 1.5.12).

**Measured on the phone** (the owner's "Yes, run it"; the Nothing Phone (3), 15 minutes, screen on with the app in front, not charging, the same chapter as 1.5.12's run, 2026-11-22 15:10–15:26):

| Screen on, not charging, chapter 5 | 1.5.12 | 1.5.13 |
|---|---|---|
| Audio per second of preparation | 1.36 s | **1.79 s** |
| One recording | 2.59 s | 2.16 s |
| Conductor `command_bounded`, two per recording | 0.518 s | **0.219 s** |
| Conductor `head`, five per recording | 0.084 s | 0.102 s |
| `voice.synthesize` | 1.47 s | 1.50 s |
| Two native calls in flight | 59.5% | 61.0% |
| `:preparation` peak | 1.74 GB | 1.60 GB |
| Thermal status, at most | 1 | **2** |

- **The check's screen-on item (at least 1.5 s) is met.** No work ahead was dropped, and there was no error.
- **The voice lane is now the slower one:** about 1.74 s per recording, against about 1.6 s for the loop's Conductor calls. Of those, heads take 0.51 s and pages 0.55 s.
- **Heat:**
  - Thermal status reached 1 about 4 minutes in, and 2 for the last 3 minutes (from 15:23:22).
  - The prime core was capped at 2.52 GHz, then 2.40 GHz. The battery reached 41 °C.
  - The rate held: 77–89 recordings in each 3 minutes.
  - The check asks for thermal status at most 1.
- **Battery:** 52% to 43% in 16 minutes, with the screen on.
- **Raw files:** `whisperbook-speaker-model` `work/phase4/prep-rate-phone-1.5.13-screen-on/`.

**Not run here:**
- The phone with the screen off, with 1.5.12 or 1.5.13.
- A release build.

## 1.5.12 / code 36 — the next passage is voiced while the last one's commands run, 2026-11-22

**Owner:** "Yes, start step 3". This is step 3 of phase 4 in `whisperbook-speaker-model` (`docs/phase-4.md`).

**Why:** on the phone, a long book's passages were prepared one call at a time, for 88–90% of the wall time. A recording was about 1.4 s of Voice work (`voice.prepare`, `voice.synthesize`, `voice.timing`), then about 1.2 s of Conductor work and the app's own (two commands, five heads, pages, the playlist).

**Changed (windowed preparation only):**
- **A voice lane:** one long-lived thread runs a passage's Voice work: its render request, its take and the take's checks, then its timing.
- **Voicing ahead:** the loop now reads two work items. Once passage N's Voice work is done, the lane starts N+1's while the loop runs N's `accept_artifacts`, `adopt_take` and playlist.
- **`Lookahead`:**
  - It holds that one piece of work ahead.
  - It is used only for the very same work item, compared as canonical JSON. Anything else, such as a correction, drops it, and the item is voiced again.
  - A failure ahead, such as an audio-quality rejection, reaches the loop when it takes that item, and goes through the same retry as before.
  - The loop returns only once work ahead has stopped, so no native call outlives it.
  - The check before `adopt_take` is unchanged.
- **`PassageWork`:** each item gets its own copy of the Voice settings, with the same seed and variant rules as before. A dropped item's changes to the loop's settings are undone.
- **Two smaller changes:**
  - `voice.timing` now runs on the lane after the take, not beside `accept_artifacts`.
  - `run` and `prepareVoice` take the call's Voice settings.
- **Logging:** a dropped piece of work is logged under `WhisperbookPreparation`.

**Checked:**
- **`LookaheadTest`**, 9 new unit tests:
  - the lane thread, use once, drop on another key, drop on a new start, and overlap with the caller;
  - a failure reaches only the taker, and a dropped failure is silent;
  - the scope waits for a blocking call already running, even when the caller fails.
  - They failed to compile before `Lookahead` existed. The two waiting tests first failed because they did not wait for the work to start; they were fixed to wait for it.
- **`PassageWorkAcceptanceTest`**, 6 new device tests: settings per item, the seed and variant rules, restore, and keys. They were written alongside `PassageWork`, not before it.
- **Totals:** `testDebugUnitTest` 214 tests, 0 failures. `lintDebug` 0 errors, 8 warnings, as before.
- **On `emulator-5554`:** `PassageWorkAcceptanceTest`, `KeepAwakeAcceptanceTest` and `WindowPlanningInputsAcceptanceTest` pass, 18 tests.

**Measured (`emulator-5554`, the omnibus, 3 minutes of preparation, both runs started from the same emulator snapshot):**

| | 1.5.11, serial | 1.5.12, voiced ahead |
|---|---|---|
| The same 174 passages took | 175.4 s | **119.2 s** |
| Audio per second over those passages | 3.37 s | **4.96 s** |
| Recordings in 3 minutes | 174 | 236 |
| Two native calls in flight | 2.7% of the time | **46%** |
| No native call in flight (the app's own code) | 9.9% | 2.6% |
| `:preparation` peak | 1.29 GB | 1.29 GB |

- **The same audio:**
  - Every one of the 174 passages the serial run made was made again by 1.5.12, from the same render request, with byte-identical audio (sha256 and frame count).
  - No passage has a second take, and no work ahead was dropped.
  - The test's playlist is the same: 37 passages, 125.09 s.
- **Raw files:** `whisperbook-speaker-model` `work/phase4/prep-rate-emu-1.5.11-serial/` and `prep-rate-emu-1.5.12-ahead/`.
- **The emulator keeps a snapshot, `pre-step3`,** of the state both runs started from.

**Measured on the phone** (the owner's "Yes, run it"; the Nothing Phone (3), 15 minutes, screen on with the app in front, not charging, 2026-11-22 14:28–14:43):
- **The book:** the next listening session was chosen first in the app (chapter id `chapter-5`, about 79 minutes). The import worker held `whisperbook:import` while it attributed that chapter, about 20 s.

| Screen on, not charging | 1.5.10 (chapters 3–4) | 1.5.12 (chapter 5) |
|---|---|---|
| Audio per second of preparation | 1.20–1.23 s | **1.36 s** |
| One recording | 2.73–3.83 s | 2.59 s |
| Two native calls in flight | about 3% of the time | **59.5%** |
| `voice.synthesize` | 1.32–1.86 s | 1.47 s |
| Conductor `command_bounded`, two per recording | 0.222–0.313 s | **0.518 s** |
| Conductor `head`, five per recording | 0.033–0.050 s | 0.084 s |
| `:preparation` peak | 1.65–1.67 GB | 1.74 GB |

- **Better, but not the 1.5 the check asks for.** No work ahead was dropped. There was no error, and one passage with nothing to read was left out.
- **The Conductor is now the slower lane, for two measured reasons:**
  - **Contention:** a command took 0.541 s while a synthesis ran beside it, and 0.408 s alone.
  - **Growth with the book:** even alone, a command now takes about 0.41 s, against 0.22–0.30 s in the earlier runs, which had less of the book prepared.
- **Heat:** synthesis took 1.24 s for the first 6 minutes and 1.45–1.69 s after. By then the phone was at thermal status 1, with its prime core capped at 2.52 GHz instead of 3.21. The battery reached 40 °C.
- **Battery:** 64% to 55% in 15 minutes, with the screen on.
- **Not measured:** 1.5.11 on the same chapter. The phone has no snapshot, so this run's gain over the serial loop at the same point in the book is unknown.
- **Raw files:** `whisperbook-speaker-model` `work/phase4/prep-rate-phone-1.5.12-screen-on/`.

**Not run here:**
- The phone with the screen off.
- A run that drops work ahead: a correction, or a change of chapter, during preparation.
- The system-voice path, which goes through the same lane.
- A release build.

## 1.5.11 / code 35 — preparation and import keep the CPU running with the screen off, 2026-11-22

**Owner:** "Yes, start 2b". This is step 2b of phase 4 in `whisperbook-speaker-model` (`docs/phase-4.md`).

**Found (1.5.10, on the phone):** with the screen off, preparation made 0.14 s of audio per second, against 1.20–1.23 with it on.
- The phone's battery history shows the CPU suspending between bursts from the moment the screen went off. After 2 min 40 s the phone was in full Doze, and from then on the CPU ran 0–7 s a minute.
- The app held no wake lock. A foreground service keeps its process alive but does not keep the CPU running.

**Changed:**
- **`KeepAwake`** wraps a partial wake lock:
  - `hold` takes it for 30 minutes.
  - `renew`, called on progress, takes it again for another 30 minutes, at most once a minute and only while it is held.
  - `release` lets it go.
  - It lapses by itself 30 minutes after the last progress, so a worker that hangs does not keep the phone awake for long.
- **`PreparationService`** holds `whisperbook:preparation` from the start of a run. It renews it with each "preparing" status, and releases it when the run ends and when the service is destroyed. A restart holds it again.
- **`ImportService`** holds `whisperbook:import` once its attempt starts. It renews it with each import status, and releases it when the attempt ends and when the service is destroyed.
- **The manifest** declares `WAKE_LOCK`. The app already had it through `media3-exoplayer`; it now asks for it itself, since it uses it.

**Checked:**
- `KeepAwakeTest`, 6 new unit tests: the lapse, renewal at most once a minute, renewal after a lapse, no renewal after release or before a hold, release once, and hold again after release.
- `KeepAwakeAcceptanceTest`, a new device test: `dumpsys power` lists the lock while it is held and not after release. It fails when `acquire` is made to do nothing, and passes with the real code.
- `testDebugUnitTest`: 205 tests, 0 failures. `lintDebug`: 0 errors, 8 warnings, as before.
- On `emulator-5554`, 3 minutes of preparation with the screen off:
  - `dumpsys power` listed `whisperbook:preparation` in all 18 samples taken while the worker ran, and no lock after the run.
  - 162 recordings, no error.
  - This emulator never suspends its CPU, so this checks the lock, not the screen-off rate.
- `WindowPlanningInputsAcceptanceTest` on the emulator: 11 tests pass.

**Measured on the phone** (the owner's "Yes, run it"; the Nothing Phone (3), the same book and test as 1.5.10, screen off, not charging, 2026-11-22 13:35–13:51):

| Screen off, not charging | 1.5.10 | 1.5.11 |
|---|---|---|
| Audio per second of preparation | 0.14 s | **1.24 s** |
| The same, in full Doze | 0.08 s | **1.23 s** |
| CPU running, per minute in Doze | 0–7 s | **60 s** |
| Recordings | 32 in 15 min | 213 in 9 min 43 s, then done |
| `voice.synthesize` | — | 1.18 s |
| Conductor `command_bounded`, two per recording | — | 0.300 s |
| `:preparation` peak | — | 1.48 GB |

- **The lock held in Doze.** The battery history shows `whisperbook:preparation` taken at the worker's start and the phone in full Doze from 2 min 37 s later. The CPU still ran every second until the worker stopped. `dumpsys power` listed the lock in all 56 samples taken while the worker ran, never as disabled, and not after.
- **The run ended early, and normally.** 583 s in, preparation reported "Ready to listen": every chosen chapter of the book is now prepared on the phone. The worker stopped, and its lock went with it.
- **The rate with the screen off is the rate with it on:** 1.24 s, against 1.20–1.23 s for 1.5.10 with the screen on.
- **The rest of the run:** no error; at least 6.51 GB of memory available; thermal status at most 1; the battery at 37 °C at most. The battery went from 71% to 67% over the 10 minutes of preparation.
- **One interruption:** the power key woke the screen for about 3 s at 13:43:57, which ended Doze until 13:46:37. The rate is given for the Doze minutes before it, and for the whole run.
- **Raw files:** `whisperbook-speaker-model` `work/phase4/prep-rate-phone-1.5.11-screen-off/`.

**Not run here:**
- The import worker's lock in a real chapter handoff: no chapter went to `:import` in this run.
- A release build.

## 1.5.10 / code 34 — a speaker the ranker names without evidence is accepted, 2026-11-22

**Owner:** "Yes, phone is free", then "You have the hand on the phone". This is phase 4's phone check in `whisperbook-speaker-model` (`docs/phase-4.md`).

**Found:** 1.5.9 on the phone stopped after 9 min 52 s of preparation, on the owner's omnibus, at chapter 3's first passage. The import worker's `adopt_script_fragment` failed with `unaccepted_character`.
- Cast's English speaker ranker names a speaker as a `candidate` decision with `evidence: []`.
- The app kept only candidate decisions that had evidence when it accepted a chapter's characters, so it never accepted that speaker.
- The Conductor's planner still puts every candidate decision in the Script, and refuses a fragment whose candidate was never accepted.

**Changed:**
- `WindowPlanningInputs.usedCandidateIds` and the whole-script path in `PreparationService` take every `candidate` decision, with or without evidence. Alternatives are still left out.
- `WindowPlanningInputsAcceptanceTest`: a new test, `theRankersCandidatesWithoutEvidenceAreUsed`, covers a ranked decision with an empty evidence list and one with no evidence field. It failed on the phone with 1.5.9's code (`[rule]` instead of `[ranked, no-evidence-field, rule]`) and passes with 1.5.10's (11 tests). The test that checked the old filter is renamed for what it now checks.
- The native libraries are 1.5.9's: Voice `baba17a868c293b1…`, Conductor `d9f9b796d1dec4ac…` and Cast `cd2653ef26ad4c83…`.

**Measured (the owner's Nothing Phone (3), the omnibus imported earlier, 15 minutes of preparation with nothing playing, `bench/android/prep_rate.sh`):**

| | 1.5.9, locked, woken every 10 s | 1.5.10, locked, woken every 10 s | 1.5.10, unlocked, app in front | 1.5.10, screen off |
|---|---|---|---|---|
| Charging | no | no | from minute 10 | no |
| Prepared for | 9 min 52 s, then stopped | 15 min | 15 min | 15 min |
| Recordings | 181 | 329 | 258 | 32 |
| Audio per second of preparation | 1.13 s | **1.20 s** | **1.23 s** | **0.14 s** |
| `voice.synthesize` | 1.36 s | 1.32 s | 1.86 s | — |
| Conductor `command_bounded`, two per recording | 0.198 s | 0.222 s | 0.313 s | — |
| `:preparation` peak | 1.43 GB | 1.65 GB | 1.67 GB | — |
| Thermal status, at most | 0 | 1 | 1 | — |

- **No error** in the three 1.5.10 runs with the screen on. The preparation went past chapter 3 into chapter 4. Two passages with nothing to read were left out.
- **For comparison:** 1.5.7 on the same phone (unlocked, charging) made 0.35 s of audio per second, at 9.61 s per recording.
- **With the screen off, preparation nearly stops.** The phone's battery history shows the CPU suspending between bursts from the moment the screen went off. After 2 min 40 s the phone entered full Doze and Wi-Fi went off. From then on the CPU ran 0–7 s a minute, and the rate fell to 0.08 s of audio per second.
  - The app holds no wake lock. Its foreground service keeps the process alive but does not keep the CPU awake.
  - That run's timing log stops when Wi-Fi went off, hence the dashes.
- **Speech synthesis is about half of a recording on the phone.** The phone slows down when the owner uses it or when it warms (thermal status 1). Raw files: `whisperbook-speaker-model` `work/phase4/prep-rate-phone-*`.

**Checked:**
- `testDebugUnitTest`: 199 tests, 0 failures. `lintDebug`: 0 errors, 8 warnings, as before.
- `WindowPlanningInputsAcceptanceTest` on the phone: 11 tests pass.
- The installed APK's three native libraries, by sha256.

**Not run here:** a release build; preparation with the screen off once a wake lock is held.

## 1.5.9 / code 33 — the Conductor verifies an unchanged artifact once per worker process, 2026-11-21

**Owner:** "plan the next phase and start implementing it". This is step 2 of phase 4 in `whisperbook-speaker-model` (`docs/phase-4.md`).

**Changed:** no app code.
- **The Conductor library** (not in git) is built from `f57c7d2` (branch `fix/verify-once-per-process`, cut from 1.4.3 `1438d37`, still version 1.4.3) with the app's toolchain: sha256 `d9f9b796d1dec4ac…`. It has the same two exports, the same NEEDED libraries and the same 16 KB alignment as the library it replaces (`2ed3c28bcdb11c98…`).
  - Every command used to read and hash its whole closure again: the book's JSON and the render's seven model files, about 230 MB on the owner's omnibus.
  - A worker process now takes a reference it verified, with its whole closure, as verified while each file is the same file and the command grants every member. A changed file is read and verified in full.
  - It records a file only once its last change is two seconds old, so a rewrite inside the filesystem's clock tick cannot pass as the same file.
- **The Voice library** is 1.5.8's (`baba17a868c293b1…`).
- **README:** says which Conductor build a long book needs.
- **1.5.8's section, corrected:** its audio per second of preparation is 1.66 s, counted from the takes written during the run. It said 1.68 s, from the playlist's average passage.

**Measured (`emulator-5554`, AVD `Wisper_API_36`, the same book and test as 1.5.8, 5 minutes of preparation with nothing playing):**

| | 1.5.7 | 1.5.8 (Voice) | 1.5.9 (Voice and Conductor) |
|---|---|---|---|
| Recordings in 5 minutes | 38 | 149 | **317** |
| One recording | 7.79 s | 2.01 s | **0.94 s** |
| Audio per second of preparation | 0.43 s | 1.66 s | **3.67 s** |
| Conductor `command_bounded`, two per recording | 1.05 s | 0.62 s | **0.069 s** |
| `voice.synthesize` | 2.97 s | 0.49 s | 0.52 s |
| `voice.prepare` | 2.14 s | 0.042 s | 0.039 s |
| `voice.timing` | 0.86 s | 0.027 s | 0.029 s |
| `:preparation` peak | 1.39 GB | 1.40 GB | 1.55 GB |

- **No error:** no crash, no `revision_conflict` and no failed call. Three passages with nothing to read were left out.
- **Speech synthesis is now 55% of a recording.** The app's own work between native calls is 12%.
- **The run went on into chapter 3** in the same worker process. This emulator has no ranker pack, so no chapter went to the import worker.
- **The higher peak** was not looked into. This run prepared twice as many passages.

**Checked:**
- Conductor host tests: 308 pass, 4 ignored (296 and 3 before). Two books, one of which forgets what the process verified before every call, give the same receipts, stored rows and bounded reads.
- `testDebugUnitTest`: 199 tests, 0 failures. `lintDebug`: 0 errors, 8 warnings, as before.
- The installed APK's Conductor and Voice libraries, by sha256.

**Not run here:** the phone, where the speech model is slower than on this emulator; a release build.

## 1.5.8 / code 32 — Voice checks a book's files once per worker process, 2026-11-21

**Owner:** "plan the next phase and start implementing it". This is step 1 of phase 4 in `whisperbook-speaker-model` (`docs/phase-4.md`): passages ready faster than they are heard.

**Changed:** no app code.
- **The Voice library** (not in git) is built from `2098948` (branch `fix/verify-once-per-process`, still version 1.1.1) with the app's toolchain: sha256 `baba17a868c293b1…`. It has the same three exports and the same NEEDED libraries as the library it replaces (`af7425b88083d65d…`, Voice `cbfbb7f`).
  - Every Voice call used to read, hash and scan the script's whole closure again. `voice.prepare` decoded the whole reading book to read one block, and `voice.synthesize` ran `prepare` a second time.
  - A worker process now takes an artifact it verified, with its whole closure, as verified while each file is the same file (device, inode, length, mtime, ctime). Every member must still be granted to the call. A changed file is read and checked in full.
  - It keeps the reading book's block texts instead of decoding the book for each passage.
- **README:** says which Voice build a long book needs.

**Measured (`emulator-5554`, AVD `Wisper_API_36`, the owner's private omnibus imported with 1.5.2, windowed, 5 minutes of preparation with nothing playing, 1.5.7 then 1.5.8 on the same book):**

| | 1.5.7 (Voice `cbfbb7f`) | 1.5.8 (Voice `2098948`) |
|---|---|---|
| Recordings in 5 minutes | 38 | **149** |
| One recording | 7.79 s | **2.01 s** |
| Audio per second of preparation | 0.43 s | **1.66 s** |
| `voice.prepare` | 2.14 s | **0.042 s** |
| `voice.synthesize` | 2.97 s | **0.49 s** |
| `voice.timing` | 0.86 s | **0.027 s** |
| Conductor `command_bounded`, two per recording | 1.05 s | 0.62 s |
| `:preparation` peak | 1.39 GB | 1.40 GB |

- **No error:** no crash, no `revision_conflict` and no failed call in either run.
- **Now the Conductor is most of a recording:** its two commands take 63% of the time with 1.5.8.
- **Why the Conductor's commands got faster too** was not looked into. Voice no longer hashes beside them.
- **How it was run:** `whisperbook-speaker-model` `bench/android/prep_rate.sh`, which runs `ImportAcceptanceTest#measurePreparationRateOfExplicitLargeBook` and reads the native timing lines. Raw files: that repository's `work/phase4/prep-rate-emu-1.5.{7,8}/`.

**Checked:**
- Voice host tests: 35 unit (12 new), 1 memory and 24 integration tests pass, 5 ignored. On a 67 MB synthetic closure, the render request, realized text map and audio of six passages have the same digests as Voice `cbfbb7f` makes.
- `testDebugUnitTest`: 199 tests, 0 failures. `lintDebug`: 0 errors, 8 warnings, as before.
- The installed APK's Voice library, by sha256.

**Not run here:** the phone; the same passage synthesized by both libraries on a device; a release build.

## 1.5.7 / code 31 — Conductor 1.4.3: a correction on a long book takes seconds, 2026-11-21

**Owner:** "Yes, fix it".

**Changed:**
- **The Conductor library** (not in git) is 1.4.3, `1438d37` (branch `fix/place-indexed`), rebuilt here with the app's toolchain: sha256 `2ed3c28bcdb11c98…`, with the same exports as 1.4.2.
  - Its `place` used to scan the reading's whole source map, and the raw blocks, for every reading block (quadratic). It now indexes both once per call.
  - Placements and errors match 1.4.2's, checked against a frozen copy.
- **README:** names Conductor 1.4.3.
- **New opt-in test:** `ImportAcceptanceTest#measureLeaveOutCorrectionOfExplicitLargeBook` leaves one passage of the measured book out and reads it again, through the reader's path (`correct`, kind `inclusion`). It records each command's time and placement in `verification/correction-timing.json`.

**Measured (the phone, Nothing Phone (3), the owner's private omnibus imported with 1.5.2, windowed, unlocked, battery about 55%):**

| | Conductor 1.4.2 (1.5.6) | Conductor 1.4.3 (1.5.7) |
|---|---|---|
| "Leave out" correction | 381 s, 424 s, 420 s (three letterless passages, during preparation) | **3.0 s** (`lu-0dbffc5c…`, `attached`) |
| "Read it too" correction | — | **1.8 s** (`attached`) |

- **Not the same passages:** the 1.4.2 times were on other passages of the same book. `place` scans every block whatever the passage, so the passage should not matter much (proposed, not measured on one passage with both).
- **Preparation, 15 minutes with 1.5.7:**
  - 94 recordings, about 9.4 s each;
  - no error and no crash;
  - no letterless passage was reached (chapter 2's had been left out before), so preparation made no correction in that run.
- **Conductor host tests:** 296 pass (3 ignored). On a 3,000-block synthetic book `place` took 2.37 s with 1.4.2 and 72 ms with 1.4.3 (debug build).

**Checked:** `testDebugUnitTest` 199 tests, 0 failures. `lintDebug`: 0 errors, 8 warnings, as before.

## 1.5.6 / code 30 — a passage with nothing to read is left out, not sent to Voice, 2026-11-21

**Changed:** before asking Voice to prepare a passage, the preparation worker checks that its text has a letter or digit (Voice's own rule: Unicode Alphabetic, or a number of any kind). A passage without one, such as `?”` cut from its sentence by the sentence split, gets the same correction as the line menu's "Leave out" (`inclusion`, value `skip`). Playback steps over it and preparation goes on. If a reader chooses "Read this too" on such a passage, preparation leaves it out again; if that preparation run had already left it out once, it stops with "This passage has nothing to read, and it could not be left out." rather than loop. Both paths do this: whole-book scripts and long (windowed) books. If the same passage comes back after it was left out, preparation stops with a clear message instead of looping. Each passage left out is logged under the tag `WhisperbookPreparation`, by id, with no text. New: `UnspeakablePassages.kt`. Native libraries: the 1.5.4 set, unchanged.

**Found:** on 1.5.1 and 1.5.2, preparing the owner's private 2,390-page omnibus PDF stopped at utterance 119 of chapter 2 with `limit_exceeded: Empty or oversized utterance`. That passage is `U+003F U+201D`. Voice refuses text with no letter or digit (since Voice `c17b95f`). The voice-timing session traced the piece to Cast's book-mode sentence split, which cuts after a terminator followed by whitespace even when only terminators and closers come next (for example a `?` after an ellipsis and a space).

**Measured (emulator-5556, AVD `Pixel_10_API_37`):**
- New device test `UnspeakablePassageAcceptanceTest`: a synthetic book with the line `“The lantern went out… ?”`, imported and prepared by the real worker with the Android system voice. One test is a short (whole-script) book, the other a long (windowed) one of 72 passages.
  - On 1.5.5 both fail: preparation ends in `error`, `limit_exceeded: Empty or oversized utterance`, 0 passages ready.
  - On 1.5.6 both pass (8.4 s): the split leaves exactly one punctuation-only passage, it is `skipped`, and the rest is prepared (the short book reaches `ready`; the long book prepares the passage after it).
- The omnibus, neural English voice, Conductor 1.4.2, Cast 1.5.2, playing while preparing:
  - "Try preparing again" at 17:30:30. The worker left out ordinal 119 (`U+003F U+201D`) at 17:33:25 and ordinal 136 (`U+201C U+0020 U+0021 U+201D`) at 17:37:46. Playback started at 17:33:56.
  - 15 minutes watched, to 17:44:41: no preparation error. At the end the book had 266 passages planned: 220 ready, 20 skipped, 26 not yet prepared. Its only two `inclusion` corrections are the worker's two.
  - Ordinal 128 (`U+201C U+0020 U+0021 U+201D U+0020`) was already skipped, with no correction; the cause was not checked. Ordinal 230 (`U+201C U+003F U+201D`) was not reached.
  - 90 lost revision races were retried and won (the 1.5.5 fix): 87 in the main process (`record_playback` 83, `set_listening_position` 3, `set_playback` 1) and 3 in the worker (`accept_artifacts`). None needed more than 3 attempts.
  - Listening caught up with preparation: the player showed "Getting ready" several times and had stopped at the end of the prepared audio at 17:44:45. The preparation rate was not measured.

**Checked:** `testDebugUnitTest` 199 tests, 0 failures (196 + 3 new); `lintDebug` 0 errors, 8 warnings, as 1.5.5. Device tests on `emulator-5556`: `UnspeakablePassageAcceptanceTest`, `CommandRetryAcceptanceTest`, `ScriptWindowAcceptanceTest`, `WindowReaderAcceptanceTest`, `WindowPlaybackAcceptanceTest` and `ListeningSessionAcceptanceTest`, 25 tests, all pass.

**Not run here:** the phone; a release build; the omnibus to the end of its session (ordinal 230 not reached).

## 1.5.5 / code 29 — a long book's bounded commands retry a revision conflict, 2026-11-21

**First committed as** `70f5253` (1.5.2 / code 26 on `fix/bounded-command-retry`, cut from 1.5.1). Renumbered here, on top of 1.5.4, because 1.5.2–1.5.4 on `integrate/long-book-1.5.1` came first. The measurements below were made on that 1.5.2 build (Cast 1.5.1); they were not repeated on this build. Checked on this build (the 1.5.4 native set, Cast `cd2653ef`): `testDebugUnitTest` 196 tests, 0 failures; `lintDebug` 0 errors, 8 warnings; on `emulator-5556`, `CommandRetryAcceptanceTest`, `ScriptWindowAcceptanceTest` and `WindowReaderAcceptanceTest` pass (17 tests).

**Changed:** the preparation worker and the chapter toggle now retry a lost revision race on a long book (bounded commands), as 1.5.0 made whole-book commands do. The Conductor reports a lost race as code `conflict` with the message `revision_conflict: current revision N`. `commandBounded` and `setWindowChapterIncluded` looked only for the code `revision_conflict`, so they never retried. One check, `CommandRetry.isRevisionConflict`, now serves all four retry loops. `setWindowChapterIncluded` gets the same 6 attempts and 50–800 ms pauses (it runs on `Dispatchers.IO`). Each retry is logged under the tag `WhisperbookCommandRetry`. Native libraries: the 1.5.1 set, unchanged (checked by sha256 in the installed APK).

**Found:** `emulator-5556` (AVD `Pixel_10_API_37`, Android 17, headless), the owner's private 2,390-page omnibus PDF imported in the app's files (never in git). App 1.5.0 (Conductor 1.4.1, Voice 1.1.1), playing while preparing: preparation stopped after 14 s with `revision_conflict: current revision 255`. The worker sent one bounded command and failed with no second attempt. The main process wrote a command about every 0.5–1 s. The voice-timing session saw the same error on 1.4.1 with Voice 1.1.1.

**Measured (emulator-5556):**
- New device test `CommandRetryAcceptanceTest`: a competing write lands between a bounded command's head read and its send. With the old check it fails with `revision_conflict: current revision 3`. With the fix it passes: the command is accepted on its second attempt, and logcat shows `set_playback lost a revision race; attempt 2 of 6 in 50 ms`.
- `ScriptWindowAcceptanceTest` and `WindowReaderAcceptanceTest`: 16 tests pass on that build.
- 1.5.1 on the same emulator and book, playing with preparation beside it for 9 minutes: no conflict. The main process wrote 50–80 commands a minute, the worker 10–14. Conductor 1.4.2 makes a command 7–11 ms instead of 430–600 ms (its session's numbers), so the race is rarer; the bug was still there.

**Found, not fixed (stops the omnibus here):** preparing the omnibus stops at utterance 119 of chapter 2 with `limit_exceeded: Empty or oversized utterance`, in 1.5.1 and that build alike. That utterance is 4 bytes, `U+003F U+201D`: a question mark and a closing quotation mark, split from its sentence. Voice refuses text with no letter or digit (a rule since Voice `c17b95f`). It is 1 of the 138 utterances planned so far.

**Checked:** `testDebugUnitTest` 191 tests, 0 failures (190 + 1); `lintDebug` 0 errors, 8 warnings, as 1.5.1.

**Not run here:** the phone; playing the omnibus while preparing with the fix (blocked by the utterance above); a release build.

## 1.5.4 / code 28 — the app stops re-reading a book's files on every operation, 2026-11-21

**Owner:** "Yes, fix the app".

**Changed:**
- **`VerifiedObjects` (new), used by `NativeComposition.objectFile`:**
  - A store object this process hashed and found to match its reference is taken as verified while it is still the same file: device, inode, length and modification and change times, from one `Os.stat`.
  - A missing file, another length, or a changed or replaced file is hashed in full again.
  - A file that changes while it is being hashed is not remembered.
  - Up to 65,536 objects.
- **`GrantDiscovery`:** the adjacency cache holds 4,096 artifacts and 16,384 child references, up from 256 and 4,096.
  - A 201-chapter book's candidates reach about 400 JSON files: 201 mention sets, 201 segmentations and the book.
  - At 256 entries, every call evicted and re-scanned most of them.
  - Every reached reference is still resolved, and so verified, on every call. The bounds are constructor parameters, so the eviction test keeps the old ones.

**Measured (phone, the owner's omnibus, NPU ranker, 15 minutes at the lock screen, `measurePreparationRateOfExplicitLargeBook`), with the hash cache alone (before the adjacency bound changed):**

| `:preparation`, windowed chapter 2 | 1.5.3 | 1.5.4, hash cache only |
|---|---|---|
| Recordings saved | 23 in 10.4 min (27 s each) | 41 in 15 min (**22 s** each) |
| App `grants`, per call | 3.0 s | 2.3 s |
| App `closure`, per call | 3.0 s | 2.3 s |
| `voice.synthesize` / `voice.prepare` / `voice.timing` | 4.9 / 3.3 / 1.0 s | 4.2 / 2.9 / 0.9 s |

- The hash was about a quarter of each grant walk. The rest was re-scanning the evicted JSON files, which the adjacency bound now addresses.
- The adjacency bound was checked by tests only, not yet on the phone.
- **What blocked the run:** contiguous ready passages stopped at 37. The 38th is a punctuation-only utterance (`?` and a closing quote) that Voice refuses, as `app-listening-sessions` and `voice-timing` found. Preparation went on past it, but playback cannot.

**Checked:**
- `testDebugUnitTest`: 195 tests, 0 failures, including `VerifiedObjectsTest` (5). It was seen failing before the cache existed.
- `GrantDiscoveryAcceptanceTest` on `emulator-5554`: 9 tests pass. The new `aLongBooksClosureStaysCachedBetweenCalls` fails with the old bounds (256 remembered, 404 needed).
- `lintDebug`: 0 errors, 8 warnings, as before.

## 1.5.3 / code 27 — how fast a long book's passages get ready, measured, 2026-11-21

**Owner:** "Yes, measure it".

**Changed:** test only. `ImportAcceptanceTest#measurePreparationRateOfExplicitLargeBook` (opt-in, `-e run_private_large_pdf true -e prep_minutes N`) prepares the measured large book for N minutes with nothing playing, the way the reader's Listen does. It records each change of the worker's status and, at the end, the passages ready to play from the first one and their audio length, in `verification/preparation-rate.json`.

**Measured (the phone, Nothing Phone (3), SM8735, app 1.5.2 libraries, NPU ranker, the owner's private omnibus imported with 1.5.2; lock screen, woken every 15 s, battery 48%, not charging; 15 minutes):**
- **Ready:** 31 passages, 102.5 s of audio, from the first.
  - The first passage was ready at 48 s.
  - After that, a passage took **about 27 s** to prepare for about 3.3 s of audio, about 8 times slower than listening.
- **Chapter 1** (8 passages, 4.2 min) ran in whole-script mode. Each passage made about 7 Conductor `observe` calls, at 2.1 s each.
- **Before chapter 2:** chapter 2 was attributed in `:import` (12.3 s on the NPU), then preparation restarted.
- **Chapter 2** (23 passages, 10.4 min, windowed). Where the `:preparation` worker's time went (native timing log):

| | Calls | Total | Each | Share |
|---|---|---|---|---|
| App `grants`: `operationGrants`, the payload's reference closure | 71 | 213 s | 3.0 s | 34% |
| App `closure`: an accepted root's reference closure | 47 | 142 s | 3.0 s | 23% |
| `voice.synthesize` | 23 | 112 s | 4.9 s | 18% |
| `voice.prepare` | 24 | 78 s | 3.3 s | 12% |
| Conductor `command_bounded` | 48 | 62 s | 1.3 s | 10% |
| `voice.timing` | 23 | 23 s | 1.0 s | 4% |

- **Why the app's share is so high** (code: `NativeComposition.objectFile`, `GrantDiscovery.discover`): resolving each reference in a closure re-hashes the whole file. The child references are cached, but the digests are not. So every operation's grants re-hash the book's large files: the 25 MB reading book, the 14.6 MB raw book, the 10 MB source and the 15 MB candidates.
- **Synthesis alone is slower than real time here:** 4.9 s for about 3.3 s of audio.
- **Errors:** no `revision_conflict`, `unsupported_timing` or crash.

**Proposed, not measured:**
- Keep a verified file's digest for the life of the process, keyed by the file's identity (inode, length, mtime, ctime), as Cast 1.5.2 does. That would remove most of the 57% spent on grants and closures.
- The phone sat at the lock screen and dozed between wakes; dozing roughly halved import speed in an earlier run. A run with the screen on would give the phone's best rate.

## 1.5.2 / code 26 — Cast verifies a book's inputs once per process, 2026-11-21

**Owner:** "Yes, fix Cast".

**Changed:** no app code; the Cast library (not in git) is 1.5.2, `a08621c` (branch `fix/cast-input-cache`), built with the NPU and GPU paths by the same script as the 1.5.1 library it replaces: sha256 `cd2653ef26ad4c83…`, the same exports and NEEDED libraries. The README names Cast 1.5.2. The import calls `cast.segment` and `cast.mentions` once per chapter, each naming the whole reading book; Cast 1.5.1 re-read and re-verified the book's whole closure on every call (97% of a call's time on the phone, by `simpleperf`). 1.5.2 takes an artifact this process verified, with its closure, as verified while each file is unchanged (device, inode, length, mtime, ctime) and granted, and keeps the validated, indexed book for the process.

**Measured (emulator `emulator-5554`, Wisper_API_36, the owner's private 2,390-page omnibus PDF, Cast off):**

| | 1.5.1 | 1.5.2 |
|---|---|---|
| Import, `measureExplicitlyStagedLargePdf` | 303 s | **33 s** |
| `cast.segment`, 201 calls | 0.69 s each (138 s) | **0.014 s** each (2.8 s; the first 1.20 s) |
| `cast.mentions`, 201 calls | 0.69 s each (138 s) | **0.011 s** each (2.2 s) |
| `cast.attribute`, 4 chosen chapters | 2.0 s each | 0.96 s each |
| `:import` peak VmHWM | 1.14 GB | **1.71 GB**, at the attribution step (cause not measured) |
| First take ready | 17.7 s | 20.9 s, heard to its end |
| `:preparation` peak VmHWM | 1.17 GB | 1.19 GB, 3,618 mappings |

- **Same outputs:** the two imports name their sources differently, so artifact digests and the ids derived from them differ. Mapped through each book's own mention sets, the 201 segmentations, 130,307 mentions, 25,410 candidates and 1,218 attribution decisions of chapters 1–4 are identical between 1.5.1 and 1.5.2.
- No `revision_conflict` and no crash in logcat.

**Checked:** Cast's host tests, 106 pass (1 ignored), including three new ones: 36 chapter calls read the book once; a reused book still needs every grant and an unchanged file; the per-process bound. The installed APK's Cast library was checked by sha256.

**Not run here:** the phone (next), the GPU and CPU ranker paths, a release build.

## 1.5.1 / code 25 — the long-book fixes together, 2026-11-21

**Changed:** no app behaviour beyond 1.5.0. New imports pin Document 1.5.0 (`VoiceRouting`); the README names the library versions a long book needs. The native libraries (not in git) are the 1.4.1 set with three replaced, each rebuilt here from its commit with the app's toolchain (`--offline --locked --release`, 16 KB pages):

| Library | Version, commit | sha256 |
|---|---|---|
| Conductor | 1.4.2, `9e6c826` (branch `fix/book-state-lazy-reading`): a book's stored state no longer holds its reading | `b020e71d9ba91943…` |
| Document | 1.5.0, `71a0c46` (branch `fix/short-lines-not-furniture`): a short line coming back far apart is not a running header | `e4e7c41c658139f0…` |
| Voice | 1.1.1, `cbfbb7f` (branch `fix/timing-and-verify-memory`): times a sentence with a period inside a word; verifies without decoding whole trees | `af7425b88083d65d…` |

Document and Voice rebuild to the bytes their sessions measured. Conductor differs from its session's build (`30f8c285…`) only by the toolchain path compiled into it: rebuilt from the same commit with that session's toolchain path, it gives `30f8c285…` exactly. Cast, the QNN libraries, ONNX Runtime and sherpa-onnx are unchanged. Existing books keep their pinned profiles; a book that Conductor 1.4.2 has written to cannot be read by Conductor 1.4.1 again.

**Setup:** emulator `emulator-5554` (AVD `Wisper_API_36`, Android 16, 8 GB, headless), the same AVD as the 1.4.1 numbers. The owner's private 2,390-page omnibus PDF, staged in the app's files, never in git. Cast off (rules path), Supertonic English voice.

**Measured (emulator):**

| | 1.4.1 (`81f9262`) | 1.5.1 |
|---|---|---|
| Import, `measureExplicitlyStagedLargePdf` | 735–840 s, 201 chapters attributed | **303 s**, 201 chapters, chapters 1–4 chosen and attributed (default listening session) |
| `:import` peak VmHWM | 1.11 GB | 1.14 GB |
| First take ready, `prepareAndPlayFirstTakeOfExplicitLargeBook` | 28.3 s | **17.7 s**, played to its end, heard proof recorded |
| `:preparation` peak VmHWM, first take | 2.28 GB | **1.17 GB** (3,614 mappings at most, 248 Scudo secondary) |
| Past the web-address passage (2) | stopped, `unsupported_timing` | passes |

- **Listening in the reader, 12 minutes** (Listen tapped on the new book, preparation running beside playback): 77 passages prepared (about 9.7 s each), playback moved from the front matter into the first chapter's story and then waited for the next line, since preparation is slower than playback on this emulator. No `revision_conflict`, no `unsupported_timing`, no crash, no ANR in logcat. `:preparation` peak VmHWM 1.43 GB.
- The test harness stops the app at the end of each instrumentation run, so the reader showed "Preparation was interrupted" with **Try again**; Try again resumed it.

**Checked:** `testDebugUnitTest` 190 tests, 0 failures; `lintDebug` 0 errors, 8 warnings, as 1.5.0. The installed APK's three libraries were checked by sha256.

**Not run here:** the phone (next), the NPU and GPU ranker paths, the prompt and notices on the omnibus (checked on synthetic books in 1.5.0), a release build.

## 1.5.0 / code 24 — long books, one listening session at a time; progress in the notices, 2026-11-21

**Owner:** "for long books maybe we can by default select only few chapters - something enough for the user to listen in one session and we keep an pop up to prepare for the next session that they can dismiss, and add the status bar / progress bar to the notification Android bar".

**Changed:**
- **Default selection (`ListeningSession`, `SessionPlanner`):** a book estimated longer than 180 minutes (its words at 150 a minute) selects about 60 minutes of consecutive chapters from the listening position, at least one chapter; the chapter that crosses the hour is kept only when the total lands closer to it. Applied at import through the Conductor's `set_chapter_selection`; for a long book imported before 1.5.0, once, when it is next prepared, unless chapters were already chosen. The book's metadata records it (`listening_session`).
- **Cast deferral at import:** with the rules path (Cast off), a long book attributes only its chosen chapters; the rest are `pending_chapters`, attributed one at a time when chosen (the ranker path's existing `startNext` flow). Segmentation and mentions still cover every chapter, since `cast.reconcile` needs them all.
- **The prompt (`ui/SessionPrompt.kt`):** "Prepare the next listening session?", naming the next set (from the first unchosen chapter after the chosen run, up to the next chosen chapter or about an hour) and its estimated minutes, with **Prepare** and **Not now**. It shows on the reader when the chosen chapters are ready, and again when the listener is in the last chosen chapter with 10 minutes or less of prepared audio ahead. "Not now" holds until the next of those boundaries or a new set; tapping outside counts as "Not now". The worker writes the offer (`library/sessions/<book>.json`) when the chosen chapters are ready; **Prepare** adds the set to the selection and starts preparation.
- **Notices (`WorkNotification`):** import (id 12) and preparation (id 10) show the step with a bar: determinate once a count is known ("Page 120 of 2390", "Chapter 43 of 200" during import; during preparation the chapter's place among the chosen chapters, "Chapter 3 of 4"; a long chapter planned part by part also fills its share of the bar as its parts are planned), indeterminate before. A step that names its book chapter ("Preparing chapter 57 of 201") says "this chapter" in the notice, so the two counts do not contradict each other. `setOnlyAlertOnce`, silent, at most one update a second (the latest one is posted when the second is over), tapping opens the book (`MainActivity.EXTRA_BOOK_ID`). From Android 13 the app asks for the notification permission when an import or a preparation starts, and posts updates only with it.
- **Conductor command retries (`CommandRetry`):** a revision conflict is retried up to 6 times with a pause doubling from 50 ms (at most 800 ms; 1.55 s in all) instead of 3 times at once. See "Found and fixed" below.
- **Debug builds only:** `library/debug-listening-session.json` may override the policy (used below to check the prompt without an hour of audio). Release builds never read it.

**Setup:** emulator AVD `Pixel_10_API_37` (Android 17, arm64, 16 KB pages), headless, `-memory 6144`, `emulator-5556`. Native libraries: the 1.4.1 set (Conductor 1.4.1, Document 1.4.0, Cast and Voice unchanged), not in git. English Supertonic pack provisioned from the local copy with `scripts/provision-models.py` (the French pack is absent, so its check fails as on `emulator-5554`). Cast off (rules path). Books are synthetic, generated by `ListeningSessionAcceptanceTest` (`SyntheticBook`): chapter headings, narration and dialogue from a small invented vocabulary; no download, no user text. The AVD's data partition was full of an earlier debug install's data (3.7 GB); it was backed up to the Mac (`wb-worktrees/.emulator-backups/`) and removed from the emulator.

**Measured (emulator):**

| Synthetic book, Cast off | Import, `importOnWorker` | Chapters attributed | Selection |
|---|---|---|---|
| 24 chapters × 1,500 words (240 est. min), default policy off | 2.0 s | 24 | all |
| 200 chapters × 4,000 words (5,339 est. min), default policy off (as 1.4.1) | **250.7 s** | 200 | all |
| same, default policy (1.5.0) | **90.6 s** | 2 | chapters 1–2 (53 est. min) |
| 12 chapters × 300 words (24 est. min), debug policy (long > 10, session 4, near end 1 min) | 0.8 s | 2 | chapters 1–2 (4.1 est. min) |

- Import at the omnibus's scale saves 160 s here (64%), all of it `cast.attribute` of unchosen chapters. The remaining 90.6 s is segmentation, mentions and reconciliation of all 200 chapters. The omnibus itself was not re-imported (see "Not run").
- **Import notice:** "Understanding your book", "Chapter 43 of 200 · Finding chapters and character proposals", determinate bar (screenshot, shade expanded).
- **Contents** after the default import: Chapters 1–2 "not ready yet", Chapters 3 onwards "left out, read it too" (screenshot).
- **Whole-script path, debug policy** (12 × 300 words): preparing chapters 1–2 (70 passages) took about 100 s; notice "Chapter 1 of 2 · …" with the bar at 0 of 2, then "Chapter 2 of 2". Ready → the prompt: "The chapters you chose are ready to hear. Next: Chapter 3 to Chapter 4, 2 chapters, about 4 minutes." **Not now** → gone and did not come back (5 s later and through playback). Playing → about 2 minutes later, in Chapter 2 with one minute of audio ahead: "The chapters you chose end soon. Next: Chapter 3 to Chapter 4 …". **Prepare** while playing → Chapter 3 then Chapter 4 prepared ("Chapter 3 of 4 · Checking this chapter", bar 2 of 4; "Chapter 4 of 4 · …", bar 3 of 4), ready about 2 minutes later, playback uninterrupted. Chapter rows afterwards (read-only report): chapters 1–4 chosen, complete and ready (36–37 passages each); chapters 5–12 not chosen, nothing planned; the next offer is chapters 5–6 after chapter 4.
- **Windowed path, debug policy** (6 × 700 words, chapters planned part by part; long > 10, session 5): Chapter 1 chosen at import; preparing it took about 2 minutes, the bar filling inside the chapter ("Chapter 1 of 1 · Creating the next recording" at 76 of 100). Ready → "The chapters you chose are ready to hear. Next: Chapter 2, about 5 minutes." **Prepare** → "Chapter 2 of 2", bar from 1 of 2 to 177 of 200, ready about 2 minutes later. Report: chapters 1–2 chosen, complete and ready (84 and 83 passages); chapters 3–6 nothing planned; next offer Chapter 3.
- **A long book imported before 1.5.0** (the 200-chapter book imported with the policy off, its `listening_session` record removed to stand for a 1.4.1 import; default policy): its first preparation chose Chapters 1–2 from the listening position (Contents screenshot: 1–2 chosen, 3 onwards "left out, read it too"), recorded `default_chapter_ids` [chapter-1, chapter-2], and prepared Chapter 1 only ("Chapter 1 of 2 · …"). Stopped after 40 minutes: on this 4.6 MB synthetic book a windowed passage costs about 6.4 s (grant and closure checks ~0.4–0.5 s each, several per passage; `voice.prepare` 1.0 s; synthesis 1.4 s; timing 0.6 s; two bounded commands ~0.5 s), so two 4,000-word chapters (about 1,000 passages) would take close to two hours on this emulator. That cost is the existing pipeline's, not this change's.
- **The notice's tap target:** starting `MainActivity` with the notices' `book_id` extra opened the reader on that (non-current) book.

**Found and fixed: preparing while listening failed with `revision_conflict`.** In the first run of the prompt loop, **Prepare** pressed while audio played stopped twice with "revision_conflict: current revision 599" (then 897) in the reader's error card. Timing log (`WhisperbookNativeTiming`): the player writes about 7 Conductor commands of ~20 ms at every passage change (every ~3 s) and one a second between; the worker's three retries came 20 ms apart and all fell inside one burst. This predates 1.5.0 (the retry loop and the player are unchanged since 1.4.1); the prompt near the end makes "prepare while listening" the normal case. With `CommandRetry` the same scenario passed (second run above).

**Checked:**
- **Development machine, Gradle strictly offline:** `testDebugUnitTest`, **190 tests, 0 failures** (163 before; new: `ListeningSessionTest` 19, `WorkProgressTest` 7, `CommandRetryTest` 1; each new test was seen failing first); `lintDebug`, 0 errors, 8 warnings, as before.
- **Emulator:** `ListeningSessionAcceptanceTest#syntheticLongBookImportsOneListeningSession` (opt-in) passes for the four imports above; it checks the Conductor's selection, the attributed chapters and `pending_chapters` against `ListeningSession.defaultSelection`.

**Proposed, not measured:** the defaults themselves (3 hours, 60 minutes, 150 words a minute, 10 minutes before the end) are the brief's; the listening estimate is from word counts, and Supertonic's real pace differs (the 4.1 est. min set gave "Three minutes ready").

**Not run:** the owner's omnibus (preparation stops at its second passage until the Voice fix lands); the phone; the ranker paths (NPU, GPU, CPU), where deferral is unchanged (first chapter only, as before); a release build; the notification permission dialog itself (the test installs grant it).

**Owner:** "Spawn an agent to do this and test it on an emulator", for the two causes found on the phone with 1.4.0: preparation running out of memory in the Conductor's artifact verification, and chapter detection putting 79% of the omnibus into one chapter.

**Changed:**
- **Conductor 1.4.1** (`whisperbook-conductor`, branch `fix/verify-without-dom`, `885c4d7`): a referenced JSON artifact is verified from its bytes (grant, length, SHA-256, canonical bytes, envelope) without being decoded into a DOM; only the references it names stay alive.
- **Document 1.4.0** (`whisperbook-document`, branch `fix/standalone-chapter-headings`, `102b0e2`): in a paginated source, a chapter heading that comes back at page edges is a running header only when it comes back within two pages. An omnibus restarts its numbering in each book, and 1.3.0 took 165 of this PDF's 200 headings for running headers.
- **New imports pin Document 1.4.0** (`VoiceRouting.defaultAdapterVersion`); the README names Document 1.4.0 and Conductor 1.4.1 as the libraries to bundle. Books imported before keep their chapters.
- **`ImportAcceptanceTest`, private large-PDF tests:** opt-in arguments `import_timeout_ms` (default 600000), `first_take_timeout_ms` (150000) and `heard_timeout_ms` (10000), for slower devices. Defaults unchanged.

**Native libraries in the tested APK** (none in git; built on this machine with the `.toolchain` Rust 1.100.0 and its Android target, NDK 27.1.12297006, `--offline --locked`, output outside every checkout):
- **Conductor:** 1.4.1, SHA-256 prefix `64782fd1abc797d3` (replaces `330df313c3159503`).
- **Document:** 1.4.0, SHA-256 prefix `e228827db8c7ccab` (replaces `031ddf396dbc0881`). Built from `4b47e28`, which differs from `102b0e2` only in its README.
- Both export the same symbols, need the same three system libraries and keep 16 KB LOAD alignment as the libraries they replace. Cast (`3dc8da93bfcb13d6`), Voice (`a6f140a3ce28b2b2`) and the QAIRT libraries are unchanged.

**Setup (emulator, not the phone):**
- AVD `Wisper_API_36`: Android 16, arm64, 4 KB pages, booted with `-memory 8192` (its config says 2 GB, unchanged). `max_map_count` 65,530, read as root.
- English Supertonic pack provisioned with `scripts/provision-models.py` from a local copy of the pinned files (the French pack was absent). Cast off (the rules path): the emulator has no NPU.
- The owner's PDF staged as `files/verification/large-import.pdf` (10,073,341 bytes, SHA-256 `49e10eb2…`). Not in git.
- Watched with whisperbook-speaker-model's `bench/android/watch_import.sh` and `prep_maps_sampler.sh`.
- **Timing caveat:** the Mac's display turned off at 00:08 and the windowed emulator dropped to background priority (a shell loop took 1.41 s instead of 0.33 s). Runs between 00:08 and 00:35 are marked *throttled*; memory and mapping counts are not affected. The emulator was then restarted headless; later times are at full speed.

**Measured, same emulator:**

| | 1.4.0 (code 22) | 1.4.1 (code 23) |
|---|---|---|
| Import, `:import` start to the last stage | 140 s | 735 s |
| Chapters | 36; the first, "Document", holds 30,815 of 39,923 blocks | 201; the first, "Document", is the 214-character front matter |
| `:import` peak (VmHWM) | 1.28 GB | 1.11 GB |
| Preparation | **SIGABRT 3.8 s after `:preparation` starts**, `malloc(632) failed` on two threads | **first take ready 28.3 s** after the service starts, played to its end, heard proof recorded (238,845 frames) |
| `:preparation` peak (VmHWM) | 3.60 GB | 2.28 GB |
| Mappings at the peak | 66,020 (31,388 Scudo secondary) | 3,621 (253 secondary) |
| Scudo 256 MB size-class regions at their cap | 17 | 4 |

- **The two aborting threads in 1.4.0 were two libraries** (tombstone): the Conductor (`accept_artifacts` of the cast candidates → `VerificationSession` → `decode_verified_json`) and Voice (`voice.suggest` → `Store::verify_tree` → `read_json`). The app runs these two in parallel (`PreparationService`, "Checking character inputs and choosing voices").
- **The Conductor alone, on the 1.4.0 book** (36 chapters, 1.4.1 installed over the data; *throttled*): no abort, first take ready in 92.8 s and played to its end; peak 2.69 GB, 3,626 mappings, 5 regions at their cap. The heard proof did not arrive within the test's fixed 10 s: on this book every Conductor read took 1–5 s.
- **Import time grows with the chapter count.** Document is as fast as before (extract 4.3 s, prepare 6.4 s). Each Cast call costs about the same whatever the chapter's size: segmentation 0.69 s, mentions 0.69 s, attribution 2.21 s (rules path). With Cast off every chapter is attributed during the import, so 201 chapters take 735 s. With a ranker pack only the first chapter is attributed during the import; not measured here.
- **Where 1.4.1's peaks are:** 0.8 → 1.9 GB while `accept_artifacts` (1.5 s) and `voice.suggest` (2.5 s) run together, and 0.6 → 2.2 GB at `voice.timing` after synthesis. Both line up with Voice calls (inference from timing, not measured per library). This Voice library still decodes the whole reference closure on every call (`verify_tree`); Voice `main` (`5ae2cd0`) verifies only the references an operation reads.

**Checked:**
- **Development machine, Gradle strictly offline:** `testDebugUnitTest`, **163 tests, 0 failures** (`VoiceRoutingTest` expects Document 1.4.0); `lintDebug`, 0 errors, 8 warnings, as before.
- **Emulator:** `ImportAcceptanceTest#measureExplicitlyStagedLargePdf` (`expected_chapters` 201, `import_timeout_ms` 1800000) **passes**; `#prepareAndPlayFirstTakeOfExplicitLargeBook` (`first_take_timeout_ms` 900000, `heard_timeout_ms` 120000) **passes**. On 1.4.0 the import test passes with 36 chapters and the preparation test fails: the process aborts and the test times out.
- **The app's screens** (screenshots, kept off git): the new book's Contents lists "Document", "Chapter 1", "Chapter 2", …; the old book shows its error card with **Try again**.

**Found, not changed:**
- **Preparation stops at this PDF's second passage, on both books.** Continuing past the first take (the new book from the reader's **Get the story ready to hear**, the old one from the test), `voice.timing` refuses passage 2 within seconds: `unsupported_timing: Only explicit single-sentence utterance boundary timing is available; no forced alignment`. The passage is a 12-character front-matter line, a web address; Voice's `single_sentence` takes the period inside it for a sentence end (it excepts only a few abbreviations and decimals). The reader shows the message in an error card with **Try again**. Same Voice library as 1.4.0, which never reached this point. So the book still cannot be heard past its first passage.
- **674 short lines of this PDF are furniture**, so they are not read aloud: one-word replies and short narration lines that recur at page edges are taken for running headers by the rule Document 1.4.0 narrowed for headings only.
- **Every Conductor command loads and stores the book's state with its reading book**: 47 MB of heap per command on a 3.3 MB synthetic reading book (Conductor's `tests/verification_memory.rs`), and 1–5 s per read on this book on the emulator.

**Not run:** the phone (the owner was using it); the NPU or CPU ranker path; a whole book played; energy and heat.

## 1.4.0 / code 22 — the English speaker ranker on the GPU, 2026-11-20

**Owner:** "Yes, start it", for Cast's GPU path (whisperbook-cast 1.5.0, profile `en-speaker-ranker-v1-gpu`).

**Added: a third ranker pack, "English speaker ranker · GPU"** (`cast-ranker-gpu`, 325 MB). It runs v3's encoder unquantised, in fp16, on the Adreno GPU through QAIRT 2.52's GPU backend.
- **Catalog:** pinned in Cast 1.5.1's order: `heads.onnx`, the tokenizer and `encoder.dlc`.
  - The heads and the tokenizer have the NPU pack's Hugging Face URLs.
  - The DLC is not published (the owner's decision is pending), so the pack is imported from a ZIP.
- **Phones:** the pack is offered on Qualcomm SoCs (`Build.SOC_MANUFACTURER` is `QTI`). Its GPU is measured on SM8735 only. On another Adreno, Cast refuses with a typed error if the GPU cannot load the model.
- **Path choice (`CastRouting.module`):** English books use the first installed of the ranker packs that are on and run on the phone, in the order NPU, GPU, CPU.
  - When none is installed, the import asks for the last one that is on.
  - A pack that is on but missing falls back to the next one, as in 1.3.2.
  - French books are unchanged.
- **Runtime:**
  - QAIRT 2.52's `libQnnGpu.so` ships in the APK, through `scripts/install-qairt.py`, which now installs five libraries. It is kept unstripped, like the other QAIRT files.
  - The manifest declares the vendor's `libOpenCL.so` (`uses-native-library`, not required), which QNN's GPU backend opens.
  - `ModelPacks` writes `profiles/en-speaker-ranker-v1-gpu.json`, naming `libQnnGpu.so` and the shared 2.52 `libQnnSystem.so`. Each QNN profile is written once per process.
- **Settings panel:** the pack has its own row, with a note when the phone is not a Qualcomm one.
- **`RankerAcceptanceTest`:** accepts `-e ranker_path gpu` and provisions `cast-ranker-gpu.zip`.

**Native libraries in the tested APK** (none in git):
- **Cast:** `2fb0422` (1.5.1) with `htp` and `gpu`, as 1.3.3, SHA-256 prefix `3dc8da93bfcb13d6`.
- **QAIRT:** the five libraries, verified by `install-qairt.py`. The APK's `libQnnGpu.so` hashes to its pin.

**Checked:**
- **On the development machine, Gradle strictly offline:**
  - `testDebugUnitTest`: **163 tests, 0 failures**. The 2 new tests cover the GPU place in the path order with its fallbacks, and the Qualcomm check. Extended tests cover the GPU profile's pack, its catalog pins and URLs, and its QAIRT pins.
  - `lintDebug`: 0 errors, 8 warnings, as before.
- **On the phone** (Nothing Phone (3), SM8735; 1.4.0 installed over 1.3.3, data kept):
  - **Pack import:** the GPU pack imported from a stored ZIP of its 3 files (325,312,248 bytes) through `ModelPacks.import`. It is installed, and the runtime config names the APK's two libraries.
  - **Library loading:** the app's processes load `libOpenCL.so` and `libcdsprpc.so` as declared.
  - **English import, harness book, GPU path:**

| | GPU (1.4.0) | NPU (1.3.3) | CPU (1.3.0) |
|---|---|---|---|
| Decisions equal to Cast's replay of the same path on this phone, by candidate label | **1,206 of 1,206** | 1,206 of 1,206 | 1,206 of 1,206 |
| Spans that differ from this GPU run | — | 6 | 1 |
| Import (all mentions, reconcile, chapter 1, in `:import`) | 16.6 s, which includes building and keeping the GPU kernels | 4.9 s | 6.7 s |
| Chapters 2–12 (test process) | 20.6 s, of which 7.0 s is the first chapter, which loads the GPU | 11.0 s | 65.7 s |
| Test process peak memory (VmHWM) | 1.58 GB | 553 MB | 1.30 GB |

  - **Kernels:** kept in the store (`cache/en-speaker-ranker-v1-gpu/kernels/`, 319,408 bytes), so the test process's load used them.

**Not run:**
- the owner's manual test;
- a second import, to time the import with the kept kernels;
- energy and heat;
- any phone other than SM8735.

## 1.3.3 / code 21 — one QNN System library, QAIRT 2.52's, 2026-11-20

**Decided (owner, "Yes, use 2.52"):** the APK ships QAIRT 2.52.0.261104's `libQnnSystem.so` for both of Cast's QNN paths.
- **Why:** Cast's coming GPU path (Cast 1.5.0, `en-speaker-ranker-v1-gpu`) needs 2.52's System library, because 2.44's cannot read its DLC, and an APK can hold only one `libQnnSystem.so`.
- **What stays at 2.44:** the HTP backend, stub and skel stay QAIRT 2.44.0.260225's, for which the NPU pack's context binaries were built.

**Changed:**
- **The System pin:** `ModelPacks.QAIRT_LIBRARIES` and `scripts/install-qairt.py` now pin `libQnnSystem.so` at 2.52's (`a727710c…`, 4,225,544 bytes), as Cast 1.5.1 does. `QAIRT_VERSION`, the NPU runtime config's version, stays 2.44.0.260225.
- **`install-qairt.py --from DIR [DIR ...]`:** it takes each file from the first folder that holds its pinned bytes.
- **The Cast library:** 1.5.1.
- **README:** the requirement now reads Cast 1.5.1 and these four libraries, and the stated app version is corrected.

**Native libraries in the tested APK** (none in git):
- **Cast:** built from `whisperbook-cast` `2fb0422` (1.5.1) with `htp` and `gpu`, against QAIRT 2.52's headers, by whisperbook-speaker-model's `bench/cast/build_android.sh`. SHA-256 prefix `3dc8da93bfcb13d6`. The app does not use the GPU profile yet.
- **QAIRT:** the four libraries, verified by `install-qairt.py`, from the previous APK's 2.44 files and the 2.52 SDK's `lib/aarch64-android`.
- **The others:** unchanged.

**Checked:**
- **On the development machine, Gradle strictly offline:**
  - `testDebugUnitTest`: **161 tests, 0 failures**. The QAIRT pin test also checks the System library's 2.52 pin.
  - `lintDebug`: 0 errors, 8 warnings, as before.
  - The APK carries 2.52's 4,225,544-byte `libQnnSystem.so` beside 2.44's HTP files.
- **On the phone** (1.3.3 installed over 1.3.2, data kept; the packs the owner had installed stay installed), `RankerAcceptanceTest`, NPU path, harness book:
  - **Decisions:** 1,206 of 1,206 equal the 1.3.0 run's, by candidate label.
  - **Speed:** import 4.9 s; chapters 2–12 in 11.0 s (1.3.0: 10.75 s).
  - **Memory:** the test process peaks at 553 MB, as before.
- **Through Cast alone** (whisperbook-speaker-model, phase 3): the same 2.52 System library gives fix 1's answer on every line of both parity books.

**Not run:** the CPU path (no QNN library involved), and the owner's manual test.

## 1.3.2 / code 20 — a missing NPU pack falls back to the CPU ranker, 2026-11-20

**Found by the owner's manual test.** After clearing the app's storage, the owner installed the CPU pack. Its setup status reads "Installed and verified". With both ranker switches on, an English import then stopped with "This story needs English speaker ranker · NPU first". The NPU pack was on but not installed.

**The design** (whisperbook-speaker-model `docs/phase-3.md`, step 5) uses the NPU pack only when it is on, installed, and the SoC is measured. 1.3.0 checked the switch alone.

**Fixed (`CastRouting.module`):**
- an NPU pack that is on but missing falls back to the CPU ranker when that one is on;
- with no CPU ranker on, the NPU pack is still named, so the import asks for it, as before.
- The book records the profile it actually used.

**Also:** `RankerAcceptanceTest.provisionRankerPacks` imports `files/model-provision/<pack>.zip` through `ModelPacks.import`, the code behind "Import pack", skipping only the system picker.

**Checked:**
- `testDebugUnitTest`: **161 tests, 0 failures** (one new: the fallback, and the missing pack still named);
- `lintDebug`: 0 errors, 8 warnings, as before.
- **On the phone** (1.3.2 installed over 1.3.1, data kept):
  - the NPU pack imported from a stored ZIP of its 11 files (589,122,219 bytes) in 1.6 s, and every file was verified;
  - both packs are installed, and `profiles/en-speaker-ranker-v1-htp.json` is written.

**Not run:** an English import on 1.3.2. It is left to the owner's manual test.

## 1.3.1 / code 19 — the CPU ranker downloads from Hugging Face, 2026-11-20

The packs are published (owner, 2026-11-20: public, permissive licence, with the curated dataset):
- **The model:** `chakibmed/literary-speaker-attribution-ettin-150m` (MIT), commit `12b88f90cf2f0d66618c09d291b0455181719b12`. It holds `cpu/`, with the graph and tokenizer, and `npu-htp-v73/`, with the heads, tokenizer and CPU weights.
- **The dataset:** `chakibmed/literary-speaker-attribution-pdnc` (CC BY 4.0), commit `b6eec32a…`.
- **Not published:** the NPU pack's six QNN context binaries. QAIRT's licence does not say whether outputs of its tools may be redistributed.

**What changed:**
- The CPU pack's two files carry download URLs pinned to that commit, so Settings → Offline models shows Download for it.
- The NPU pack's five published files carry URLs too. Its six context binaries have none, so it stays import-only.
- A new unit test checks that every URL names the same 40-hex commit of that repo.

**Checked:**
- `testDebugUnitTest`: **160 tests, 0 failures.**
- `lintDebug`: 0 errors, 8 warnings, as in 1.3.0.
- Each pinned URL answers a HEAD request with a redirect that stays on HTTPS, and with `X-Linked-Size` and `X-Linked-ETag` equal to the pinned length and SHA-256: the graph, the heads and `emb.f32` are checked this way. The tokenizer goes through the Hub's relative cache path.
- Installed on the phone over 1.3.0. **That install stopped an import the owner was running by hand** (`killDueToPackageUpdate` at 16:13:20); importing again resumes it.

**Not run:** a download inside the app. On the phone the CPU pack is already installed, so Download is not offered there.

## 1.3.0 / code 18 — the English speaker ranker, on the CPU and on the NPU, 2026-11-20

Branch `feature/en-speaker-ranker` (owner, 2026-11-20). Cast's English speaker ranker comes to the app as two packs, beside Qwen's:
- **"English speaker ranker"** (`cast-ranker`): profile `en-speaker-ranker-v1`, 605 MB.
- **"English speaker ranker · NPU"** (`cast-ranker-npu`): profile `en-speaker-ranker-v1-htp`, 589 MB. It runs on the Qualcomm NPU.

**What changed:**
- **Path choice (`CastRouting`):** a new English book uses the NPU pack when it is on and the phone's SoC is one measured (`SM8735`), else the CPU pack, else Qwen, else the rules. French books are unchanged. Cast never switches paths itself.
- **Packs:** two catalogs pinned to Cast 1.4.0's asset order. **There is no download source yet** (Hugging Face is planned): the packs are imported from a ZIP, and Download is hidden until a catalog has URLs.
- **The NPU runtime:**
  - QAIRT 2.44's four libraries ship in the APK, through `scripts/install-qairt.py`, and are never committed;
  - `keepDebugSymbols` keeps their bytes;
  - the app checks them against pins written in Kotlin and names them in `store/profiles/en-speaker-ranker-v1-htp.json`, once per process and at activation;
  - `ImportService` sets `ADSP_LIBRARY_PATH`;
  - the manifest declares `libcdsprpc.so` (`uses-native-library`), which the import process needs to reach the DSP.
- **Later chapters:** a book's later chapters check the pack its own profile needs. Before, they always required the Qwen pack.
- **Settings → Offline models:** lists both packs. The NPU switch is disabled on unmeasured phones.

**Native libraries in the tested APK** (none in git):
- Cast built from `whisperbook-cast` `fe559c9` (1.4.0) with `htp`, against QAIRT 2.52's headers, using whisperbook-speaker-model's `bench/cast/build_android.sh`: the app's Rust 1.100.0 toolchain, NDK 27.1.12297006, `--offline --locked`, SHA-256 prefix `b168d09e5d2cf055`.
- The QAIRT libraries, verified by `install-qairt.py`. The source was a local copy whose hashes Cast's own check had matched against the phone's 2.44 libraries.
- The other libraries are those of the main checkout's `jniLibs`, unchanged.

**On the development machine, Gradle strictly offline:**
- `testDebugUnitTest`: **159 tests, 0 failures** (150 for 1.2.5). The 9 new ones are in `CastRoutingTest`: path choice, chip check, DSP path, profile-to-pack lookup, catalog pins, QAIRT pins.
- `lintDebug`: **0 errors, 8 warnings.** The eighth, `ObsoleteSdkInt` on `mipmap-anydpi-v26`, comes with 1.2.6's icon.
- Debug and instrumentation APKs build.
- The APK carries the four QAIRT libraries with their pinned bytes.

**On the phone** (Nothing Phone (3), SM8735, Android 17): the old debug app uninstalled (owner: the app may be wiped), then 1.3.0 installed. `RankerAcceptanceTest`:
- **Provisioning:** both packs from `files/model-provision/`, through the import verifier. Both are installed, and the NPU runtime config names the APK's extracted libraries.
- **The harness book** (`book_en_12.txt`, 12 chapters, 1,206 spans):
  - the import runs in the real `:import` worker: every chapter's mentions, reconcile and chapter 1;
  - the other 11 chapters run one by one in the test process.

| | NPU pack | CPU pack |
|---|---|---|
| Import | 4.7 s | 6.7 s |
| The other 11 chapters | **10.7 s** | 65.7 s |
| Peak memory of the test process (VmHWM) | 553 MB | 1.30 GB |
| Decisions equal to Cast's replay of the same book on this phone, by candidate label | **1,206 of 1,206** | **1,206 of 1,206** |

- **NPU against CPU:** they differ on 7 of 1,206 spans, as in the replays.
- **What this shows:**
  - the NPU pack runs inside the app;
  - in the `:import` worker, `libcdsprpc.so` loads (declared in the manifest);
  - the DSP opens `libQnnHtpV73Skel.so` from the app's library folder through `ADSP_LIBRARY_PATH`.
- **FastRPC errors logged at session start, which did not stop the run:**
  - a permission error on a domain-control request;
  - `fastrpc_enable_kernel_optimizations` failed;
  - a `libdspqueue_rpc_skel` call returned `0x80000414`.

**Not run:**
- the import from a ZIP through the picker;
- the full UI flow (Settings switches, a book prepared and played);
- *The Age of Innocence*;
- energy;
- the `:import` worker's own memory;
- a phone other than SM8735.

## 1.2.6 / code 17 — an adaptive launcher icon, 2026-11-20

Work from 2026-11-17, left uncommitted on main and committed as found (owner, 2026-11-20).

- **The icon, "the shelf":** an adaptive icon (`mipmap-anydpi-v26/app_icon.xml` and `app_icon_round.xml`) with a background, a foreground and a monochrome layer (`drawable/app_icon_*.xml`), in place of the single `drawable/app_icon.xml`. The manifest names `@mipmap/app_icon` and `@mipmap/app_icon_round`.
- **`scripts/launcher_icon.py OUT_DIR`** generates the three layers, a preview sheet and the 512 px store image from one source. Its own check keeps every book inside the 66-unit safe circle.
- Nothing in `app/src` still names the removed drawable.

**Not run when committed:** no build, test or device check. The next version's build includes this change.

## 1.2.5 / code 16 — the greeting follows the hour, 2026-11-16

The home screen said "Good evening" at every hour: `greetingFor(hour)` had been left for the owner to write, who then asked for it to be written.

- **Rule (`ui/Greeting.kt`):** "Good morning" from 5 to 11, "Good afternoon" from 12 to 17, "Good evening" from 18 through the night to 4. There is no "Good night": it takes leave, and someone opening a story at two in the morning is arriving. An hour outside 0 to 23 wraps around the clock.
- `./gradlew --offline testDebugUnitTest`: **150 tests, 0 failures, 0 errors** (146 for 1.2.4). The 4 new ones are in `ScreenModelsTest`; 2 were seen failing first, 2 guard the hours that already read "Good evening".
- `./gradlew --offline lintDebug`: **0 errors, 7 warnings**, as before. Debug APK and instrumentation APK build.

**Not run:** nothing on a device for this change. The morning and afternoon greetings have not been seen on a screen; they are set in the same one-line label as the evening one.

## 1.2.4 / code 15 — the end of a long book, 2026-11-16

What changed since 1.2.3, which could not show the end of a long book or of a book that is not the open one:

- **The Conductor's own word is read.** From Conductor 1.4.0 the book's head carries `playback_ended: true` while the story stands at its end (contract branch `handoff/playback-end`, `f39bc90`; Conductor branch `handoff/playback-end`, `d5f5ee0`). A long book, opened one part at a time, is finished when its head says so; a whole book keeps the 1.2.3 rule, which its view can answer itself (`storyFinished` in `ui/Story.kt`).
- **The shelf list** shows a finished book that is not the open one as "heard to the end", for long and whole books alike, from the same head.
- **Play at the end of a long book** starts it again from its first line. Before, the button fell back to "Get the story ready to hear" and ran a preparation the book did not need, because a long book keeps no queue once playback holds no line.
- **A long book's page after preparation** showed its title line and "Chapter 1" crossed out under the chapter opener: its rows are spoken lines, which carry no role. They now take the role of their block from the book's own record, so the title stands above the opener and the heading is shown once.

The Conductor library used here was built on this machine from the Conductor branch (1.4.0): the official Rust 1.100.0 toolchain with the Android target that `scripts/build-native.sh` keeps in `.toolchain/`, NDK 27.1.12297006, `--offline --locked`, output outside every checkout. SHA-256 prefix `330df313c3159503`; same two exported symbols, same three system libraries and the same 16 KB alignment as the library it replaces (`6d9a9274a8e6c6b9`, kept aside). **The replaced library was several Conductor releases older** (it has neither character identity nor slice analysis), so this is the first time the app ran against the current Conductor.

Run on the development machine, Gradle strictly offline:

- `./gradlew --offline testDebugUnitTest`: **146 tests, 0 failures, 0 errors** (140 for 1.2.3). The 6 new ones: 4 in `ScreenModelsTest`, 2 in `ReadingModelTest`; 5 were seen failing first, 1 guards "not known to be finished".
- `./gradlew --offline lintDebug`: **0 errors, 7 warnings**, as before.

Run by hand on a throwaway emulator (API 37 image, created and deleted for this; every call pinned to its serial), with the system voice and **no voice pack or download**:

- **A long book** (title line, a first chapter of 72 sentences, a short second chapter; 77 lines planned in windows of 64, 10 and 3): imported, prepared, played to its end. The player then read "The end of the story · Play to hear it again" with a Play button, and the shelf "Shall we hear it again?", still after the app was restarted. Play started it again from chapter 1 and the screens went back to "is speaking" and "Shall we go on?"; the second end brought the finished state back. The Conductor's stored state was copied off and read: all three windows adopted, no line held, the last chapter heard through.
- **A short whole book** with the same library: imported, prepared, played to its end, finished state as in 1.2.3.
- **The shelf list**: with either book open, the other read "heard to the end".
- **The long book's page** after preparation: title line, then "Chapter 1" once, then the text.

**The app's instrumentation classes, old Conductor library against new**, same emulator, app data cleared before each run, the five classes that need a neural pack or a private book left out: **94 tests, 76 pass, 6 skipped by their own opt-in, 12 fail, with each library; the same tests in each list.** No test tells the two libraries apart. The 12 that fail with both:

- 8 in `ReleaseFlowTest` require a device with no network ("Release run must remain offline"); the emulator was online.
- 1 in `LazyPlanningAcceptanceTest` requires the English neural pack.
- 3 in `NativeIntegrationTest` (`backgroundPreparationExportsSchemaConformantArtifacts`, `workerPreparesAllChaptersAndAdoptsActualSpeech`, `frenchSampleRetainsEveryAdoptedTake`) fail on what the emulator's system voice produced. The third fails with a different message under each library. Their cause was not looked into.

**Seen and not changed:**

1. The preparation status file keeps "64 of 77" after the later windows are prepared; the audio was all there.
2. Contents shows a finished long book's chapters as "ready", not "heard": its view does not say, chapter by chapter, what was heard.
3. Pressing "prepare" on a book whose system voice has changed since (the emulator's speech engine updated itself during the run) stops with "The system voice engine changed since this book was prepared". Playing what is already recorded still works.

**Not run for this build:** the five instrumentation classes that need a neural pack or a private book, anything on a phone, a French book, a real novel.

## 1.2.3 / code 14 — the end of a story, 2026-11-16

What changed since 1.2.2, both found by playing a real book to its end:

- **A story heard to its end says so.** The shelf reads "Shall we hear it again?", "Heard to the end." and "Hear it again"; the reading page's player reads "The end of the story · Play to hear it again"; Contents shows the last chapter as heard instead of "you are here". Before, a finished story looked like one never started ("Shall we begin?", "Not ready yet").
  - Cause, read in the Conductor's source: when the last line of the last chapter is heard through, the Conductor clears the saved place (`advance_playback`), and it does not publish its own "completed through" mark. The screens took "no saved place" to mean "never started".
  - Rule (`heardToTheEnd` in `ui/Story.kt`): no place is saved, the last line read aloud was heard through, and no later chapter is still waiting for its script. Lines skipped on the way do not count against the end. It is read from the book's own state, so it holds after the app restarts.
- **The book's title line is no longer crossed out.** Once a chapter is planned, text that is never read aloud is reported as not included, like a line the listener left out, and the title line above "Chapter 1" was drawn struck through. What the book sets aside before a chapter's heading is now shown plain.

Run on the development machine, Gradle strictly offline:

- `./gradlew --offline testDebugUnitTest`: **140 tests, 0 failures, 0 errors** (127 for 1.2.2). The 13 new ones are 9 in `ScreenModelsTest` and 4 in `ReadingModelTest`; 7 were seen failing on their assertions first, the other 6 guard the cases that must stay "not finished".
- `./gradlew --offline lintDebug`: **0 errors, 7 warnings**, as before. Debug APK and instrumentation APK build.

Run by hand on a throwaway emulator (API 37 image, created and deleted for this; every call pinned to its serial). **No voice pack and no download:** "Neural narration for new English books" was switched off in Offline models, so the book was prepared with the emulator's own system voice.

- A two-chapter text with a title line: imported, prepared (5 of 5 passages), played to the end.
- At the end: the reading page, the shelf and Contents read as described above, in day and night. After force-stopping and reopening the app, the same. Pressing Play starts the story again and the screens go back to "is speaking" and "Shall we go on?"; at the second end they say "heard to the end" again. No crash in the log.
- The title line is shown plain after preparation.
- `BookTitleAcceptanceTest` **1 test, OK**; `ReadingViewsAcceptanceTest` **4 tests, OK** on this build.

**Limits of this change:**

1. **(Lifted in 1.2.4 with Conductor 1.4.0.) A long book does not get the finished state.** A book with a chapter of more than 64 passages is opened one part at a time, and that view does not say whether the last line of the book was heard. Such a book still looks never started after its end. The fact exists inside the Conductor; publishing it in the book's head is a Conductor change and needs a rebuilt Conductor library for Android.
2. (Lifted in 1.2.4.) For the same reason, **a finished book that is not the open one** still reads "not started" in the shelf list.
3. Someone who jumps into the middle of the last line and hears only its end reaches the end without the last line counting as heard through; the story then still looks never started.

**Seen and not changed:** a book that was prepared but never played already reads "Shall we go on?" and "Continue the story", because the Conductor gives it a place as soon as its first chapter is planned.

**Not run for this build:** `PlaybackAcceptanceTest` and `WindowPlaybackAcceptanceTest` (they require the neural voice pack, which was deleted with the earlier emulator), the other instrumentation classes, anything on a phone.

## 1.2.2 / code 13 — the title seen with a real book, 2026-11-16

What changed since 1.2.1, all found by running a real import:

- New imports pin Document **1.3.0** (they pinned 1.1.0). A request pinned lower gets no title and no title-line rule whatever library is installed, so 1.2.1 could never have shown a title. The bundled Document library must now be 1.3.0 or later; an older one refuses the profile.
- The reading page puts what stands before a chapter's heading before that chapter's opener, and no longer prints the heading twice. It decides by the block's role (set aside or not), because before a chapter is prepared every row counts as included. This also covers an EPUB title page.

The Document library used here was built on this machine from `handoff/text-title` (`63a96d4`, Document 1.3.0): compiled as a static library by the official Rust 1.99.1 compiler in the local `rust:1.99-trixie` container with the downloaded `rust-std-1.99.1-aarch64-linux-android` (SHA-256 checked against the publisher's), then linked with NDK 27.1.12297006. SHA-256 prefix `031ddf396dbc0881`; same three exported symbols, same system libraries and same 16 KB alignment as the library it replaces (`dc3a5e8a198eb10e`, kept aside, not deleted). It is untracked like the others. The other six libraries are unchanged.

Run on the development machine, Gradle strictly offline:

- `./gradlew --offline testDebugUnitTest`: **127 tests, 0 failures, 0 errors** (123 for 1.2.1; the 4 new ones are in `ReadingModelTest`, and `VoiceRoutingTest` changed its expected Document version; each was seen failing first).
- `./gradlew --offline lintDebug`: **0 errors, 7 warnings**, as before. Debug APK and instrumentation APK build.

Run on a throwaway emulator (API 37 image, created and deleted for this; every call pinned to its serial; no Gradle `connected*` task), with the new library:

- `BookTitleAcceptanceTest` (imports a text through the native processors): **fails** on a build that pins Document 1.1.0 (title empty) and **passes** on this build: the book's title is "The Lamp Keeper", its chapters are "Chapter 1", "Chapter 2", "Chapter 3", and the book record, the shelf summary and the reading artifact all carry the title.
- `ReadingViewsAcceptanceTest`: **4 tests, OK** on this build.
- Seen on screen, day and night (captures in the architecture repository, `docs/architecture/reviews/assets/2026-11-16-book-title/`): the shelf and the cover say "The Lamp Keeper"; the contents page names the book and lists three chapters; the reading page shows the title line, then "Chapter 1" once, then the text. A book imported under a name with no title line of its own still shows that name.

**Not run in that session:** preparation and playback (they need a voice pack; run later the same day, below), the other instrumentation classes, anything on a phone. **Seen and not changed:** the title line sits close under the top bar of the reading page; a chapter's name on the line below "Chapter 1" ("The Harbour") is still shown and read as an ordinary sentence.

### Preparation and playback with the English voice pack, 2026-11-16 (same build, no code change)

Run by hand through the app's own screens on a second throwaway emulator (API 37 image, 4 GB of memory, started without a window and without host audio, created and deleted for this; every call pinned to its serial). The owner approved this one download; the French pack and the character-understanding pack were not downloaded.

- **Voice pack.** Settings, Offline models, English neural voices, Download. The app fetched the seven pinned files from the pinned Hugging Face revision in about one minute and checked each against its SHA-256: "Installed and verified · 145.3 MB · ready offline" (145,295,768 bytes).
- **Import.** Add a story, Choose a file, `the-lamp-keeper.txt` (2,270 bytes) through the system file picker. The reading page opened with the title line, "Chapter 1" once, then the text.
- **Preparation.** The headphones button, then about two minutes: 60 of 60 passages, "Ready to listen". No error.
- **The recordings.** All 60 playlist entries were copied off the emulator and checked on the development machine: every file matches its SHA-256 and byte length; mono, 16 bit, 44,100 Hz; frame counts equal the playlist's; 174.4 seconds in all; loudness (RMS 0.036 to 0.074 of full scale, peak at most 0.62) and pace (6 to 18 characters a second, median 11) are those of speech, none silent, none clipped. **Not checked:** that the words spoken are the words written. Nobody listened and no speech recogniser was run.
- **Playback.** Play. The media session reported "The Lamp Keeper", playing, and moved through all 60 passages in order, then stopped by itself after the last. The page followed the voice (the line being spoken is marked, the page scrolled into chapters 2 and 3). No crash in the log.
- **Automated, with the pack installed:** `PlaybackAcceptanceTest` **4 tests, OK**; `WindowPlaybackAcceptanceTest` **4 tests, OK**.

Found by this run, not changed:

1. **A story heard to its end looks like one never started.** After the last passage, the reading page says "The storyteller speaks next · Not ready yet", and the shelf says "Shall we begin?", "Chapter 3", "Not ready yet." and "Begin the story", although all 60 passages are recorded and were heard. Pressing Play starts the book again from its first passage, and "Two minutes ready" returns. Read in the code: ready audio is measured from the listener's place onwards (`ReadyAudio.of`), and at the end nothing lies ahead, which gives "Not ready yet"; the shelf says "begin" when the snapshot holds no saved place (`StateReader.savedLineId`). Why no saved place is found after the last passage was not established before the emulator was deleted. There is no "finished" state in the screens' models.
2. **Chapter headings are not spoken.** The playlist has no "Chapter 1", "Chapter 2" or "Chapter 3"; the voice goes from the end of one chapter straight to the next chapter's first line. The title line is not spoken either, which is what front matter is for. Silent headings are what the code has always done (the architecture report already says so); this run is the first time it was heard in order, and a listener gets no audible sign that a chapter has changed.
3. While the pack downloads, its button reads "Resume download".
4. The notification prompt appears on the first press of the headphones button; it was declined, and preparation and playback worked without it.

**Still not run:** anything on a phone; a French book (needs the French pack); character understanding (needs its pack); the other instrumentation classes.

## 1.2.1 / code 12 — the book's own title, 2026-11-16

What changed: a book is called by the title its own text gives (`reading_book.title`, contract proposal `582a055`), and by its file name without extension when the text gives none. The import keeps the title in the book record; the shelf, the contents page, the story settings and the playback notification show it. Nothing else changed.

Run on the development machine, Gradle strictly offline, in the worktree at this commit:

- `./gradlew --offline testDebugUnitTest`: **123 tests, 0 failures, 0 errors, 0 skipped** (120 before; the 3 new ones are in `ScreenModelsTest`, two of them seen failing first).
- `./gradlew --offline lintDebug`: **0 errors, 7 warnings**, the same seven as for 1.2.0.
- `./gradlew --offline assembleDebug assembleDebugAndroidTest`: both build.

Run on a throwaway emulator (API 37 image, created for this and deleted afterwards; every call pinned to its serial; no Gradle `connected*` task):

- `ReadingViewsAcceptanceTest#theBooksOwnTitleIsKeptInTheReadingViewAndInTheBookSummary`: **fails** on a build without the reading-view change ("No value for title") and **passes** on this build.
- The whole class `ReadingViewsAcceptanceTest`: **4 tests, OK**. One of them imports a text through the native processors, so the import still works with the title field added to the book record.

**Not shown, and why:** a real book appearing under its own title. The native libraries in `jniLibs` are the same prebuilt, untracked files as for 1.2.0. Their Document library writes no title; with it every book still shows its file name, which is the fallback path. (Corrected in 1.2.2: this entry first said that library was Document 1.2.0. It is older: it has no block-language code at all. Its exact version is still not established.) Seeing "The Lamp Keeper" on the shelf needs `libwhisperbook_document.so` rebuilt from Document 1.3.0 (`handoff/text-title`, `63a96d4`), and the Rust standard library for `aarch64-linux-android` is not installed on this machine. No other instrumentation test was run, and nothing was run on a phone.

## 1.2.0 / code 11 — merge and designed interface, 2026-11-16

This section records only what was run for 1.2.0. **None of the device results below were re-run**, and nothing here is an acceptance claim for the app with its native processors.

What changed: `handoff/take-check` (`2b90256`) was merged into the 1.1.0 snapshot (`1d89258`), and the single-composable interface was replaced by the designed one in `ui/` (see README, Interface). The plumbing is unchanged apart from that merge.

Run on the development machine, Gradle strictly offline, in the worktree at this commit:

- `./gradlew --offline testDebugUnitTest --rerun`: **120 tests, 0 failures, 0 errors, 0 skipped**. That is the 52 tests of the 1.1.0 snapshot, the 16 the merge brought (`AudioScreeningTest` 8, `VoiceReadingPolicyTest` 8) and 52 new ones for the screen builders, navigation and theme contrast.
- `./gradlew --offline lintDebug`: **0 errors, 7 warnings**, all in code this work did not touch (ChromeOS ABI, custom trust manager, exported service, data extraction rules, usable space ×2, KTX).
- `./gradlew --offline compileDebugAndroidTestKotlin`: succeeds.
- `./gradlew --offline assembleDebug`: succeeds. The four processor libraries and three runtime libraries are build outputs that git does not track and are **absent from this worktree**, so this APK contains only the JNI bridge and cannot prepare or play a book.

Looked at on an emulator (AVD `Pixel_10_API_37`, 1080×2424, started headless for this purpose; no phone was used):

- The five designed screens in day and night, drawn by the debug-only `ui.PreviewActivity` from an **authored sample story** through the same builders the app uses. Text was also checked at font scale 1.6 for clipping.
- The real `MainActivity` without the native processors: Your stories with an empty library, Add a story, Settings, Offline models, and a sample import that fails with the bridge's own "Native document processor is not installed", shown on Your stories with Try again.
- The APK for these runs was built with a different application id (`…debug.uipreview`) so that the retained data of the earlier candidate on that AVD was not replaced; it was uninstalled afterwards.

A real import, later the same night, on a throwaway emulator (AVD created for the run from the installed API 37 image, port 5562, deleted afterwards; `Pixel_10_API_37` had too little free space for this APK and nothing on it was removed; no phone and not `emulator-5556`):

- The seven native libraries were copied, unchanged, from the main checkout's untracked `jniLibs` into this worktree's untracked `jniLibs`. Their versions were **not established**; the first sixteen hex digits of their SHA-256 are Document `dc3a5e8a198eb10e`, Cast `a8cf61f54ae5e00e`, Voice `a6f140a3ce28b2b2`, Conductor `6d9a9274a8e6c6b9`. No model pack was installed.
- A 428-word authored text file with three chapters was imported through Add a story and the system file picker. The import succeeded and opened the reading screen with the real text; Contents listed four entries (a leading one titled "Document" that holds only the title line, then the three chapters), all "not ready yet"; the people listed only the storyteller; Your stories showed the book with "Begin the story", in day and in night. No crash in the log.
- Tapping listen asked for the notification permission (declined) and then showed the "needs voices" message, which still carried the earlier wording ("Open Models…"). Its wording was changed in this commit; behaviour is unchanged.
- Seen and **not changed**: the book is named after its file (`the-lamp-keeper`), not after the title in the text; the leading "Document" entry is counted as chapter one; tapping a line before any audio exists opens nothing.

Not run for 1.2.0:

- Real preparation and real playback: they need a voice pack, and no download was allowed. The pace control, hearing a person's voice, the speaker sheet on a real line and every undo therefore remain exercised with sample state only.
- Any instrumentation test. `ProgressiveAcceptanceTest` and `ReleaseFlowTest` drive the interface by its labels in a few places; those labels were updated to the new interface and compiled, **not run**.
- Anything on a phone.
- The Kotlin formatter (`scripts/format-kotlin.sh`): its pinned jar is not on this machine and downloads were not allowed.

## 1.1.0 / code 10 candidate — the candidate this work started from

This is an **uncommitted local candidate, not a completed release**. Executable source is frozen on top of Android checkpoint `d62fcd9` (1.0.3 / code 9). All **44 JVM tests**, instrumentation Kotlin compilation and Android Lint pass. Candidate10 APK SHA-256 is `9d987e212c80f78d04fc51f434466221223e461b957bc0acc15aca501ab2f47f`; its test APK is `3e18d4e9264a155f76d90bd0392fc4399df836a47ef811e71400058a99933686`. Its independently verified native cohort is Document 1.1.0 `50ec49d`, Cast 1.0.2 `46852a1`, Voice 1.1.0 `936928d` and Conductor 1.1.6 `39c5492`. The `1.1.0-windows-8` source-free bundle manifest SHA-256 is `761d1f7fb161074b2bca30758cd50d738daf0f2ef2ff7c2494e1e54e4c9eaa7b`. Core's 125 tests and source audit, plus the integration owner's 29 host cases, pass. Native cohort and APK alignment checks remain separate from Android runtime acceptance. Candidate10's native-reader and fresh first-speech gates are currently running; these component results do not establish its final latency or phone acceptance.

The large-book import gate passed on the emulator: the explicitly staged private PDF retained all **2,390 source pages**, including its final page, as **one book with 36 original chapters**. The immutable ReadingBook is about 25.42 MiB with 39,923 blocks and 80,366 source-map entries; its first chapter has 75,117 utterances, which motivated bounded Script windows. The private source and its text are not committed. A synthetic 2,390-page progress/cancel/retry fixture passed on the preceding `fdd` candidate in 145.264 JUnit seconds, preserving an existing saved book and its takes. This is a functional result, not an import-speed benchmark or support for arbitrary PDF size. Extraction uses internal 32-page/1 MiB batches and still completes whole-book preparation before opening; the former 2,000-page cap is removed without changing the artifact-size/storage guards.

The Android reader no longer materializes full source maps for ordinary reading, persistence or ticks. It keeps an explicitly private reading view and original full artifact refs; correction anchors stream the selected original mapping at its current reading identity. Conductor native calls and Java decode are serialized per process, and hosts weakly share a verified immutable reading view by its complete reference. Script windows and read queries retain bounded pages: at most 64 rows and a 128 KiB complete native response envelope. Exact per-placement Script refs feed ordinary Voice 1.1 operations. Private character-summary pages skip evidence bodies while preserving complete CAS artifacts. A numeric diagnostic proved that full pre-Script observations after Cast acceptance caused repeated approximately 70.39 MB Java allocation failures; UI callers now explicitly request a bounded private view even while native mode is `whole`. Legacy workers retain their complete snapshot format. UI observation also skips past event history it does not consume; the full public observer is unchanged. No filtered UI object is published as a portable artifact, and no large-heap flag or longer acceptance deadline was introduced.

Earlier candidates passed shared-view identity, correction/provenance, concurrency, grant-discovery, window-basis registration and real bounded authority fixtures. Candidate6 with Core 1.1.4 passed all 18 reader/helper and actual MediaController cases in 55.614 JUnit seconds, including ordinal 63→64 and distant 319→320 refill, excluded chapters/passages, exact-take heard ranges and missing-prefix barriers. The finish-current case uses a five-second authored tone and retains the simultaneous sounding/native-active precondition, exact full heard range and far-window exclusion assertions. It exposed and then verified Core's correction to the `finish_current_utterance` projection for an active excluded passage; render identity remains unchanged. Candidate8 passed all three native Script-window cases, including zero-Script bounded Cast/reading views and chapter 80 priority beyond a 64-row page. Its actual small-book legacy preparation/restart/priority fixture passed in 135.622 JUnit seconds. These later runs use a new emulator with a 12 GB data filesystem, 6 GB RAM, a 192 MiB Java heap limit and 16 KiB pages; elapsed times are functional-run evidence, not comparable latency benchmarks.

Pre-Voice display publication is deferred until actual take adoption, while the native head and work queries stay fresh. Quiet preparation uses a five-second UI head cadence with 500 ms lightweight status/highlight updates; commands, scope changes, completion, newly ready takes and sounding playback force fresh reads. Phase and timestamp noise do not reset that guard. Controlled-clock regressions check actual query counts both before the first Script and in window mode. Core 1.1.6 additionally removes measured duplicate dense Reading DOM allocations and reuses fresh verified immutable proofs without changing public inputs. Its tests/audit are component evidence; Android large-book acceptance remains the decisive gate.

The fresh-authority first-speech helper creates a new book through public commands from the measured book's immutable refs, preserving the original book and its takes. It requires empty Cast/Script/take state before the timed run, uses **fast local Cast plus actual Supertonic 3 narration**, and retains the original **150-second first-take / 180-second outer** bounds. Previous attempts exceeded the first-take deadline. One produced a genuine 44,100 Hz, 238,845-frame neural take, but its retained heard range was only `[0,43703]`; that does **not** prove complete playback. Candidate9's large-book run was killed for native memory pressure during Cast/adoption, prompting Core 1.1.6's allocation fix. Candidate10's fresh deadline and full-frame heard proof are pending. Separate diagnostic runs with timing enabled are not acceptance runs and do not extend either strict bound.

Candidate9 with Core 1.1.5 passed the small authored **offline English/French Qwen → Supertonic/Piper → Media3** fixture in **543.555 JUnit seconds** (547.869 seconds including host collection), APK SHA-256 `ea20a505893b004b88b7f53c9f9b0dccaf069b17276a11a9df48417bfa9a5deb`. Both language markers confirm real local Cast and Voice execution, offline checks and exact full heard coverage for all four takes per language. The authored French reader and active-sentence highlighting were visually inspected; global model selections were restored byte-for-byte. This is emulator functional evidence on candidate9, not a candidate10 or physical-phone result, general attribution-accuracy result, or perceptual voice-quality score. The phone retains candidate4; wireless ADB is unavailable and current phone acceptance awaits reconnection. No phone result is inferred from the emulator run.

The pinned experimental neural classifier rejects chapters with more than **1,024 dialogue spans** or **32 scoped candidates** before inference. The measured large chapter has 27,598 dialogue spans and 76 used candidates, so the large-book gate is deliberately not a neural-Cast claim. Models now explains the short-chapter/small-cast scope; typed `resource_exhausted`/`limit_exceeded` import failures advise explicitly turning off neural character proposals and retrying with fast local analysis. Stored defaults and existing pinned profiles are unchanged, and there is no silent fallback. Small-book Qwen/EN/FR neural evidence below retains its original version/device scope.

## Historical acceptance

The sections below record creation-time state and later checks for earlier versions. Their installed-version, deferral and worker-state statements are historical, not the current candidate's status.

## Resumed acceptance and 1.0.2

The owner authorized app testing and physical installation again. Version **1.0.2 / code 8** is installed on the phone, with exact archived APK SHA-256 `14a9077dfaa5904715d80397f5756e087fa696b9195597884753e3bf06dd14a1`. It changes instrumentation permission setup, adds a bounded public observation export, and bumps the version; Android production code and the independently pinned processors/models remain unchanged from 1.0.1. All 29 JVM tests, instrumentation compilation, Lint and APK assembly pass. All seven released processor/runtime files remain byte-identical to the 1.0.0 native bundle; all nine packaged ELF files retain 16 KiB LOAD alignment and APK zip alignment passes.

The exact 1.0.1 APK passed the strict physical English/French Qwen → Supertonic/Piper → Media3 fixture in 214.931 seconds. Expected Alice attribution includes source evidence, every adopted WAV is 44,100 Hz, and actual playback credits all four exact takes per language. The fixture asserts `activeNetwork == null` before and after both languages. Wi-Fi was disabled; the phone service did not establish a disabled mobile-data switch, so this is evidence of disconnected operation, not proof that both settings were off. Network and screen settings were checked against their original values after the run. A host collector initially mistook missing-file stderr for a timeout marker; the actual JUnit result and scoped logs pass, and the remote timeout marker was absent. Raw evidence and the collector correction are retained separately.

Fourteen distinct emulator cases pass: chapter-priority preservation, four real playback/seek/replacement cases, three progressive chapter/recovery cases, and six reader/import/correction/profile regressions. The first sequential progressive case and the reader/playback cases passed on 1.0.1. A notification permission dialog blocked the initial Start here and retry fixtures; their strict assertions pass on 1.0.2 after permission setup, in 108.199 and 144.338 seconds. Production chapter logic was unchanged by this test correction. English/French binary EPUB/PDF cases, actual furniture read-back, correction and Undo, cold resume, explicit speaker acceptance, initial import death/retry, abbreviation timing and legacy-profile retention all pass.

French reader and active sentence highlighting were visually inspected on the phone. The phone later returned to another app, and further phone UI interaction stopped. Original model defaults were restored byte-for-byte; a public Conductor observation confirms that the French profile and all four selected takes remain unchanged. No inference worker remained active.

Emulator UI acceptance passes for actual SAF English PDF, French EPUB and authored two-chapter plaintext imports. Visible text correction and Undo restore the original text and take while retaining unrelated audio. Independently switching English and French new-book defaults off preserves each existing profile and selected takes; real playback completes both takes per fixture. Both defaults are restored on. A future-only Bob remains hidden in chapter 1; cancelling the reveal warning preserves hiding, explicit reveal shows him, and reopening hides him again. The final public cursor stays paused on chapter 1's Alice quote; no chapter 2 passage is complete. Models, pinned voices, correction history and active highlighting were visually checked, and all sixteen retained emulator UI PNGs were viewed. The first metadata export interrupted active preparation; the visible retry succeeded, and its partial checkpoint is retained. Exact public observations, assertions, checksummed screenshots and runtime logs live in the integration acceptance record. Historical sections below retain their creation-time scope.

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
