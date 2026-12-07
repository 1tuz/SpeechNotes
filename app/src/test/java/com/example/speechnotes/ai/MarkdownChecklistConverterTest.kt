package com.example.speechnotes.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MarkdownChecklistConverterTest {
    @Test
    fun convertsBulletsOrderedAndNestedListsPreservingCheckedState() {
        val source = "- buy milk\n* walk the dog\n  1. feed the cat\n  2. water plants\n- [x] done already"
        val converted = MarkdownChecklistConverter.tryConvert(source)!!
        assertEquals(
            "- [ ] buy milk\n- [ ] walk the dog\n  - [ ] feed the cat\n  - [ ] water plants\n- [x] done already",
            converted,
        )
    }

    @Test
    fun keepsHeadingsAndBlankLines() {
        val source = "# Plan\n\n- first\n\n## Later\n- second"
        assertEquals("# Plan\n\n- [ ] first\n\n## Later\n- [ ] second", MarkdownChecklistConverter.tryConvert(source)!!)
    }

    @Test
    fun refusesProseParagraphs() {
        assertNull(MarkdownChecklistConverter.tryConvert("Сегодня хорошая погода, и я гулял по парку."))
        assertNull(MarkdownChecklistConverter.tryConvert("- task\n\nОбычный абзац с мыслями и планами на день."))
        assertNull(MarkdownChecklistConverter.tryConvert(""))
    }

    @Test
    fun refusesQuotedText() {
        assertNull(MarkdownChecklistConverter.tryConvert("> цитата с задачей купить хлеб"))
    }

    @Test
    fun refusesThematicBreaks() {
        assertNull(MarkdownChecklistConverter.tryConvert("- task one\n- - -\n- task two"))
        assertNull(MarkdownChecklistConverter.tryConvert("***"))
    }
}
