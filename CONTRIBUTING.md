# Участие в разработке

SpeechNotes — заметки для Android с локальным распознаванием речи и локальным ИИ. Спасибо за интерес к проекту.

## Как сообщить об ошибке

Оформляйте ошибки через шаблон «Сообщение об ошибке» (закладка Issues → New issue): опишите шаги воспроизведения и ожидаемое поведение, приложите лог, укажите версию приложения, версию Android и модель устройства. Идеи и вопросы до создания issue — в Discussions.

## Окружение

- JDK 17
- Android SDK Platform 37.1, NDK 27.3.13750724, CMake 3.22.1
- Rust с target `aarch64-linux-android`

## Сборка

```bash
rustup target add aarch64-linux-android
./native/telegram-tinyasr-probe/build-arm64.sh   # клонирует tinyasr @70dc7786 и tinylid @5fea3f09, собирает .cache/libtinyasr.a; нужны ANDROID_NDK_HOME или ANDROID_HOME
./native/droidocr-ncnn/fetch-libs.sh             # ncnn + opencv-mobile arm64-v8a (SHA-256 закреплён)
./gradlew assembleRelease -PtinyAsrCmakeVersion=3.22.1
```

Готовый APK: `app/build/outputs/apk/release/app-release-unsigned.apk` (release не подписывается в gradle — подпись вручную). Другая версия CMake — через `-PtinyAsrCmakeVersion=<версия>` или `cmake.dir` в `local.properties`. Нативных бинарников в git нет: их приносят скрипты в игнорируемый `.cache/`.

## Тесты

```bash
./gradlew testDebugUnitTest -PenableTinyAsr=false -PenableOcr=false
```

Юнит-тесты (JUnit 4) идут на чистой JVM, эмулятор не нужен; флаги отключают требование prebuilt-библиотек.

## Изменения интерфейса

Дизайн-конвенции проекта описаны в [AGENTS.md](AGENTS.md). После любого изменения UI: собрать, проверить сценарий на устройстве и прочитать logcat (`FATAL EXCEPTION`, предупреждения и ошибки приложения) — регрессии часто видны только там.

## Коммиты

Сообщение коммита — на русском, в одну строку, с сутью изменения.

## Лицензия

Проект распространяется по лицензии MIT; вклад принимается на тех же условиях.
