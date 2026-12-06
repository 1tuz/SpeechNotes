package com.example.speechnotes.markdown

import org.junit.Assert.assertEquals
import org.junit.Test

class MarkdownInlineStylesTest {

    // ---- toggleInline ----

    @Test
    fun wrapWrapsSelectionWithFlankingMarkers() {
        val result = MarkdownInlineStyles.toggleInline("word bold tail", 5, 9, "**")

        assertEquals("word **bold** tail", result.text)
        assertEquals(7, result.selectionStart)
        assertEquals(11, result.selectionEnd)
    }

    @Test
    fun unwrapRemovesFlankingMarkersAroundSelection() {
        val result = MarkdownInlineStyles.toggleInline("word **bold** tail", 7, 11, "**")

        assertEquals("word bold tail", result.text)
        assertEquals(5, result.selectionStart)
        assertEquals(9, result.selectionEnd)
    }

    @Test
    fun unwrapHandlesSelectionCoveringTheMarkers() {
        val result = MarkdownInlineStyles.toggleInline("word **bold** tail", 5, 13, "**")

        assertEquals("word bold tail", result.text)
        assertEquals(5, result.selectionStart)
        assertEquals(9, result.selectionEnd)
    }

    @Test
    fun caretInsideWrappedWordUnwrapsAndKeepsCaretOnTheWord() {
        val result = MarkdownInlineStyles.toggleInline("**bold**", 4, 4, "**")

        assertEquals("bold", result.text)
        assertEquals(2, result.selectionStart)
    }

    @Test
    fun caretInsideSingleMarkerSpanUnwrapsIt() {
        val result = MarkdownInlineStyles.toggleInline("plain *word* text", 9, 9, "*")

        assertEquals("plain word text", result.text)
        assertEquals(8, result.selectionStart)
    }

    @Test
    fun caretWithoutWrappedSpanInsertsAnEmptyPairToTypeInto() {
        val result = MarkdownInlineStyles.toggleInline("ab", 1, 1, "**")

        assertEquals("a****b", result.text)
        assertEquals(3, result.selectionStart)
    }

    // ---- cycleHeading ----

    @Test
    fun headingCyclesFromPlainThroughTheLevelsAndBackToPlain() {
        var state = EditorState("Title", 3)

        state = MarkdownInlineStyles.cycleHeading(state)
        assertEquals("# Title", state.text)
        assertEquals(5, state.selectionStart)

        state = MarkdownInlineStyles.cycleHeading(state)
        assertEquals("## Title", state.text)
        assertEquals(6, state.selectionStart)

        state = MarkdownInlineStyles.cycleHeading(state)
        assertEquals("### Title", state.text)
        assertEquals(7, state.selectionStart)

        state = MarkdownInlineStyles.cycleHeading(state)
        assertEquals("Title", state.text)
        assertEquals(3, state.selectionStart)
    }

    @Test
    fun headingTouchesOnlyTheCaretLine() {
        val result = MarkdownInlineStyles.cycleHeading(EditorState("first\nsecond", 8))

        assertEquals("first\n# second", result.text)
        assertEquals(10, result.selectionStart)
    }

    // ---- toggleQuote ----

    @Test
    fun quoteAddsAndRemovesTheMarker() {
        var state = EditorState("words here", 4)

        state = MarkdownInlineStyles.toggleQuote(state)
        assertEquals("> words here", state.text)
        assertEquals(6, state.selectionStart)

        state = MarkdownInlineStyles.toggleQuote(state)
        assertEquals("words here", state.text)
        assertEquals(4, state.selectionStart)
    }

    @Test
    fun quoteTouchesOnlyTheCaretLine() {
        val result = MarkdownInlineStyles.toggleQuote(EditorState("first\nsecond", 8))

        assertEquals("first\n> second", result.text)
        assertEquals(10, result.selectionStart)
    }

    // ---- toggleList ----

    @Test
    fun listToggleAddsThenRemovesTheBulletMarker() {
        var state = EditorState("item", 2)

        state = MarkdownInlineStyles.toggleList(state, MarkdownListType.BULLET)
        assertEquals("- item", state.text)
        assertEquals(4, state.selectionStart)

        state = MarkdownInlineStyles.toggleList(state, MarkdownListType.BULLET)
        assertEquals("item", state.text)
        assertEquals(2, state.selectionStart)
    }

    @Test
    fun listToggleConvertsBulletToOrdered() {
        val result = MarkdownInlineStyles.toggleList(EditorState("- item", 4), MarkdownListType.ORDERED)

        assertEquals("1. item", result.text)
        assertEquals(5, result.selectionStart)
    }

    @Test
    fun checklistToggleAddsThenRemovesTheTaskCheckbox() {
        var state = EditorState("buy milk", 3)

        state = MarkdownInlineStyles.toggleList(state, MarkdownListType.TASK)
        assertEquals("- [ ] buy milk", state.text)
        assertEquals(9, state.selectionStart)

        state = MarkdownInlineStyles.toggleList(state, MarkdownListType.TASK)
        assertEquals("buy milk", state.text)
        assertEquals(3, state.selectionStart)
    }

    @Test
    fun listToggleAppliesToEverySelectedLine() {
        val result = MarkdownInlineStyles.toggleList(EditorState("one\ntwo\nthree", 0, 7), MarkdownListType.BULLET)

        assertEquals("- one\n- two\nthree", result.text)
        assertEquals(2, result.selectionStart)
        assertEquals(11, result.selectionEnd)
    }
}
