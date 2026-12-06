package com.example.speechnotes.ai

import org.junit.Assert.assertEquals
import org.junit.Test

class TextChunkCheckpointValidatorTest {
    @Test
    fun resumesOnlyContiguousChunksWithMatchingSourceAndResultHashes() {
        val source = listOf("source-1", "source-2", "source-3")
        val first = record(0, source[0], "result-1")
        val second = record(1, source[1], "result-2")
        val wrongSource = record(2, "different source", "result-3")

        assertEquals(
            listOf("result-1", "result-2"),
            TextChunkCheckpointValidator.validPrefix(source, listOf(first, second, wrongSource)),
        )
    }

    @Test
    fun rejectsReorderedTamperedAndBlankCheckpointRecords() {
        val source = listOf("source-1", "source-2")
        val reordered = record(1, source[0], "result-1")
        assertEquals(emptyList<String>(), TextChunkCheckpointValidator.validPrefix(source, listOf(reordered)))

        val tampered = record(0, source[0], "result-1").copy(text = "modified after save")
        assertEquals(emptyList<String>(), TextChunkCheckpointValidator.validPrefix(source, listOf(tampered)))

        val blank = record(0, source[0], " ")
        assertEquals(emptyList<String>(), TextChunkCheckpointValidator.validPrefix(source, listOf(blank)))
    }

    private fun record(index: Int, source: String, result: String) = SavedTextChunk(
        index = index,
        sourceHash = sha256Hex(source),
        resultHash = sha256Hex(result),
        text = result,
    )
}
