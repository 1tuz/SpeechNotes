package com.example.speechnotes.markdown

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MarkdownListEditorTest {
    @Test
    fun enterContinuesBulletAndPlacesCursorAfterMarker() {
        val result = MarkdownListEditor.enter(EditorState("- alpha", 7))
        assertEquals("- alpha\n- ", result.text)
        assertEquals(10, result.selectionStart)
    }

    @Test
    fun enterOnEmptyRootItemExitsList() {
        val result = MarkdownListEditor.enter(EditorState("before\n- ", 9))
        assertEquals("before\n", result.text)
        assertEquals(7, result.selectionStart)
    }

    @Test
    fun enterOnEmptyNestedItemOutdentsIt() {
        val result = MarkdownListEditor.enter(EditorState("- parent\n  - ", 13))
        assertEquals("- parent\n- ", result.text)
        assertEquals(11, result.selectionStart)
    }

    @Test
    fun enterContinuesTaskCheckbox() {
        val result = MarkdownListEditor.enter(EditorState("- [x] done", 10))
        assertEquals("- [x] done\n- [ ] ", result.text)
        assertEquals(17, result.selectionStart)
    }

    @Test
    fun indentAndOutdentPreserveSelectionAndRespectThreeLevels() {
        val source = EditorState("- parent\n- child", 11, 16)
        val indented = MarkdownListEditor.indent(source)
        assertEquals("- parent\n  - child", indented.text)
        assertEquals(13, indented.selectionStart)
        assertEquals(18, indented.selectionEnd)
        assertEquals(indented, MarkdownListEditor.indent(indented))
        assertEquals(source, MarkdownListEditor.outdent(indented))
    }

    @Test
    fun orderedListNumbersAreSequentialWithinEachSiblingRun() {
        val result = MarkdownListEditor.renumberOrderedLists("3. first\n8. second\n  4. nested\n  9. nested two\n1. next run")
        assertEquals("1. first\n2. second\n  1. nested\n  2. nested two\n3. next run", result)
    }

    @Test
    fun indentUsesParentMarkerWidthForOrderedLists() {
        val result = MarkdownListEditor.indent(EditorState("10. parent\n10. child", 12, 20))
        assertEquals("10. parent\n    10. child", result.text)
        assertEquals("10. parent\n10. child", MarkdownListEditor.outdent(result).text)
    }

    @Test
    fun indentDoesNotCreateFourthLevelAndKeepsImportedDepth() {
        val source = EditorState("- one\n  - two\n    - three\n      - imported", 34)
        assertEquals(source, MarkdownListEditor.indent(source))
    }


    @Test
    fun enterContinuesOrderedSequence() {
        val result = MarkdownListEditor.enter(EditorState("9. nine", 7))
        assertEquals("9. nine\n10. ", result.text)
        assertEquals(12, result.selectionStart)
    }

    @Test
    fun enterContinuesAtThirdLevelWithoutAddingAnExtraLevel() {
        val source = "- one\n  - two\n    - three"
        val result = MarkdownListEditor.enter(EditorState(source, source.length))
        assertEquals("- one\n  - two\n    - three\n    - ", result.text)
    }


    @Test
    fun enterAtStartOfNonEmptyItemSplitsWithoutDroppingFollowingText() {
        val result = MarkdownListEditor.enter(EditorState("- hello", 2))
        assertEquals("- \n- hello", result.text)
        assertEquals(5, result.selectionStart)
    }

    @Test
    fun renumberingKeepsNestedOrderedRunsIndependent() {
        val result = MarkdownListEditor.renumberOrderedLists(
            "8. parent\n  6. child\n  12. next child\n9. next parent\n  3. new child"
        )
        assertEquals("1. parent\n  1. child\n  2. next child\n2. next parent\n  1. new child", result)
    }


    @Test
    fun enterInsideFencedCodeOnlyInsertsPlainNewline() {
        val source = "```md\n- \n```"
        val cursor = "```md\n- ".length
        val result = MarkdownListEditor.enter(EditorState(source, cursor))
        assertEquals("```md\n- \n\n```", result.text)
    }

    @Test
    fun indentDoesNotRestructureListLookingLinesInsideFence() {
        val source = "```md\n- parent\n- child\n```"
        val cursor = source.indexOf("- child") + 2
        assertEquals(EditorState(source, cursor), MarkdownListEditor.indent(EditorState(source, cursor)))
    }

    @Test
    fun outdentDoesNotRestructureListLookingLinesInsideFence() {
        val source = "~~~md\n  - child\n~~~"
        val cursor = source.indexOf("- child") + 2
        assertEquals(EditorState(source, cursor), MarkdownListEditor.outdent(EditorState(source, cursor)))
    }


    @Test
    fun changeTypeToTaskDoesNotDuplicateMarkersAndPreservesCheckedState() {
        val source = "- [X] first\n  * second\n    8. third"
        val result = MarkdownListEditor.changeType(EditorState(source, 0, source.length), MarkdownListType.TASK)
        assertEquals("- [X] first\n  - [ ] second\n    - [ ] third", result.text)
    }

    @Test
    fun toggleTaskBoxFlipsCheckedStateAtBoxOffsetAndKeepsSelection() {
        val source = "- [ ] buy milk\n- [x] done"
        val flipped = MarkdownListEditor.toggleTaskBox(EditorState(source, 9, 9), 2)!!
        assertEquals("- [x] buy milk\n- [x] done", flipped.text)
        assertEquals(9, flipped.selectionStart)
        val back = MarkdownListEditor.toggleTaskBox(flipped, 2)!!
        assertEquals(source, back.text)
        // Offsets outside a task box (marker start, checked-state body) do nothing.
        assertNull(MarkdownListEditor.toggleTaskBox(EditorState(source, 0), 0))
        assertNull(MarkdownListEditor.toggleTaskBox(EditorState(source, 0), 10))
        assertNull(MarkdownListEditor.toggleTaskBox(EditorState(source, 0), 200))
    }

    @Test
    fun changeTypeStartsEachListTypeOnBlankCaretLine() {
        val caret = EditorState("", 0, 0)
        assertEquals("- [ ] ", MarkdownListEditor.changeType(caret, MarkdownListType.TASK).text)
        assertEquals("- ", MarkdownListEditor.changeType(caret, MarkdownListType.BULLET).text)
        assertEquals("1. ", MarkdownListEditor.changeType(caret, MarkdownListType.ORDERED).text)
        val indented = MarkdownListEditor.changeType(EditorState("  ", 2, 2), MarkdownListType.TASK)
        assertEquals("  - [ ] ", indented.text)
        assertEquals(8, indented.selectionStart)
    }

    @Test
    fun changeTypeSkipsBlankLinesInsideMultiLineSelection() {
        val source = "- alpha\n\nbeta"
        val result = MarkdownListEditor.changeType(EditorState(source, 0, source.length), MarkdownListType.TASK)
        assertEquals("- [ ] alpha\n\n- [ ] beta", result.text)
    }

    @Test
    fun changeTypeToOrderedCreatesSequentialSiblingRuns() {
        val source = "- first\n- second\n  - nested"
        val result = MarkdownListEditor.changeType(EditorState(source, 0, source.length), MarkdownListType.ORDERED)
        assertEquals("1. first\n2. second\n  1. nested", result.text)
    }

    @Test
    fun changeTypePreservesCheckboxWithoutDuplicatingListMarkers() {
        val source = "- [x] checked\n+ plain"
        val result = MarkdownListEditor.changeType(EditorState(source, 0, source.length), MarkdownListType.BULLET)
        assertEquals("- [x] checked\n- plain", result.text)
    }

    @Test
    fun changeTypeToOrderedPreservesExistingCheckboxState() {
        val source = "- [x] checked\n- [ ] unchecked"
        val result = MarkdownListEditor.changeType(EditorState(source, 0, source.length), MarkdownListType.ORDERED)
        assertEquals("1. [x] checked\n2. [ ] unchecked", result.text)
    }

    @Test
    fun changeTypeFormatsPlainSelectedLinesAndKeepsCursorMapping() {
        val source = EditorState("alpha\nbeta", 0, 10)
        val result = MarkdownListEditor.changeType(source, MarkdownListType.BULLET)
        assertEquals("- alpha\n- beta", result.text)
        assertEquals(2, result.selectionStart)
        assertEquals(14, result.selectionEnd)
    }


    @Test
    fun changeTypeLeavesFencedCodeItemsUntouched() {
        val source = "- outside\n```md\n- [x] inside\n```\n- after"
        val result = MarkdownListEditor.changeType(EditorState(source, 0, source.length), MarkdownListType.ORDERED)
        assertEquals("1. outside\n```md\n- [x] inside\n```\n2. after", result.text)
    }


    @Test
    fun renumberingDoesNotModifyOrderedExamplesInsideFencedCode() {
        val source = "9. first\n```md\n8. example\n```\n4. next"
        assertEquals("1. first\n```md\n8. example\n```\n2. next", MarkdownListEditor.renumberOrderedLists(source))
    }

    @Test
    fun renumberingResetsChildRunsAcrossMixedTypesButKeepsParentSequence() {
        val source = "9. root\n  8. child\n  - bullet\n  4. new child\n3. next root"
        assertEquals("1. root\n  1. child\n  - bullet\n  1. new child\n2. next root", MarkdownListEditor.renumberOrderedLists(source))
    }

    @Test
    fun renumberingPreservesOrderedListDelimiter() {
        assertEquals("1) first\n2) second", MarkdownListEditor.renumberOrderedLists("3) first\n9) second"))
    }


    @Test
    fun indentAlignsChildrenUnderTaskTextAfterCheckbox() {
        val source = EditorState("- [x] parent\n- child", 14)
        assertEquals("- [x] parent\n      - child", MarkdownListEditor.indent(source).text)
    }

    @Test
    fun enterContinuesParenthesisOrderedMarker() {
        val result = MarkdownListEditor.enter(EditorState("9) nine", 7))
        assertEquals("9) nine\n10) ", result.text)
    }


    @Test
    fun structuralOperationsLeaveIndentedCodeBlocksUntouched() {
        val source = EditorState("    - [ ] code item", "    - [ ] code item".length)
        assertEquals(source.text + "\n", MarkdownListEditor.enter(source).text)
        assertEquals(source, MarkdownListEditor.indent(source))
        assertEquals(source, MarkdownListEditor.outdent(source))
        assertEquals(source.text, MarkdownListEditor.changeType(source, MarkdownListType.ORDERED).text)
        assertEquals("    8. code\n1. item", MarkdownListEditor.renumberOrderedLists("    8. code\n9. item"))
    }

}
