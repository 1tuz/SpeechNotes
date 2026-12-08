package com.example.speechnotes

import android.app.LocaleManager
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.LocaleList

/**
 * UI languages of the app itself; the recognition languages are a separate, content-side setting.
 * On Android 13+ the system per-app locale (LocaleManager) is the source of truth — it also feeds
 * the system "App language" setting via locales_config. On older versions the stored preference
 * drives a manual configuration wrap in [SpeechNotesApp] and MainActivity.attachBaseContext.
 */
enum class AppLanguage(val preferenceValue: String, val tag: String) {
    System("system", ""),
    Russian("ru", "ru"),
    English("en", "en"),
    Ukrainian("uk", "uk");

    companion object {
        const val PREF_KEY = "app_language"

        fun fromPreference(value: String?): AppLanguage =
            entries.firstOrNull { it.preferenceValue == value } ?: System

        fun fromLanguageTag(tag: String): AppLanguage =
            entries.firstOrNull { it.tag.equals(tag, ignoreCase = true) } ?: System
    }
}

object AppLocales {
    private const val PREFS_NAME = "app"

    fun stored(context: Context): AppLanguage {
        val prefs = context.getSharedPreferences(AppLocales.PREFS_NAME, Context.MODE_PRIVATE)
        return AppLanguage.fromPreference(prefs.getString(AppLanguage.PREF_KEY, null))
    }

    /** The locale actually in effect: the system per-app locale when the OS manages it. */
    fun effective(context: Context): AppLanguage {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val applied = context.getSystemService(LocaleManager::class.java)?.applicationLocales
            if (applied != null && !applied.isEmpty) return AppLanguage.fromLanguageTag(applied[0].language)
        }
        return stored(context)
    }

    /** Configuration override for manual (pre-Android 13) locale application. */
    fun wrap(context: Context, language: AppLanguage): Context {
        if (language == AppLanguage.System) return context
        val configuration = android.content.res.Configuration(context.resources.configuration)
        configuration.setLocales(LocaleList.forLanguageTags(language.tag))
        return context.createConfigurationContext(configuration)
    }

    /**
     * Persists and applies the chosen language. Android 13+ routes through the system
     * LocaleManager, which recreates activities on its own; older versions only store the
     * preference and return true, meaning the caller must recreate the activity.
     */
    fun apply(context: Context, language: AppLanguage): Boolean {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(AppLanguage.PREF_KEY, language.preferenceValue).apply()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val manager = context.getSystemService(LocaleManager::class.java) ?: return false
            manager.applicationLocales = if (language == AppLanguage.System) {
                LocaleList.getEmptyLocaleList()
            } else {
                LocaleList.forLanguageTags(language.tag)
            }
            return false
        }
        return true
    }
}
