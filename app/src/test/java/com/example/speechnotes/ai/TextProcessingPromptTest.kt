package com.example.speechnotes.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextProcessingPromptTest {
    @Test
    fun proofreadingUsesTheAgreedDirectiveVerbatim() {
        assertEquals(
            "Исправь орфографические, грамматические и пунктуационные ошибки. Сохрани исходный язык, смысл, факты, имена, " +
                "числа, ссылки и Markdown. Не сокращай и не пересказывай текст. Верни только исправленный текст без анализа, " +
                "пояснений и служебных заголовков",
            TextProcessingPrompt.systemMessage(NoteTextAction.PROOFREAD),
        )
    }

    @Test
    fun fragmentIsThePlainUserMessageWithoutMarkerTags() {
        val source = "Вчера я ходил в магазин и купил там хлеб, молоко и яблоки."

        assertEquals(source, TextProcessingPrompt.userMessage(source))
        assertFalse(TextProcessingPrompt.userMessage(source).contains("source_fragment"))
        assertTrue(TextProcessingPrompt.RETRY_REMINDER.startsWith("\n\n"))
    }

    @Test
    fun everyActionAsksForTextOnly() {
        NoteTextAction.entries.forEach { action ->
            val instruction = TextProcessingPrompt.systemMessage(action)
            assertTrue(action.name, instruction.contains("Верни только"))
            assertTrue(action.name, instruction.contains("язык"))
        }
        assertTrue(NoteTextAction.TITLE.instruction.contains("3–7 слов"))
    }
}
