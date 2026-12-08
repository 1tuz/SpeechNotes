package com.example.speechnotes.speech.languages

import com.example.speechnotes.R
import android.content.Context

/** Languages the user allowed for recognition plus the language a new recording starts in. */
data class LanguageSelection(val allowed: List<String>, val startLanguage: String) {
    /** Passed to tinyasr as "langs": "ru", "ru,en", "ru,en,uk". */
    val languagesCsv: String get() = allowed.joinToString(",")
    val single: Boolean get() = allowed.size == 1

    companion object {
        /** New installations: Russian and English, starting in Russian. */
        val DEFAULT = LanguageSelection(listOf("ru", "en"), "ru")

        /**
         * Normalises a raw selection without touching storage: orders [allowed] by [known]
         * (unknown codes are appended in the given order), falls back to [DEFAULT] when nothing is
         * allowed, and keeps [start] only while it stays allowed, otherwise the first allowed code.
         */
        fun resolve(allowed: Collection<String>, start: String?, known: List<String>): LanguageSelection {
            val distinct = allowed.filter(String::isNotBlank).distinct()
            if (distinct.isEmpty()) return DEFAULT
            val ordered = known.filter(distinct::contains) + distinct.filterNot(known::contains)
            val startCode = start?.takeIf { it in ordered } ?: ordered.first()
            return LanguageSelection(ordered, startCode)
        }
    }
}

object RecognitionLanguages {
    /** Codes documented by the pinned en-ru-uk model, in display order. */
    val KNOWN: List<String> = listOf("ru", "en", "uk")

    fun displayName(code: String): String = when (code) {
        "ru" -> "Русский"
        "en" -> "English"
        "uk" -> "Українська"
        else -> code
    }

    /** Names shown by the live language status line, written in the language itself. */
    fun nativeName(code: String): String = when (code) {
        "ru" -> "Русский"
        "en" -> "English"
        "uk" -> "Українська"
        else -> displayName(code)
    }

    fun label(codes: List<String>): String = codes.joinToString(" + ") { displayName(it) }
}

/** Thin Android-facing persistence for [LanguageSelection]; all logic is pure and unit-tested. */
class RecognitionLanguageSettings(context: Context) {
    private val appContext = context.applicationContext
    private val preferences = context.getSharedPreferences("app", Context.MODE_PRIVATE)

    /** Missing or unreadable values fall back to [LanguageSelection.DEFAULT] via resolve(empty). */
    fun load(): LanguageSelection {
        val csv = preferences.getString(LANGS_KEY, null) ?: return LanguageSelection.DEFAULT
        val allowed = csv.split(',').map(String::trim).filter(String::isNotEmpty).distinct()
        return LanguageSelection.resolve(allowed, preferences.getString(START_KEY, null), RecognitionLanguages.KNOWN)
    }

    /** Never persists an empty set: [LanguageSelection.resolve] falls back to DEFAULT instead. */
    fun save(allowed: Collection<String>, startLanguage: String?) {
        val resolved = LanguageSelection.resolve(allowed, startLanguage, RecognitionLanguages.KNOWN)
        check(
            preferences.edit()
                .putString(LANGS_KEY, resolved.languagesCsv)
                .putString(START_KEY, resolved.startLanguage)
                .commit(),
        ) { appContext.getString(R.string.lang_save_failed) }
    }

    private companion object {
        const val LANGS_KEY = "asr_langs"
        const val START_KEY = "asr_start_lang"
    }
}
