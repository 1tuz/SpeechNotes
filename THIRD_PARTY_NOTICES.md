# Сторонние компоненты

## Локальная сборка tinyasr

- [tinyasr](https://github.com/dkaraush/tinyasr/tree/e20edf8ddb7e5b29e5565ad5bbf35b15285e59f0), библиотека и модель `en-ru-uk.tzf`: [GPL-3.0-or-later](https://github.com/dkaraush/tinyasr/blob/e20edf8ddb7e5b29e5565ad5bbf35b15285e59f0/LICENSE). Исходный код и архив модели берутся из указанного коммита; SHA-256 архива проверяет `fetch-models.sh`.
- [Silero VAD](https://github.com/snakers4/silero-vad), модель `silero_vad.onnx` из репозитория tinyasr: [MIT](https://github.com/snakers4/silero-vad/blob/master/LICENSE).
- [tinylid](https://github.com/dkaraush/tinylid), определение языка: исходный код и модель `tinylid.bin` влиты в дерево tinyasr (архивный отдельный репозиторий заморожен 2026-12-15). Модель `tinylid.bin` (78 языков) и C API `tinylid.h` берутся из того же коммита tinyasr `e20edf8ddb7e5b29e5565ad5bbf35b15285e59f0`, SHA-256 распакованного файла `fd4535843d26625a3267b5ca269e145007c62188da718672930bb409653e64bc`. Проект загружает модель отдельно в приватное хранилище по запросу пользователя и не включает её в APK. Это не подтверждает права на распространение модели tinylid.

Нативная библиотека tinyasr входит в основной `arm64-v8a` APK; веса tinyasr и Silero VAD приложение загружает при первом запуске из закреплённого коммита. Распространение APK с tinyasr требует соблюдения GPL-3.0-or-later, в том числе предоставления соответствующего исходного кода приложения и текста лицензии. Нынешний репозиторий не объявляет отдельную лицензию для собственного кода приложения.

## Перевод

- Отдельный пакет SpeechNotes Translate включает [Wren-Translate-340M-12L](https://huggingface.co/ELEJOAI/Wren-Translate-340M-12L) от ELEJOAI на базе T5Gemma 2. Веса конвертированы в INT8, таблица BPE упакована для SpeechNotes. В ZIP сохранены `wren/LICENSE`, `LICENSE_NOTICE.md`, `NOTICE`, `NOTICE.txt` и `Gemma-Terms.md`. [Gemma Terms of Use](https://ai.google.dev/gemma/terms).
- [CTranslate2](https://github.com/OpenNMT/CTranslate2) (MIT), spdlog (MIT), ruy (Apache-2.0) и cpuinfo (BSD) используются в libwren.so. Копии лицензий лежат в `assets/licenses/wren/` этой сборки.

- [llama.cpp](https://github.com/ggml-org/llama.cpp/tree/7f6ead10de4fdc3ddd5028db4de6d1dd3d8694b2) статически связан с библиотекой mtllama. Текст лицензии MIT включён в APK в `assets/licenses/llama.cpp.txt`.
- [Hy-MT3 1.8B](https://huggingface.co/tencent/Hy-MT3-1.8B) загружается отдельно в [конвертации FP16 от mradermacher](https://huggingface.co/mradermacher/Hy-MT3-1.8B-GGUF/tree/6b6982b3dedf8f2c44dd77459dac2b2c40d225b7).
- [HY-MT1.5 1.8B Q4_K_M](https://huggingface.co/tencent/HY-MT1.5-1.8B-GGUF/tree/265b2e615a7dc9b06c435dc878829ad99a512ba2) загружается отдельно из репозитория Tencent. Обе модели проверяются по SHA-256.

## Локальные AI модели

- [Qwen3.5-0.8B](https://huggingface.co/Qwen/Qwen3.5-0.8B), [LiteRT вариант mixed48_h1024](https://huggingface.co/litert-community/Qwen3.5-0.8B): Apache-2.0. Приложение загружает файл из ревизии `7c656dc9e84b135df6b702e54fbe14a05c67abb8` с проверкой SHA-256.
- [EmbeddingGemma 2 Text 270M LiteRT](https://huggingface.co/litert-community/embeddinggemma-2-text-270m-litert-lm): Apache-2.0. Приложение загружает файл из ревизии `8c9f652` с проверкой SHA-256.
- [LiteRT-LM](https://github.com/google-ai-edge/LiteRT-LM), Android runtime версии `0.20.1`: Apache-2.0.
- [pyannote segmentation-3.0 (FP32 ONNX)](https://huggingface.co/s1lvrn0/whiscribe-diarization): MIT (см. LICENSE-pyannote в репозитории модели; исходная модель [pyannote/segmentation-3.0](https://huggingface.co/pyannote/segmentation-3.0) — MIT). Файл `pyannote-segmentation-3.0.onnx` из ревизии `ed1139a` с проверкой SHA-256; общий артефакт для Android и веб-версии (INT8-конверсии не исполняются на Android ORT 1.22.0).
- [ReDimNet2 B3](https://huggingface.co/s1lvrn0/whiscribe-diarization): MIT (см. LICENSE-redimnet2). Файл `redimnet2-b3-vox2-lm.onnx` из ревизии `ed1139a` с проверкой SHA-256, общий артефакт для Android и веб-версии.

Модели разделения спикеров скачиваются приложением и не входят в APK.

## Экспериментальная модель определения языка

[Silero language detector 95](https://huggingface.co/deepghs/silero-lang95-onnx) опубликована под MIT; соответствующий загрузчик и прототип обёртки хранятся в `native/telegram-tinyasr-probe`. Модель устарела по сведениям автора публикации и не входит в APK.

## Библиотеки Android

Приложение использует AndroidX Activity, Jetpack Compose и Material 3 из репозиториев AndroidX. Их условия указаны в [AndroidX licenses](https://developer.android.com/jetpack/androidx/versions#licenses). Версии заданы в `app/build.gradle.kts`.

Иконки Material Symbols и Material Icons предоставлены Google по [Apache License 2.0](https://github.com/google/material-design-icons/blob/master/LICENSE).

- Визуализация живой аудиоволны (`app/src/main/java/com/example/speechnotes/ui/AudioWaveform.kt`, `speech/WaveformMeter.kt`) использует геометрию и потоковый паттерн [Compose AudioWaveform](https://github.com/lincollincol/compose-audio-waveform), Apache-2.0 (симметричные скруглённые спайки, поток справа налево); метр уровня (dBFS, адаптивный фон, АГС) и источник амплитуд — собственный TinyASR-конвейер, код библиотеки в APK не входит.
- [onnxruntime-android](https://github.com/microsoft/onnxruntime) 1.22.0 — MIT License, Copyright Microsoft. Нативная библиотека входит в APK.
- [org.commonmark](https://github.com/commonmark/commonmark-java) 0.32.0 — BSD-2-Clause; используются артефакты `commonmark`, `commonmark-ext-task-list-items` и `commonmark-ext-gfm-strikethrough`.
- [zxing core](https://github.com/zxing/zxing) 3.5.3 — Apache-2.0.
- junit 4.13.2 — EPL-1.0, только для тестов.

## Распознавание текста (OCR)

- PP-OCRv5 detector, East-Slavic recognizer и словарь символов основаны на моделях [PaddleOCR](https://github.com/PaddlePaddle/PaddleOCR), Apache-2.0. Модельный комплект скачивается отдельно, а не включается в APK.
- Нативная OCR-обвязка адаптирована из примера [ncnn-android-ppocrv5](https://github.com/nihui/ncnn-android-ppocrv5) и проекта [DroidOCR](https://github.com/tenshi18/droidocr), Apache-2.0.
- [ncnn](https://github.com/Tencent/ncnn) 20250916 — BSD-3-Clause.
- [OpenCV Mobile](https://github.com/nihui/opencv-mobile) 4.12.0 — Apache-2.0; архив также содержит лицензии сторонних компонентов, используемых сборкой.
