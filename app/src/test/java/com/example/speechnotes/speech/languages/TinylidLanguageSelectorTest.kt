package com.example.speechnotes.speech.languages

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TinylidLanguageSelectorTest {
    @Test
    fun selectsConfidentDetectedLanguageOnlyWhenItIsAllowed() {
        val result = TinylidLanguageSelector.select(
            allowed = listOf("ru", "en", "uk"),
            labels = listOf("en", "ru", "uk", "other"),
            probabilities = floatArrayOf(0.08f, 0.81f, 0.07f, 0.04f),
        )

        assertEquals(TinylidLanguage("ru", 81), result)
    }

    @Test
    fun ignoresUnallowedOrLowConfidencePredictions() {
        assertNull(
            TinylidLanguageSelector.select(
                allowed = listOf("ru", "en"),
                labels = listOf("en", "ru", "uk", "other"),
                probabilities = floatArrayOf(0.05f, 0.1f, 0.8f, 0.05f),
            ),
        )
        assertNull(
            TinylidLanguageSelector.select(
                allowed = listOf("ru", "en"),
                labels = listOf("en", "ru"),
                probabilities = floatArrayOf(0.52f, 0.48f),
            ),
        )
    }

    @Test
    fun ignoresMalformedScores() {
        assertNull(
            TinylidLanguageSelector.select(
                allowed = listOf("ru", "en"),
                labels = listOf("en", "ru"),
                probabilities = floatArrayOf(Float.NaN, 0.9f),
            ),
        )
    }
}
