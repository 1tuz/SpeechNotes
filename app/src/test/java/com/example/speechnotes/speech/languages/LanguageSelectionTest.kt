package com.example.speechnotes.speech.languages

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LanguageSelectionTest {
    @Test
    fun resolveFallsBackToDefaultWhenNothingIsAllowed() {
        assertEquals(LanguageSelection.DEFAULT, LanguageSelection.resolve(emptyList(), null, RecognitionLanguages.KNOWN))
        assertEquals(LanguageSelection.DEFAULT, LanguageSelection.resolve(listOf("", "  "), "ru", RecognitionLanguages.KNOWN))
    }

    @Test
    fun resolveUsesFirstAllowedWhenStartIsMissing() {
        val selection = LanguageSelection.resolve(listOf("en"), null, RecognitionLanguages.KNOWN)
        assertEquals(listOf("en"), selection.allowed)
        assertEquals("en", selection.startLanguage)
        assertTrue(selection.single)
        assertEquals("en", selection.languagesCsv)
    }

    @Test
    fun resolveOrdersByKnownAndDropsDisallowedStart() {
        val selection = LanguageSelection.resolve(listOf("uk", "ru"), "en", RecognitionLanguages.KNOWN)
        assertEquals(listOf("ru", "uk"), selection.allowed)
        assertEquals("ru", selection.startLanguage)
        assertFalse(selection.single)
    }

    @Test
    fun resolveKeepsAnAllowedStart() {
        val selection = LanguageSelection.resolve(listOf("ru", "en"), "en", RecognitionLanguages.KNOWN)
        assertEquals(listOf("ru", "en"), selection.allowed)
        assertEquals("en", selection.startLanguage)
    }

    @Test
    fun resolveAppendsUnknownCodesInGivenOrder() {
        val selection = LanguageSelection.resolve(listOf("zz", "ru", "zz"), "zz", RecognitionLanguages.KNOWN)
        assertEquals(listOf("ru", "zz"), selection.allowed)
        assertEquals("zz", selection.startLanguage)
    }

    @Test
    fun languagesCsvMatchesNativeFormat() {
        assertEquals("ru", LanguageSelection(listOf("ru"), "ru").languagesCsv)
        assertEquals("ru,en", LanguageSelection(listOf("ru", "en"), "ru").languagesCsv)
        assertEquals("ru,en,uk", LanguageSelection(listOf("ru", "en", "uk"), "uk").languagesCsv)
    }

    @Test
    fun labelJoinsDisplayNamesWithPlus() {
        assertEquals("", RecognitionLanguages.label(emptyList()))
        assertEquals("Русский", RecognitionLanguages.label(listOf("ru")))
        assertEquals("Русский + Английский", RecognitionLanguages.label(listOf("ru", "en")))
        assertEquals(
            "Русский + Английский + Украинский",
            RecognitionLanguages.label(listOf("ru", "en", "uk")),
        )
    }

    @Test
    fun unknownCodesDisplayAsThemselves() {
        assertEquals("de", RecognitionLanguages.displayName("de"))
        assertEquals("Украинский", RecognitionLanguages.displayName("uk"))
    }
}
