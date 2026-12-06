package com.example.speechnotes.markdown

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownSourceVisualTransformationTest {
    private val palette = MarkdownHighlightPalette(
        heading = Color.Red,
        emphasis = Color.Blue,
        link = Color.Green,
        code = Color.Magenta,
        codeBackground = Color.Yellow,
        listMarker = Color.Cyan,
    )

    @Test
    fun keepsEverySourceCharacterVisibleAndMapsOffsetsIdentity() {
        val source = "## Head\n**bold** *italic* [link](https://example.test) `code`\n- item\n12. ordered"
        val result = MarkdownSourceVisualTransformation(palette).filter(androidx.compose.ui.text.AnnotatedString(source))

        assertEquals(source, result.text.text)
        for (offset in 0..source.length) {
            assertEquals(offset, result.offsetMapping.originalToTransformed(offset))
            assertEquals(offset, result.offsetMapping.transformedToOriginal(offset))
        }
    }

    @Test
    fun highlightsHeadingsEmphasisLinksInlineCodeAndListMarkers() {
        val source = "## Head\n**bold** *italic* [link](https://example.test) `code`\n- item\n12. ordered"
        val result = MarkdownSourceVisualTransformation(palette).filter(androidx.compose.ui.text.AnnotatedString(source)).text
        val spans = result.spanStyles

        assertTrue(spans.any { it.item.color == palette.heading && source.substring(it.start, it.end) == "## Head" })
        assertTrue(spans.any { it.item.fontWeight == FontWeight.Bold && source.substring(it.start, it.end) == "**bold**" })
        assertTrue(spans.any { it.item.fontStyle == androidx.compose.ui.text.font.FontStyle.Italic })
        assertTrue(spans.any { it.item.color == palette.link && source.substring(it.start, it.end).startsWith("[link]") })
        assertTrue(spans.any { it.item.background == palette.codeBackground && source.substring(it.start, it.end) == "`code`" })
        assertTrue(spans.any { it.item.color == palette.listMarker && source.substring(it.start, it.end) == "-" })
        assertTrue(spans.any { it.item.color == palette.listMarker && source.substring(it.start, it.end) == "12." })
    }

    @Test
    fun codeFencesKeepRawTextAndSuppressInlineAndListHighlights() {
        val source = "```md\n**raw**\n- [ ] item\n```"
        val result = MarkdownSourceVisualTransformation(palette).filter(androidx.compose.ui.text.AnnotatedString(source)).text
        val contentStart = source.indexOf("**raw**")
        val contentEnd = source.indexOf("\n```", contentStart)

        assertEquals(source, result.text)
        assertTrue(result.spanStyles.any { it.item.background == palette.codeBackground && it.start <= contentStart && it.end > contentStart })
        assertTrue(result.spanStyles.any { it.item.background == palette.codeBackground && it.start < contentEnd && it.end >= contentEnd })
        assertFalse(result.spanStyles.any { it.item.fontWeight == FontWeight.Bold && it.start >= contentStart && it.end <= contentEnd })
        assertFalse(result.spanStyles.any { it.item.color == palette.listMarker && it.start >= contentStart && it.end <= contentEnd })
    }
}
