package com.example.speechnotes.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownChunkerTest {
    @Test
    fun splitsLongSingleLineWithoutDroppingOrCuttingWords() {
        val words = (0 until 80).map { index ->
            if (index % 10 == 9) "слово$index." else "слово$index"
        }
        val source = words.joinToString(" ")

        val chunks = MarkdownChunker.split(source, targetTokens = 12)

        assertTrue("expected the long line to become multiple chunks", chunks.size > 1)
        val outputWords = chunks.joinToString(" ").split(Regex("\\s+"))
        assertEquals(words, outputWords)
        assertFalse(chunks.any { it.isBlank() })
    }

    @Test
    fun splitAndJoinPreservesHardCutsWhitespaceAndMarkdownBoundaries() {
        val source = listOf(
            "supercalifragilisticexpialidocious",
            "-  first\tsecond   third",
            "paragraph one.",
            "",
            "paragraph two",
        ).joinToString("\n")

        val chunks = MarkdownChunker.splitWithSeparators(source, targetTokens = 8)
        val roundTrip = chunks.joinToString(separator = "") { it.text + it.separatorAfter }

        assertTrue("expected the long token to be hard-cut", chunks.size > 1)
        assertEquals(source, roundTrip)
    }

    @Test
    fun keepsShortFencedCodeBlockIntact() {
        val fence = Char(96).toString().repeat(3)
        val source = listOf(fence + "kotlin", "val answer = 42", fence).joinToString("\n")

        val chunks = MarkdownChunker.split(source, targetTokens = 128)

        assertEquals(listOf(source), chunks)
    }

    @Test
    fun rejectsFencedCodeBlockLargerThanChunkBudget() {
        val fence = Char(96).toString().repeat(3)
        val source = listOf(fence + "text", "abcdefghijklmnopqrstuvwxyz0123456789", fence).joinToString("\n")

        val error = assertThrows(IllegalArgumentException::class.java) {
            MarkdownChunker.split(source, targetTokens = 10)
        }

        assertTrue(error.message.orEmpty().contains("code block beginning at line 1"))
        assertTrue(error.message.orEmpty().contains("chunk budget"))
    }
}
