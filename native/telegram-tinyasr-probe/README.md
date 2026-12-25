# tinyasr Android arm64 probe

This directory is an isolated build/download probe. It does not vendor model
weights or tinyasr source and does not change the Android app.

## Status

The upstream tinyasr C API documents `aarch64-linux-android` as a supported
cross-compilation target. The build script below produces a static Rust
library for `arm64-v8a` when Rust's Android target and the Android NDK are
installed. Host compilation and real-model smoke recognition have passed on
macOS arm64; Android cross-compilation is pending completion of the NDK
installation in this workspace.

## Build prerequisites

- Rust toolchain installed with rustup
- Android NDK r27 or newer, installed through Android Studio or `sdkmanager`
- `ANDROID_NDK_HOME` set to the NDK version directory (or `ANDROID_HOME` set
  to the SDK root containing `ndk/`)
- Network access to GitHub raw content for model downloads

Run:

```sh
rustup target add aarch64-linux-android
./native/telegram-tinyasr-probe/build-arm64.sh
./native/telegram-tinyasr-probe/fetch-models.sh
```

The build output is placed in this directory's ignored `.cache/` folder:

```text
.cache/libtinyasr.a
.cache/models/en-ru-uk.tzf
.cache/models/silero_vad.onnx
```

The source revision is pinned to `e20edf8ddb7e5b29e5565ad5bbf35b15285e59f0`
(2026-12-19), the last upstream revision with the multilingual session API
(langs CSV + start_lang + `language` events); the single-language rework after
it would break the app's language architecture. tinylid is merged into the
tinyasr crate since `4e02e90`, so the single static library carries both
`tinyasr.h` and `tinylid.h`, and the model `tinylid.bin` (78 languages) comes
from the same tree's `models/`.
The sample ASR pack is the public en/ru/uk int4 model. The gzip downloads and
their SHA-256 values are pinned in `fetch-models.sh`; the script decompresses
only after the checksum passes.

## Integration boundary

The Android app calls the C API from a small JNI bridge, passing model/VAD bytes
to `tinyasr_load`, then use `tinyasr_session_new`, `tinyasr_session_push`,
`tinyasr_session_finish`, and `tinyasr_session_free`. Keep inference on a
worker thread and pass mono float PCM at 16 kHz. The JSON session events are
commits, replaceable partials, language changes, and end-of-utterance scores.
The tinyasr model loader copies input bytes; session objects are single-threaded.
Use the pinned header: current `tinyasr_session_new` has a `low_cpu` argument
after `beam`; the older Telegram guide shows a five-argument signature.

## Host smoke run

On macOS/Linux, run the real model against an existing 16 kHz mono PCM16 WAV:

```sh
./native/telegram-tinyasr-probe/smoke-host.sh /path/to/clip.wav ru
```

The runner compiles the pinned C API static library for the host, converts the
WAV to mono float PCM, feeds 320 ms chunks, then prints event JSON and the
final language. Confirmed in this workspace:

- Russian sample: final text `Сегодня хорошая погода, это моя первая голосовая заметка.`
- English sample: final text `Hello, I am recording a voice note on this Android phone. The weather is nice today, I need to remember to buy milk and bread tomorrow.`

With `langs="en,ru,uk"`, both clips emitted `language` events and temporarily
switched to incorrect sibling languages. This is recognizer hypothesis
selection, not a stable language-ID verdict; UI code should avoid replacing
committed text and should not over-trust the provisional language event.

## Licensing

Upstream tinyasr explicitly licenses its code and model weights GPL-3.0-or-later
and says apps distributing them must publish their source. Silero VAD is MIT;
retain its copyright/license notice. The Android APK contains the tinyasr native
library; the models are downloaded at first launch. See the parent
`THIRD_PARTY_NOTICES.md` before distributing it. This probe is not a legal
determination.

The app now uses the upstream tinylid model as a separate, checksum-verified
download for language selection. tinylid's source and model were merged into the
tinyasr repository (the standalone repository is archived); both are pinned by
the build/model scripts through the tinyasr revision. The merged tree carries
tinyasr's GPL-3.0-or-later license; the model is fetched to private app storage
and is not bundled in the APK. This note does not assert redistribution rights
for the tinylid weights.

## Optional permissive language-ID candidate

`fetch-silero-lid95.sh` downloads the legacy Silero 95-language classifier
ONNX and its label/group maps to `.cache/lid-models/` from a pinned Hugging Face
revision, with SHA-256 checks. The card declares MIT; retain Silero attribution.
The model is 16.97 MB (about 16.2 MiB), and the upstream archived wiki reports
85% validation accuracy across 95 languages and 90% across 58 language groups.
It was deprecated upstream starting with Silero VAD v4, so benchmark it on the
target speech/audio conditions before adopting it. It is an alternative to
tinylid for a proof of concept, not a quality-equivalent replacement.

Integration: run ONNX Runtime's Android package, resample/capture 16 kHz mono
float speech, feed a speech-only window to the ONNX session (`input` tensor),
then map output scores with the bundled `lang_dict_95.json` and optionally
`lang_group_dict_95.json`. The original Silero example uses ONNX Runtime and
the same maps; this model is not part of tinyasr's API.

## Sources

- tinyasr: <https://github.com/dkaraush/tinyasr>
- tinyasr integration guide: <https://github.com/TelegramMessenger/Telegram-iOS/blob/master/docs/superpowers/specs/2026-11-17-speech-on-device-guide.md>
- Silero VAD: <https://github.com/snakers4/silero-vad>
- Legacy Silero LID ONNX card: <https://huggingface.co/deepghs/silero-lang95-onnx>
