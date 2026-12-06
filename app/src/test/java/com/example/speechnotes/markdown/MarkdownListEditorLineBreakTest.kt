package com.example.speechnotes.markdown

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MarkdownListEditorLineBreakTest {
    @Test
    fun anchorForPlainLineBreakInsertionLetsEnterContinueTheList() {
        val anchor = MarkdownListEditor.lineBreakAnchor(EditorState("1. one", 6), "1. one\n", 7, 7)

        assertEquals(EditorState("1. one", 6), anchor)
        assertEquals("1. one\n2. ", MarkdownListEditor.enter(anchor!!).text)
    }

    @Test
    fun anchorSurvivesAutocorrectChangingTheLineAboveTheBreak() {
        val anchor = MarkdownListEditor.lineBreakAnchor(EditorState("1. one", 6), "1. ones\n", 8, 8)

        assertEquals(EditorState("1. ones", 7), anchor)
    }

    @Test
    fun returnsNullWhenTextAfterTheCursorChanged() {
        assertNull(MarkdownListEditor.lineBreakAnchor(EditorState("ab cd", 2), "ab\nxd", 3, 3))
    }

    @Test
    fun returnsNullWhenPreviousLineChanged() {
        assertNull(MarkdownListEditor.lineBreakAnchor(EditorState("first\none", 9), "furster\none\n", 12, 12))
    }

    @Test
    fun returnsNullWhenOldSelectionIsNotCollapsed() {
        assertNull(MarkdownListEditor.lineBreakAnchor(EditorState("1. one", 2, 6), "1. one\n", 7, 7))
    }

    @Test
    fun returnsNullWhenCursorIsNotRightAfterANewline() {
        assertNull(MarkdownListEditor.lineBreakAnchor(EditorState("1. one", 6), "1. onex", 7, 7))
    }
}
