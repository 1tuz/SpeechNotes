<div align="center">
<img src="assets/readme/hero.svg" width="100%" alt="SpeechNotes — Android notes with offline speech recognition and on-device AI">

[Русский](README.md) · [Web app](https://1tuz.github.io/SpeechNotes/) · ![Android](https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white) ![Kotlin](https://img.shields.io/badge/Kotlin-2.4.21-7F52FF?logo=kotlin&logoColor=white) [![License](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)
</div>

## What is it?

SpeechNotes is an Android app that turns speech and images into editable notes. Recognition, search and text operations run on the device after downloading the models.

## Web app

[Open SpeechNotes in your browser](https://1tuz.github.io/SpeechNotes/). The web edition is under development and supports local notes, audio and image import, TinyASR transcription and PaddleOCR. Models download on first use and inference runs in the browser. Live transcription, diarization and AI actions are not available yet. See [web/README.md](web/README.md) for development and current limitations.

## Screenshots

Dictation, editing, import and model management:

| Notes | Dictation | Editor | AI actions |
| --- | --- | --- | --- |
| <img src="docs/screenshots/01-home.png" width="200" alt="Notes list"> | <img src="docs/screenshots/10-dictation.png" width="200" alt="Dictation"> | <img src="docs/screenshots/04-editor.png" width="200" alt="Editor"> | <img src="docs/screenshots/15-ai-sheet.png" width="200" alt="AI actions"> |
| <img src="docs/screenshots/09-image-import.png" width="200" alt="Image import"> | <img src="docs/screenshots/16-ai-diff.png" width="200" alt="Change review"> | <img src="docs/screenshots/03-models.png" width="200" alt="Models"> | <img src="docs/screenshots/14-dictation-notification.png" width="200" alt="Dictation notification"> |

## Features

- Dictate in Russian, English or Ukrainian with intermediate text, pause and save.
- See microphone levels and the confirmed speech language; control recording from the notification.
- Recover an unfinished dictation and maintain a personal correction dictionary.
- Transcribe imported audio and video; import images from the camera or Android file picker.
- Recognize text and QR codes locally; crop and rotate images. OCR removes isolated noisy tokens with repeated letters.
- Edit Markdown and checklists, export and share notes.
- Improve with on-device AI: correct, format or shorten text, create a title or a checklist. Review proposed changes before applying them.
- Detect dates, links and contacts with system actions and reminders.
- Search by text or meaning and pin and organize notes.
- Choose the theme and recognition languages and manage models in settings.

## How it works

![SpeechNotes architecture](assets/readme/architecture.svg)

The Kotlin and Jetpack Compose interface connects local note storage to speech recognition, OCR and AI models. Native components are accessed through JNI; see the [AI documentation](docs/AI_FEATURES.md) for details.

## Audio and speaker labels

Choose the microphone or device playback (Android 10+) before recording. Approve the screen capture prompt for playback. SpeechNotes only records audio. [Android capture rules](https://developer.android.com/media/platform/av-capture) limit capture to eligible media and games whose apps permit it. Calls and protected streams may be silent.

Download the optional speaker models from the source dialog and enable speaker labels before or during a recording. The web app can also mix the microphone with shared audio. Enable audio sharing when selecting a tab or screen in a supported browser.

## Models

Dictation and transcription require a 45 MB speech download. The GitHub APK downloads [optional native engines](https://github.com/1tuz/SpeechNotes/releases/tag/engines-arm64-v1) with their models. The first Wren download is about 301 MB including its runtime. Speaker separation needs about 31 MB. Qwen and EmbeddingGemma share LiteRT. Both HY-MT models share llama.cpp. Removing the last model removes its engine.

After upgrading, tap Download on an existing model to fetch just its missing engine. Verified weights are reused. The app keeps the libraries in private storage and checks SHA-256 against values pinned in the APK before loading them. Inference works offline. To include all engines in a local APK, build with `-PbundleEngines=true`.

| Model | Purpose | Size | License |
| --- | --- | ---: | --- |
| tinyasr en/ru/uk + Silero VAD | Dictation and voice activity detection | ≈40 MB | GPL-3.0-or-later / MIT |
| tinylid | Language identification | ≈4.4 MB | Unconfirmed |
| Qwen3.5-0.8B LiteRT | Text processing | 464 MiB | Apache-2.0 |
| EmbeddingGemma 2 Text 270M | Semantic search | 165 MB | Apache-2.0 |
| PP-OCRv5 | Image text recognition | ≈30 MB | See [notices](THIRD_PARTY_NOTICES.md) |
| SpeechNotes Translate · Wren 340M INT8 | Optional translation | 300 MB download | [ELEJOAI](https://huggingface.co/ELEJOAI/Wren-Translate-340M-12L) |
| Hy-MT3 1.8B FP16 | Offline translation | 3.59 GB | [Tencent](https://huggingface.co/tencent/Hy-MT3-1.8B/blob/main/LICENSE.txt) |
| HY-MT1.5 1.8B Q4_K_M | Compact translation | 1.13 GB | [Tencent](https://huggingface.co/tencent/HY-MT1.5-1.8B-GGUF/blob/main/License.txt) |

Open **Translate** from the navigation drawer or **+**. Download speech recognition in **Local models**. For voice translation, tap **Download** next to [SpeechNotes Translate](docs/TRANSLATION.md) or download a HY-MT model. Dictation and audio transcription work without a translator. Listen translates in one direction. In Conversation, tap the microphone for the speaker’s language and pause before changing speakers. Save keeps both versions in one note. Playback requires an offline Android voice for the selected language.

## Build

You need JDK 17, Android SDK Platform 37.1, NDK 27.3.13750724, CMake and Rust with the `aarch64-linux-android` target. Configure `ANDROID_NDK_HOME` or `ANDROID_HOME`, then run:

```bash
rustup target add aarch64-linux-android
./native/telegram-tinyasr-probe/build-arm64.sh
./native/llama-runtime/build-arm64.sh
./native/wren/build-arm64.sh
./native/droidocr-ncnn/fetch-libs.sh
./gradlew assembleRelease
```

The unsigned APK is at `app/build/outputs/apk/release/app-release-unsigned.apk`; sign it with your own key before distribution. For UI development, disable native components with `-PenableTinyAsr=false -PenableOcr=false`: that build does not provide local tinyasr dictation or OCR.

## Tests

```bash
./gradlew testDebugUnitTest
```

JUnit tests run on the host without an emulator.

## Repository structure

- `app/src/main/java/com/example/speechnotes/` — app code and the `ui`, `speech`, `ai`, `ocr`, `entities` and `markdown` packages.
- `app/src/main/cpp/` — native code and JNI; `native/` — tinyasr build and OCR dependency scripts.
- `docs/` — documentation and screenshots; `assets/readme/` — graphics used on this page.
- [CHANGELOG.md](CHANGELOG.md), [CONTRIBUTING.md](CONTRIBUTING.md) and [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) — changes, contribution guidance and dependency notices.

## Contributing

Contributions are welcome; see [CONTRIBUTING.md](CONTRIBUTING.md). Please report vulnerabilities as described in [SECURITY.md](SECURITY.md).

## License

Project code is available under the [MIT license](LICENSE). TinyASR is GPL-3.0-or-later and statically linked into the APK; distributing a build carries GPL obligations, including providing the corresponding source. The license of the separately downloaded tinylid model is unconfirmed. See [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) for details and other component licenses.
