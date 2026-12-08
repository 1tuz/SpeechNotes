package com.example.speechnotes

import android.app.Application
import android.content.Context
import android.os.Build

/**
 * Wraps the application base context with the chosen UI language on Android 12L and below, so
 * notifications and other application-context strings follow the in-app switch. Android 13+
 * applies per-app locales through the system LocaleManager without this wrap.
 */
class SpeechNotesApp : Application() {
    override fun attachBaseContext(base: Context) {
        val language = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            AppLanguage.System
        } else {
            AppLocales.stored(base)
        }
        super.attachBaseContext(AppLocales.wrap(base, language))
    }
}
