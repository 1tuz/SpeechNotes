package com.example.speechnotes.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptParagraphsTest {
    @Test
    fun `a pause of two seconds or more starts a paragraph`() {
        assertTrue(TranscriptParagraphs.startsParagraph(previousEndSeconds = 10.0, startSeconds = 12.0))
        assertTrue(TranscriptParagraphs.startsParagraph(previousEndSeconds = 10.0, startSeconds = 30.5))
        assertFalse(TranscriptParagraphs.startsParagraph(previousEndSeconds = 10.0, startSeconds = 11.99))
    }

    @Test
    fun `unknown word times never start a paragraph`() {
        assertFalse(TranscriptParagraphs.startsParagraph(previousEndSeconds = null, startSeconds = 40.0))
        assertFalse(TranscriptParagraphs.startsParagraph(previousEndSeconds = 1.0, startSeconds = null))
        assertFalse(TranscriptParagraphs.startsParagraph(previousEndSeconds = null, startSeconds = null))
    }

    @Test
    fun `the first segment of a recording is never marked`() {
        assertEquals(
            "Первое предложение.",
            TranscriptParagraphs.markStart("Первое предложение.", previousEndSeconds = null, startSeconds = 25.0),
        )
        assertEquals(
            "\n\nНовый абзац.",
            TranscriptParagraphs.markStart("Новый абзац.", previousEndSeconds = 3.0, startSeconds = 9.0),
        )
    }

    @Test
    fun `journaled text splits back into the same paragraphs`() {
        val paragraphs = TranscriptParagraphs.paragraphs(
            "Первый абзац. \n\n Второй абзац,\n\nпродолжение\n\n\n\n   \n\nТретий.",
        )
        assertEquals(listOf("Первый абзац.", "Второй абзац,", "продолжение", "Третий."), paragraphs)
    }

    @Test
    fun `text without breaks stays one paragraph and empty text stays empty`() {
        assertEquals(listOf("Одна строка"), TranscriptParagraphs.paragraphs("Одна строка"))
        assertEquals(emptyList<String>(), TranscriptParagraphs.paragraphs(" \n\n "))
    }
}
