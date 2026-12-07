package com.example.speechnotes.markdown

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.style.TextDecoration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownLivePreviewTest {
    private val palette = MarkdownLivePreviewPalette(
        heading1 = SpanStyle(color = Color(0xFF100001)),
        heading2 = SpanStyle(color = Color(0xFF100002)),
        heading3 = SpanStyle(color = Color(0xFF100003)),
        bold = SpanStyle(color = Color(0xFF100004), fontWeight = FontWeight.Bold),
        italic = SpanStyle(color = Color(0xFF100005), fontStyle = FontStyle.Italic),
        strikethrough = SpanStyle(color = Color(0xFF100006), textDecoration = TextDecoration.LineThrough),
        code = SpanStyle(color = Color(0xFF100007)),
        link = SpanStyle(color = Color(0xFF100008), textDecoration = TextDecoration.Underline),
        marker = SpanStyle(color = Color(0xFF100009)),
        revealedMarkup = SpanStyle(color = Color(0xFF10000A)),
        codeBlock = SpanStyle(color = Color(0xFF10000B)),
    )

    private fun transform(source: String, selectionStart: Int = source.length, selectionEnd: Int = selectionStart): TransformedText =
        MarkdownLivePreviewTransformation(selectionStart, selectionEnd, palette, MarkdownLivePreviewPlanner())
            .filter(AnnotatedString(source))

    private fun hasSpan(result: TransformedText, style: SpanStyle, substring: String): Boolean =
        result.text.spanStyles.any { it.item == style && result.text.text.substring(it.start, it.end) == substring }

    @Test
    fun hidesHeadingAndInlineMarkupWithSelectionAtEnd() {
        val source = "# Title\n\nSome **bold** and *italic* text"
        val result = transform(source)

        assertEquals("Title\n\nSome bold and italic text", result.text.text)
        assertTrue(hasSpan(result, palette.heading1, "Title"))
        assertTrue(hasSpan(result, palette.bold, "bold"))
        assertTrue(hasSpan(result, palette.italic, "italic"))
    }

    @Test
    fun offsetMappingRoundTripsAndIsMonotonicWithMatchingEndPoints() {
        val source = "# Title\n\nSome **bold** and *italic* text"
        val result = transform(source)
        val mapping = result.offsetMapping
        val displayLength = result.text.text.length

        for (t in 0..displayLength) {
            assertEquals("round trip failed at $t", t, mapping.originalToTransformed(mapping.transformedToOriginal(t)))
        }
        var previousOriginal = -1
        for (o in 0..source.length) {
            val mapped = mapping.originalToTransformed(o)
            assertTrue("originalToTransformed not monotonic at $o", mapped >= previousOriginal)
            previousOriginal = mapped
        }
        var previousDisplay = -1
        for (t in 0..displayLength) {
            val mapped = mapping.transformedToOriginal(t)
            assertTrue("transformedToOriginal not monotonic at $t", mapped >= previousDisplay)
            previousDisplay = mapped
        }
        assertEquals(0, mapping.originalToTransformed(0))
        assertEquals(displayLength, mapping.originalToTransformed(source.length))
        assertEquals(source.length, mapping.transformedToOriginal(displayLength))
    }

    @Test
    fun collapsedCursorInsideMarkupRevealsIt() {
        val source = "# Title\n\nSome **bold** and *italic* text"

        assertTrue(transform(source, 1).text.text.startsWith("# "))

        val boldStart = source.indexOf("**bold**")
        assertTrue(transform(source, boldStart + 2).text.text.contains("**bold**"))
    }

    @Test
    fun nothingIsRevealedWhenMarkupRevealIsOff() {
        val source = "# Title\n\nSome **bold** and *italic* text"
        val transformation = MarkdownLivePreviewTransformation(1, 1, palette, MarkdownLivePreviewPlanner(), revealMarkup = false)

        assertEquals("Title\n\nSome bold and italic text", transformation.filter(AnnotatedString(source)).text.text)
        assertEquals("☑ done", MarkdownLivePreviewTransformation(0, 0, palette, MarkdownLivePreviewPlanner(), revealMarkup = false)
            .filter(AnnotatedString("- [x] done")).text.text)
        // The same caret position reveals with the default.
        assertTrue(transform(source, 1).text.text.startsWith("# "))
    }

    @Test
    fun overlappingSelectionRevealsMarkup() {
        val source = "# Title\n\nSome **bold** and *italic* text"
        val boldStart = source.indexOf("**bold**")
        val result = transform(source, boldStart, boldStart + 4)

        assertTrue(result.text.text.contains("**bold**"))
    }

    @Test
    fun bulletsBecomeDotsWhileOrderedMarkersStayVisibleAndTaskBoxesBecomeGlyphs() {
        val bullet = transform("- item")
        assertEquals("● item", bullet.text.text)
        assertEquals(listOf(0), planLivePreview("- item", 6, 6).bullets)
        assertTrue(hasSpan(bullet, palette.marker, "●"))

        val ordered = transform("12. ordered")
        assertEquals("12. ordered", ordered.text.text)
        assertTrue(hasSpan(ordered, palette.marker, "12."))
        assertEquals("1. [ ] plan", transform("1. [ ] plan", 0).text.text)

        // The box is always a native checkbox glyph, on any line, under any caret.
        val task = transform("- [x] done\nnext")
        assertEquals("☑ done\nnext", task.text.text)
        assertTrue(hasSpan(task, palette.marker, "☑"))
        assertTrue(planLivePreview("- [x] done", 10, 10).bullets.isEmpty())
    }

    @Test
    fun markupPatternsThatInterleaveAreAllHidden() {
        // Patterns are collected by kind, not left to right; the walk must still hide every range.
        assertEquals("a b", transform("*a* **b**", 0).text.text)
        assertEquals("b a", transform("**b** *a*", 0).text.text)
        assertEquals("gone ital", transform("~~gone~~ *ital*", 0).text.text)
        assertEquals("bold, italic, strike and code", transform("**bold**, *italic*, ~~strike~~ and `code`", 0).text.text)
        assertEquals("*a* b", transform("*a* **b**", 2).text.text)

        val plan = planLivePreview("*a* **b** ~~c~~ `d`", 0, 0)
        assertEquals(plan.hidden.sortedBy { it.first }, plan.hidden)
    }

    @Test
    fun fencedCodeBlockStaysRawWithCodeBlockSpansOnEveryLine() {
        val source = "```md\n**raw**\n```"
        val result = transform(source)

        assertEquals(source, result.text.text)
        assertTrue(hasSpan(result, palette.codeBlock, "```md"))
        assertTrue(hasSpan(result, palette.codeBlock, "**raw**"))
        assertTrue(hasSpan(result, palette.codeBlock, "```"))
        assertFalse(result.text.spanStyles.any { it.item == palette.bold })
    }

    @Test
    fun inlineCodeHidesBackticksAndSuppressesOtherInlineStyles() {
        val source = "`**raw**`"
        val result = transform(source, 0)

        assertEquals("**raw**", result.text.text)
        assertTrue(hasSpan(result, palette.code, "**raw**"))
        assertFalse(result.text.spanStyles.any { it.item == palette.bold })
    }

    @Test
    fun linkHidesSyntaxAndKeepsLabel() {
        val source = "[site](https://example.test)"
        val result = transform(source, 0)

        assertEquals("site", result.text.text)
        assertTrue(hasSpan(result, palette.link, "site"))
    }

    @Test
    fun tripleEmphasisGetsBoldAndItalic() {
        val result = transform("***both***", 0)

        assertEquals("both", result.text.text)
        assertTrue(hasSpan(result, palette.bold, "both"))
        assertTrue(hasSpan(result, palette.italic, "both"))
    }

    @Test
    fun strikethroughHidesTildes() {
        val result = transform("~~gone~~", 0)

        assertEquals("gone", result.text.text)
        assertTrue(hasSpan(result, palette.strikethrough, "gone"))
    }

    @Test
    fun mappingSkipsHiddenDelimitersOfBoldPrefix() {
        val source = "**bold** tail"
        val result = transform(source, 0)
        val mapping = result.offsetMapping

        assertEquals("bold tail", result.text.text)
        // Display index 4 (the space after "bold") directly follows the hidden closing "**" [6, 8).
        assertEquals(8, mapping.transformedToOriginal(4))
        // Display index 6 is the "a" of "tail" at source index 10.
        assertEquals(10, mapping.transformedToOriginal(6))
        for (t in 0..result.text.text.length) {
            assertEquals(t, mapping.originalToTransformed(mapping.transformedToOriginal(t)))
        }
    }

    @Test
    fun deepHeadingsAndUnmatchedDelimitersStayRaw() {
        val deep = transform("#### deep", 0)
        assertEquals("#### deep", deep.text.text)
        assertFalse(deep.text.spanStyles.any { it.item == palette.heading1 || it.item == palette.heading2 || it.item == palette.heading3 })

        val unmatched = transform("**a", 0)
        assertEquals("**a", unmatched.text.text)

        val two = transform("**a** **b**", 0)
        assertEquals("a b", two.text.text)
    }

    @Test
    fun blockquoteMarkerIsStyledButNeverHidden() {
        val result = transform("> quoted", 0)

        assertEquals("> quoted", result.text.text)
        assertTrue(hasSpan(result, palette.marker, ">"))
    }

    @Test
    fun taskBoxesAwayFromTheCursorBecomeHiddenRangesWithGlyphs() {
        val plan = planLivePreview("- [ ] buy milk\nnext", 19, 19)
        assertEquals(listOf(TaskGlyph(2, checked = false)), plan.taskGlyphs)
        assertTrue(IntRange(2, 4) in plan.hidden)
        assertTrue(plan.hidden.contains(IntRange(0, 1)))

        val checked = planLivePreview("- [X] done\nnext", 16, 16)
        assertEquals(listOf(TaskGlyph(2, checked = true)), checked.taskGlyphs)
    }

    @Test
    fun taskBoxIsAlwaysANativeCheckboxEvenNearTheCursor() {
        // The checkbox never degrades into raw `[ ]` markup: it stays a real tap target.
        val plan = planLivePreview("- [ ] buy milk", 6, 6)
        assertEquals(listOf(TaskGlyph(2, checked = false)), plan.taskGlyphs)
        assertTrue(IntRange(2, 4) in plan.hidden)
    }

    @Test
    fun planningLongNotesStaysFastAcrossSelectionMoves() {
        val block = "# Heading\n\n- bullet **bold** *italic*\n> quote `code`\n1. ordered\n```md\nfenced\n```\n\n"
        val builder = StringBuilder()
        while (builder.length < 60000) builder.append(block)
        val source = builder.toString()
        val planner = MarkdownLivePreviewPlanner()

        val firstStarted = System.nanoTime()
        planner.plan(source, 0, 0)
        val firstMillis = (System.nanoTime() - firstStarted) / 1_000_000

        val secondStarted = System.nanoTime()
        planner.plan(source, source.length / 2, source.length / 2)
        val secondMillis = (System.nanoTime() - secondStarted) / 1_000_000

        assertTrue("first plan took ${firstMillis}ms", firstMillis < 2000)
        assertTrue("second plan took ${secondMillis}ms", secondMillis < 2000)
    }
}
