package com.example.speechnotes.markdown

import com.example.speechnotes.markdown.MarkdownDiffKind.ADDED
import com.example.speechnotes.markdown.MarkdownDiffKind.REMOVED
import com.example.speechnotes.markdown.MarkdownDiffKind.SAME
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownDiffTest {
    @Test
    fun listToChecklistShowsMarkerReplacementWithNormalBody() {
        val lines = MarkdownDiff.lines("1. First task\n2. Second task", "- [ ] First task\n- [ ] Second task")
        assertEquals(2, lines.size)
        assertEquals("1. ", lines[0].removedMarker)
        assertEquals("2. ", lines[1].removedMarker)
        for ((index, line) in lines.withIndex()) {
            assertEquals("☐ ", line.marker)
            assertEquals(listOf(MarkdownDiffSegment(if (index == 0) "First task" else "Second task", SAME)), line.segments)
        }
    }

    @Test
    fun headingChangeShowsLevelAndTextInPlace() {
        val lines = MarkdownDiff.lines("## Old plan", "### New plan")
        assertEquals(1, lines.size)
        assertEquals("## ", lines[0].removedMarker)
        assertEquals("### ", lines[0].marker)
        assertTrue(lines[0].segments.any { it.kind == REMOVED && it.text.contains("Old") })
        assertTrue(lines[0].segments.any { it.kind == ADDED && it.text.contains("New") })
    }

    @Test
    fun deletedBlockStaysAtItsPosition() {
        val lines = MarkdownDiff.lines("first\nmiddle block\ntail", "first\ntail")
        val nonBlank = lines.filterNot { it.blank }
        assertEquals(3, nonBlank.size)
        assertEquals("middle block", nonBlank[1].segments.single().text)
        assertEquals(REMOVED, nonBlank[1].segments.single().kind)
        assertEquals("tail", nonBlank[2].segments.single().text)
        assertEquals(SAME, nonBlank[2].segments.single().kind)
    }

    @Test
    fun wordChangeInsideParagraphHighlightsOnlyChangedWords() {
        val lines = MarkdownDiff.lines("The quick brown fox", "The slow brown fox")
        val segments = lines.single().segments
        assertTrue(segments.any { it.kind == REMOVED && it.text.contains("quick") })
        assertTrue(segments.any { it.kind == ADDED && it.text.contains("slow") })
        assertTrue(segments.any { it.kind == SAME && it.text.contains("brown") })
    }

    @Test
    fun identicalTextRendersEverythingSame() {
        val lines = MarkdownDiff.lines("# Plan\n\n- [ ] task", "# Plan\n\n- [ ] task")
        assertTrue(lines.all { line -> !line.changed })
    }
}
