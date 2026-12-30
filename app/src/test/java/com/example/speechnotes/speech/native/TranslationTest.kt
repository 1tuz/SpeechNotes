package com.example.speechnotes.speech.native

import com.example.speechnotes.ui.Turn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslationTest {
    @Test fun wrenOnlyAppearsAfterInstallationAndStaysFirst() {
        val wren = TranslationModel.WREN
        assertEquals(listOf(wren), TranslationModel.available(true, emptySet()))
        val downloads = setOf(AiModelDownloadManager.Model.TRANSLATION_COMPACT,
            AiModelDownloadManager.Model.TRANSLATION)
        val hy = listOf(TranslationModel.FULL, TranslationModel.COMPACT)
        assertEquals(listOf(wren) + hy, TranslationModel.available(true, downloads))
        assertEquals(hy, TranslationModel.available(false, downloads))
        assertTrue(TranslationModel.available(false, emptySet()).isEmpty())
    }

    @Test fun splitReplacementAfterCompleteSentence() {
        val first = "Первая фраза ".repeat(20).trimEnd() + "."
        val second = "another sentence ".repeat(14).trimEnd()
        assertEquals(listOf(first, second), translationChunks("$first $second").toList())
    }

    @Test fun longUnbrokenTextPreservesSurrogatePairs() {
        val text = "a".repeat(399) + "🎙" + "я".repeat(500)
        val chunks = translationChunks(text).toList()
        assertTrue(chunks.all { it.length <= 400 && !it.last().isHighSurrogate() })
        assertEquals(text, chunks.joinToString(""))
        assertTrue(translationChunks("   ").none())
    }

    @Test fun turnKeepsBothLanguagesWhenDirectionChanges() {
        val dialog = listOf(Turn("en", "uk", "Good morning", "Доброго ранку"), Turn("uk", "en", "Вітаю", "Hello"))
        assertEquals("English\nGood morning\n\nУкраїнська\nДоброго ранку\n\nУкраїнська\nВітаю\n\nEnglish\nHello",
            dialog.joinToString("\n\n") { it.asNote() })
    }
}
