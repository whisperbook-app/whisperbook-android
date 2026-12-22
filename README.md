<img src="docs/assets/repository-icon.png" width="112" height="112" alt="" align="right">

# Whisperbook Android

An experimental Android reader that turns your books into audio. Import text, EPUB or PDF from a file, or bring in a book from an HTTPS link. The app prepares the book, builds spoken takes and plays them with Media3. Offline narration uses installed voice packs.

## From import to listening

![Android workflow from a book file or HTTPS link through preparation, speaker analysis and chapter narration to Media3 playback.](docs/assets/workflow.webp)

<details>
<summary>Workflow in text</summary>

1. **Import the source.** Select a file or paste an HTTPS link.
2. **Prepare the reading text.** Document extracts chapters and reading blocks.
3. **Analyze the dialogue.** Cast proposes characters and speakers.
4. **Plan a selected chapter.** Conductor turns accepted choices into a script.
5. **Render and adopt takes.** Voice renders audio. Conductor accepts each take.
6. **Play with Media3.** Listen while more selected chapters are prepared.

</details>

The Kotlin/Compose app calls Document, Cast, Voice and Conductor through JNI and their C ABIs. The import, preparation, model setup and playback services have separate responsibilities. An optional [paired Companion](https://github.com/whisperbook-app/whisperbook-companion) can handle selected Document, Cast or Voice work for an import.

## Build and test

Requires JDK 17, Android SDK 36, NDK 27.1.12297006, CMake 3.22.1 and the four ARM64 processor libraries in `app/src/main/jniLibs/arm64-v8a/`.

Use Voice 2.2.2 for the ARM64 Voice library in this build. Its Phonon profiles treat the vendor config and tokenizer as opaque model assets. When using Companion for narration, pair with a server built with matching Voice capabilities.

| Task | Command |
|---|---|
| Install verified native artifacts | `python3 scripts/install-native.py RELEASE_DIRECTORY/manifest.json --sha256 TRUSTED_MANIFEST_SHA256` |
| Install optional QAIRT libraries | `python3 scripts/install-qairt.py --from DIR [DIR ...]` |
| Build debug and test APKs | `./gradlew :app:assembleDebug :app:assembleDebugAndroidTest` |
| Run tests on a device | `./gradlew :app:connectedDebugAndroidTest` |

The [Gradle file](app/build.gradle.kts) records the app version. The debug package is `com.whisperbook.modular.debug`. [Verification](VERIFICATION.md) ties results to specific builds and devices. See [Design](DESIGN.md) for the UI and the [journal](docs/journal.md#build) for local native builds.

## Models and network access

- In Settings → Offline models, you can download Supertonic 3 and Phonon English over pinned HTTPS. To add Phonon French, get the model files from Gradium, accept the license in the app, and import a ZIP of the pinned files. The app verifies each file by SHA-256. French Piper voices are available through a signed plugin.
- The Companion tab browses the paired server’s catalog. Installs require server opt-in. The app asks you to accept the license for each gated download. Packs marked CLI import are managed on the server.
- Optional Cast packs support speaker attribution. Model availability depends on the selected pack and device.
- An HTTPS link import fetches its source from the network. A paired Companion receives source bytes or book text needed by the stages you enable for that import. Deleting the story on the phone requests deletion there too.
- Diagnostics stay on the phone unless you enable sending to the paired Companion. The NPU model request opens a draft in your mail app.

Whisperbook is a personal experiment built with help from Claude Code and Codex. Source is [MIT licensed](LICENSE). See [third-party notices](THIRD_PARTY_NOTICES.md) for separate model and runtime terms and distribution constraints. The project is source-only.
