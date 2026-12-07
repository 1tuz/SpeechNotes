<div align="center">
<img src="assets/readme/hero.svg" width="100%" alt="SpeechNotes — заметки для Android с офлайн-распознаванием речи и локальным ИИ">

[English](README.en.md) · ![Android](https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white) ![Kotlin](https://img.shields.io/badge/Kotlin-2.4.21-7F52FF?logo=kotlin&logoColor=white) [![Лицензия](https://img.shields.io/badge/License-MIT-blue.svg)](LICENSE)
</div>

## Что это

SpeechNotes — приложение для Android, которое превращает речь и изображения в редактируемые заметки. Распознавание, поиск и операции с текстом работают на устройстве после загрузки моделей.

## Скриншоты

Диктовка, редактор, импорт и работа с моделями:

| Заметки | Диктовка | Редактор | AI-действия |
| --- | --- | --- | --- |
| <img src="docs/screenshots/01-home.png" width="200" alt="Список заметок"> | <img src="docs/screenshots/10-dictation.png" width="200" alt="Диктовка"> | <img src="docs/screenshots/04-editor.png" width="200" alt="Редактор"> | <img src="docs/screenshots/15-ai-sheet.png" width="200" alt="AI-действия"> |
| <img src="docs/screenshots/09-image-import.png" width="200" alt="Импорт изображения"> | <img src="docs/screenshots/16-ai-diff.png" width="200" alt="Сравнение изменений"> | <img src="docs/screenshots/03-models.png" width="200" alt="Модели"> | <img src="docs/screenshots/14-dictation-notification.png" width="200" alt="Уведомление диктовки"> |

## Возможности

- Диктовка на русском, английском и украинском с промежуточным текстом, паузой и сохранением.
- Индикация уровня микрофона и подтверждённого языка речи; управление записью из уведомления.
- Восстановление незавершённой диктовки и пользовательский словарь исправлений.
- Импорт аудио и видео с транскрипцией, изображения через камеру или системный выбор файлов.
- Локальное распознавание текста и QR-кодов; кадрирование и поворот изображения. OCR удаляет отдельные шумовые токены с повторяющимися буквами.
- Редактор Markdown, чек-листы, экспорт и отправка заметок.
- Локальные AI-действия: исправление, оформление, сокращение, создание заголовка и чек-листа. Предложенные изменения можно просмотреть перед применением.
- Распознавание дат, ссылок и контактов с системными действиями и напоминаниями.
- Текстовый и семантический поиск, закрепление и организация заметок.
- Выбор темы, языков распознавания и управление моделями в настройках.

## Как это работает

![Архитектура SpeechNotes](assets/readme/architecture.svg)

Интерфейс на Kotlin и Jetpack Compose связывает локальное хранилище заметок с распознаванием речи, OCR и AI-моделями. Нативные компоненты подключаются через JNI; подробности об AI-функциях — в [документации](docs/AI_FEATURES.md).

Для загрузки моделей нужен интернет. После загрузки распознавание и обработка выполняются локально. Микрофон используется для диктовки, уведомления — для управления записью и напоминаний; файлы выбираются системными средствами Android.

## Модели

Модели не входят в APK и загружаются по мере необходимости с проверкой SHA-256. Для полного набора требуется около 700 МБ и дополнительное место во время загрузки.

| Модель | Назначение | Размер | Лицензия |
| --- | --- | ---: | --- |
| tinyasr en/ru/uk + Silero VAD | Диктовка и обнаружение речи | ≈40 МБ | GPL-3.0-or-later / MIT |
| tinylid | Определение языка | ≈4,4 МБ | Не подтверждена |
| Qwen3.5-0.8B LiteRT | Обработка текста | 464 MiB | Apache-2.0 |
| EmbeddingGemma 2 Text 270M | Семантический поиск | 165 МБ | Apache-2.0 |
| PP-OCRv5 | Распознавание изображений | ≈30 МБ | См. [уведомления](THIRD_PARTY_NOTICES.md) |

## Сборка

Требуются JDK 17, Android SDK Platform 37.1, NDK 27.3.13750724, CMake и Rust с целью `aarch64-linux-android`. Настройте `ANDROID_NDK_HOME` или `ANDROID_HOME`, затем выполните:

```bash
rustup target add aarch64-linux-android
./native/telegram-tinyasr-probe/build-arm64.sh
./native/droidocr-ncnn/fetch-libs.sh
./gradlew assembleRelease
```

Неподписанный APK: `app/build/outputs/apk/release/app-release-unsigned.apk`; для распространения его необходимо подписать своим ключом. Для разработки интерфейса можно отключить нативные компоненты флагами `-PenableTinyAsr=false -PenableOcr=false`: такая сборка не предоставляет локальную диктовку tinyasr и OCR.

## Тесты

```bash
./gradlew testDebugUnitTest
```

JUnit-тесты выполняются на компьютере без эмулятора.

## Структура репозитория

- `app/src/main/java/com/example/speechnotes/` — приложение и пакеты `ui`, `speech`, `ai`, `ocr`, `entities`, `markdown`.
- `app/src/main/cpp/` — нативный код и JNI; `native/` — сборка tinyasr и получение зависимостей OCR.
- `docs/` — документация и скриншоты; `assets/readme/` — графика этой страницы.
- [CHANGELOG.md](CHANGELOG.md), [CONTRIBUTING.md](CONTRIBUTING.md), [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) — история изменений, участие и сведения о зависимостях.

## Участие

Предложения и исправления приветствуются: см. [руководство участника](CONTRIBUTING.md). Об уязвимостях сообщайте согласно [SECURITY.md](SECURITY.md).

## Лицензия

Код проекта распространяется по [MIT](LICENSE). TinyASR имеет лицензию GPL-3.0-or-later и статически связывается с APK; при распространении сборки учитывайте требования GPL, включая предоставление соответствующего исходного кода. Лицензия отдельно загружаемой модели tinylid не подтверждена. Подробности и лицензии остальных компонентов приведены в [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
